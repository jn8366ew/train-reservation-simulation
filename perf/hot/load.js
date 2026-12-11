// 실험 12(14단계)의 k6 스크립트. perf/hot/run.sh가 환경 변수를 모두 넘긴다. 조건과 근거는 실험 12 문서 3절, 기록 항목은 5.1에 있다.
// Windows에서 직접 실행한다(k6 v2.4.0).
//
// 시나리오 둘을 k6 한 번에 함께 돌린다(시나리오마다 exec로 다른 함수, k6 문서 "Distribute workloads").
//   gen: 일반 집단. 초당 GEN_RATE회. 반복 번호 i에 A1~A8을 뺀 992석의 i번째 좌석 1석을 조회 없이 선점한다.
//   hot: 인기 집단. 초당 HOT_RATE회. A1~A8 가운데 하나를 균등하게 지명해 1석을 조회 없이 선점한다(기대: 409 SEAT_TAKEN).
//   ctl: 대조 집단(hot 대신). 초당 HOT_RATE회. {"seats": ["A99"]}로 선점한다(기대: 400 INVALID_SEATS).
//   HOT_RATE가 0이면 gen만 돈다(기준 실행).
// 한 반복 = (iterationInTest가 예정 횟수 이상이면 HTTP 요청 전에 끝내고 over_skipped로 센다) -> 요청 시작 시각 기록 -> POST 한 번.
// 생각 시간, 재시도, 결제, 취소 없음.
// iterationInTest는 시나리오마다 따로 0부터 매긴다(k6 문서 "Retrieving unique data": unique per scenario, not the overall test).
//   그래서 사용자와 요청 키에 실행 구분(RUN), 예열·본 실행 구분(PHASE), 집단, 반복 번호를 모두 넣는다. 100자 이하다(명세 16절).
import http from 'k6/http';
import exec from 'k6/execution';
import { Counter } from 'k6/metrics';

const TRAIN = __ENV.TRAIN || '1';
const GEN_RATE = parseInt(__ENV.GEN_RATE || '15', 10);
const HOT_RATE = parseInt(__ENV.HOT_RATE || '0', 10);
const HOT_GROUP = __ENV.HOT_GROUP || 'hot';
const DURATION_S = parseInt(__ENV.DURATION_S || '60', 10);
const RUN = __ENV.RUN || 'run';
const PHASE = __ENV.PHASE || 'm';
const BASE = __ENV.BASE || 'http://127.0.0.1:18080';
const OUT = __ENV.OUT || '.';

if (HOT_GROUP !== 'hot' && HOT_GROUP !== 'ctl') throw new Error(`HOT_GROUP must be hot or ctl (got ${HOT_GROUP})`);
if (PHASE !== 'w' && PHASE !== 'm') throw new Error(`PHASE must be w or m (got ${PHASE})`);

// 예정 요청 수 = 본 실행 시간(초) × 초당 요청 수(실험 12 3.6). 요청 시작의 상한이다.
// constant-arrival-rate는 시작 수가 정확히 이 값이라고 약속하지 않아(실험 11 3.5, 예정 + 1) 이 값 이상인 반복은 요청 전에 끝낸다.
const GEN_PLANNED = GEN_RATE * DURATION_S;
const HOT_PLANNED = HOT_RATE * DURATION_S;
// 일반 집단이 쓰는 좌석은 992석(A9~T50)이다. 예정이 이보다 많으면 일반 집단끼리 겹치거나 좌석이 모자란다.
if (GEN_PLANNED > 992) throw new Error(`general planned ${GEN_PLANNED} exceeds 992 seats`);

const REQUEST_TIMEOUT = 1050;

function scenario(rate, pre, max, fn) {
  return {
    executor: 'constant-arrival-rate',
    exec: fn,
    rate: rate,
    timeUnit: '1s',
    duration: `${DURATION_S}s`,
    preAllocatedVUs: pre,
    maxVUs: max,
    // 요청 타임아웃(60초)보다 길다. 본 실행 안에 시작한 요청은 타임아웃으로라도 이 시간 안에 끝난다(k6 문서 "Graceful stop").
    gracefulStop: '90s',
  };
}

const scenarios = {
  gen: scenario(GEN_RATE, parseInt(__ENV.GEN_PRE || '100', 10), parseInt(__ENV.GEN_MAX || '1000', 10), 'gen'),
};
if (HOT_RATE > 0) {
  scenarios[HOT_GROUP] = scenario(HOT_RATE, parseInt(__ENV.HOT_PRE || '2000', 10), parseInt(__ENV.HOT_MAX || '2000', 10), HOT_GROUP);
}

// 시나리오별 버려진 반복. dropped_iterations는 scenario 태그를 가진다. 항상 통과하는 threshold로 하위 지표를 만들어 요약에 넣는다
// (k6 문서 "Workaround to calculate iteration_duration"의 방법). 판정에 쓰는 threshold가 아니다.
const thresholds = { 'dropped_iterations{scenario:gen}': ['count>=0'] };
if (HOT_RATE > 0) thresholds[`dropped_iterations{scenario:${HOT_GROUP}}`] = ['count>=0'];

export const options = {
  scenarios: scenarios,
  thresholds: thresholds,
  summaryTrendStats: ['min', 'p(50)', 'p(95)', 'p(99)', 'max', 'count'],
};

// 집단마다 같은 이름 꼴의 지표. <g>_iter_started = <g>_req_started + <g>_over_skipped (+ 요청 전 예외),
// <g>_req_started = 201 + 409 SEAT_TAKEN + 400 INVALID_SEATS + other, other = 409 그 밖 + 400 그 밖 + timeout + conn + 5xx + 그 밖의 상태
function metrics(g) {
  const names = ['iter_started', 'iter_finished', 'iter_exception', 'over_skipped', 'req_started',
    'r201', 'r409_seat_taken', 'r400_invalid_seats', 'other',
    'other_409', 'other_400', 'other_timeout', 'other_conn', 'other_5xx', 'other_status'];
  const m = {};
  for (const n of names) m[n] = new Counter(`${g}_${n}`);
  return m;
}
const M = { gen: metrics('gen'), hot: metrics('hot'), ctl: metrics('ctl') };

function errorCode(res) {
  try {
    const body = JSON.parse(res.body);
    return body && typeof body.code === 'string' ? body.code : null;
  } catch (e) {
    return null;
  }
}

// 응답 분류. 돌려주는 값은 GEN 줄에 쓰는 짧은 이름이다.
function classify(m, res) {
  if (res.status === 201) { m.r201.add(1); return '201'; }
  const code = res.status === 0 ? null : errorCode(res);
  if (res.status === 409 && code === 'SEAT_TAKEN') { m.r409_seat_taken.add(1); return '409_SEAT_TAKEN'; }
  if (res.status === 400 && code === 'INVALID_SEATS') { m.r400_invalid_seats.add(1); return '400_INVALID_SEATS'; }
  m.other.add(1);
  if (res.status === 0) {
    if (res.error_code === REQUEST_TIMEOUT) { m.other_timeout.add(1); return 'timeout'; }
    m.other_conn.add(1); return 'conn';
  }
  if (res.status === 409) { m.other_409.add(1); return `409_${code}`; }
  if (res.status === 400) { m.other_400.add(1); return `400_${code}`; }
  if (res.status >= 500) { m.other_5xx.add(1); return `${res.status}`; }
  m.other_status.add(1); return `${res.status}`;
}

// 본 실행(시나리오) 시작부터의 초. 두 시나리오는 startTime이 같다(둘 다 0s).
function elapsedSeconds() {
  return (Date.now() - new Date(exec.scenario.startTime).getTime()) / 1000;
}

// 열차 좌석을 좌석 id 순(A1, A2, …, A50, B1, …, T50)으로 늘어놓은 0부터의 위치 p의 좌석 번호
function seatAt(p) {
  return String.fromCharCode(65 + Math.floor(p / 50)) + String((p % 50) + 1);
}

function post(group, i, seat) {
  return http.post(`${BASE}/trains/${TRAIN}/holds`, JSON.stringify({ seats: [seat] }), {
    headers: {
      'Content-Type': 'application/json',
      'X-User-Id': `u-${RUN}-${PHASE}-${group}-${i}`,
      'Idempotency-Key': `k-${RUN}-${PHASE}-${group}-${i}`,
    },
    timeout: '60s',
    responseType: 'text',
    tags: { name: `holds-${group}` },
  });
}

function iteration(group, planned, seatOf, logLine) {
  const m = M[group];
  m.iter_started.add(1);
  try {
    const i = exec.scenario.iterationInTest;
    if (i >= planned) { m.over_skipped.add(1); return; }
    const seat = seatOf(i);
    // 요청 시작 시각: 실제 HTTP 요청 직전(실험 12 4.3). k6의 기본 HTTP 지표 시각에 기대지 않는다.
    const start = elapsedSeconds();
    m.req_started.add(1);
    const res = post(group, i, seat);
    const kind = classify(m, res);
    // 일반 집단만 요청마다 한 줄을 남긴다(예정 최대 900줄). 측정 창의 백분위수는 run.sh가 이 줄에서 계산한다.
    if (logLine) console.log(`GEN ${i} ${start.toFixed(3)} ${kind} ${res.timings.duration.toFixed(3)}`);
  } catch (e) {
    m.iter_exception.add(1);
    throw e;
  } finally {
    m.iter_finished.add(1);
  }
}

// A1~A8을 뺀 992석의 i번째: 위치 i + 8
export function gen() {
  iteration('gen', GEN_PLANNED, (i) => seatAt(i + 8), true);
}

export function hot() {
  iteration('hot', HOT_PLANNED, () => `A${1 + Math.floor(Math.random() * 8)}`, false);
}

export function ctl() {
  iteration('ctl', HOT_PLANNED, () => 'A99', false);
}

// ---------------------------------------------------------------- 요약
// handleSummary가 돈 경우에만 요약 파일이 생긴다. 파일이 없거나 마지막 줄 summary-complete가 없으면 run.sh는 "집계 불가"(즉시 중단)로 본다.
// 표본이 하나도 없는 지표는 요약 자료에 없다고 보고 0으로 적는다 [추론: 실험 11과 같은 처리].
function count(data, name) {
  const m = data.metrics[name];
  return m && m.values && typeof m.values.count === 'number' ? m.values.count : 0;
}

export function handleSummary(data) {
  const lines = [`run=${RUN} phase=${PHASE} train=${TRAIN} duration_s=${DURATION_S} gen_rate=${GEN_RATE} hot_group=${HOT_GROUP} hot_rate=${HOT_RATE} gen_planned=${GEN_PLANNED} hot_planned=${HOT_PLANNED}`];
  for (const g of ['gen', HOT_GROUP]) {
    const kv = ['iter_started', 'iter_finished', 'iter_exception', 'over_skipped', 'req_started',
      'r201', 'r409_seat_taken', 'r400_invalid_seats', 'other',
      'other_409', 'other_400', 'other_timeout', 'other_conn', 'other_5xx', 'other_status']
      .map((n) => `${g}_${n}=${count(data, `${g}_${n}`)}`);
    kv.push(`${g}_dropped=${count(data, `dropped_iterations{scenario:${g}}`)}`);
    lines.push(kv.join(' '));
  }
  lines.push(`dropped_total=${count(data, 'dropped_iterations')} vus_max=${data.metrics.vus_max ? data.metrics.vus_max.values.max : 'none'}`);
  lines.push('summary-complete');
  const text = lines.join('\n') + '\n';
  return {
    stdout: text,
    [`${OUT}/${RUN}-${PHASE}-summary.json`]: JSON.stringify(data, null, 2),
    [`${OUT}/${RUN}-${PHASE}-summary.txt`]: text,
  };
}
