// 실험 11(13-8 관측)의 k6 스크립트. perf/run-all.sh가 환경 변수를 모두 넘긴다. 값과 근거는 실험 11 문서 3절, 기록 항목은 5.1에 있다.
// Windows에서 직접 실행한다(k6 v2.4.0, ADR 0009).
//
// 한 반복 = (iterationInTest가 예정 횟수 이상이면 조회 전에 끝내고 "초과 생략"으로 센다) -> 좌석 조회(GET /trains/{TRAIN}/seats) -> 범위 안의 AVAILABLE 좌석 모으기
//   -> 2석 미만이면 "빈자리 부족"으로 끝 / 아니면 서로 다른 SEATS석을 균등하게 골라 선점(POST /trains/{TRAIN}/holds)
// 생각 시간 없음, 충돌 뒤 재시도 없음, 결제와 취소 없음.
// 반복마다 사용자와 요청 키가 다르다: <RUN>-u-<iterationInTest>, <RUN>-k-<iterationInTest>.
//   iterationInTest는 시나리오 안에서 반복마다 다르다. RUN(실행 구분)이 예열과 본 실행처럼 따로 돈 k6 실행 사이의 겹침을 막는다.
// randomSeed는 부르지 않는다. 씨앗을 고정해도 반복과 가상 사용자의 배치, 조회가 보는 커밋 순서가 실행마다 달라 같은 선택이 나온다고 보기 어렵다 [추론].
import http from 'k6/http';
import exec from 'k6/execution';
import { Counter, Trend } from 'k6/metrics';

const TRAIN = __ENV.TRAIN || '1';
const RANGE = __ENV.RANGE || 'all';
const SEATS = parseInt(__ENV.SEATS || '2', 10);
const RATE = parseInt(__ENV.RATE || '50', 10);
const DURATION_S = parseInt(__ENV.DURATION_S || '8', 10);
const RUN = __ENV.RUN || 'run';
const BASE = __ENV.BASE || 'http://127.0.0.1:18080';
const OUT = __ENV.OUT || '.';
// 예정 횟수: 초당 시작 수 × 길이(초). 좌석 선택을 시작하는 반복의 상한이다.
// constant-arrival-rate는 시작 수가 정확히 이 값이라고 약속하지 않는다(문서는 "about"). 9aab663의 실행 8회 가운데 6회가 예정 + 1이었다.
// 그래서 iterationInTest(시나리오 안에서 0부터 매기는 고유하고 순차적인 번호, k6 문서 k6/execution)가 이 값 이상인 반복은 조회 전에 끝낸다.
// run-all.sh가 좌석 선택 시작 수를 이 값과 비교한다.
const PLANNED = RATE * DURATION_S;

if (RANGE !== 'all' && RANGE !== 'car-A') throw new Error(`RANGE must be all or car-A (got ${RANGE})`);

export const options = {
  summaryTrendStats: ['min', 'p(50)', 'p(95)', 'p(99)', 'max', 'count'],
  scenarios: {
    main: {
      executor: 'constant-arrival-rate',
      rate: RATE,
      timeUnit: '1s',
      duration: `${DURATION_S}s`,
      preAllocatedVUs: parseInt(__ENV.PRE || '50', 10),
      maxVUs: parseInt(__ENV.MAX || '200', 10),
      // 요청 타임아웃(60초)보다 길게 둔다. 이 시간 안에 모든 반복이 끝난다고 가정하지 않는다.
      // 조회와 선점이 각각 60초까지 걸리면 반복 하나가 약 120초가 되어 중단(interrupted)될 수 있다. 중단은 iter_started - iter_finished로 센다.
      gracefulStop: '90s',
    },
  },
};

// 반복 수. 반복 첫 줄에서 시작을, 어느 갈래로든 끝나는 곳(finally)에서 끝을 센다.
// iter_started(k6가 시작한 반복) = select_started(좌석 선택 시작) + over_skipped(예정 초과로 조회 전에 끝낸 반복)
const iterStarted = new Counter('iter_started');
const iterFinished = new Counter('iter_finished');
const selectStarted = new Counter('select_started');
const overSkipped = new Counter('over_skipped');
// 스크립트 예외로 끝난 반복. 어느 결과 갈래에도 들지 않으므로 run-all.sh의 대조식 1(좌석 선택 시작 뒤의 예외)이나 대조식 0(그 앞의 예외)이 성립하지 않게 된다.
const iterException = new Counter('iter_exception');

// 좌석 조회. get_total = get_200 + get_error, get_error = 종류별 합.
const getTotal = new Counter('get_total');
const get200 = new Counter('get_200');
const getError = new Counter('get_error');
const getTimeout = new Counter('get_timeout');
const getConn = new Counter('get_conn');
const get5xx = new Counter('get_5xx');
const getNon200 = new Counter('get_non200');
const getBody = new Counter('get_body');

// 범위 안의 빈자리가 SEATS석 미만이라 선점을 시도하지 않음. 충돌로 세지 않는다(ADR 0013 107행).
const insufficient = new Counter('insufficient');

// 선점. hold_total = hold_201 + hold_409_seat_taken + hold_error, hold_error = 종류별 합.
const holdTotal = new Counter('hold_total');
const hold201 = new Counter('hold_201');
const hold409 = new Counter('hold_409_seat_taken');
const holdError = new Counter('hold_error');
const hold5xx = new Counter('hold_5xx');
const holdTimeout = new Counter('hold_timeout');
const holdConn = new Counter('hold_conn');
// 그 밖의 응답. 지금 조건(서로 다른 사용자, 2석, 형식이 맞는 좌석)에서는 0이어야 한다. 코드별로 나눠 센다.
const holdUnexpected = new Counter('hold_unexpected');
const unexpected409Limit = new Counter('hold_unexpected_409_user_limit');
const unexpected409Other = new Counter('hold_unexpected_409_other');
const unexpected400 = new Counter('hold_unexpected_400');
const unexpected404 = new Counter('hold_unexpected_404');
const unexpected422 = new Counter('hold_unexpected_422');
const unexpectedOther = new Counter('hold_unexpected_other');

// 응답시간(ms). 조회는 200만, 선점은 201과 SEAT_TAKEN만 표본에 넣는다. 오류 응답은 건수만 센다.
const durGet200 = new Trend('dur_get_200', true);
const durHold201 = new Trend('dur_hold_201', true);
const durHold409 = new Trend('dur_hold_409', true);
// 클라이언트 관측 시각(시나리오 시작부터 초). 서버의 커밋 시각이 아니다.
//   빈자리 부족으로 판정한 조회의 응답을 받은 시각(최솟값을 쓴다), 201을 받은 시각(최댓값을 쓴다)
const obsInsufficient = new Trend('obs_insufficient_s');
const obs201 = new Trend('obs_201_s');

// k6 요청 타임아웃의 오류 코드
const REQUEST_TIMEOUT = 1050;

function elapsedSeconds() {
  return (Date.now() - new Date(exec.scenario.startTime).getTime()) / 1000;
}

function inRange(seat) {
  return RANGE === 'all' || seat.charAt(0) === 'A';
}

// 조회 응답에서 범위 안의 AVAILABLE 좌석 번호. 읽지 못하면 null.
function availableSeats(res) {
  try {
    const body = JSON.parse(res.body);
    if (!body || !Array.isArray(body.seats)) return null;
    const out = [];
    for (const s of body.seats) {
      if (typeof s.seat !== 'string' || typeof s.status !== 'string') return null;
      if (s.status === 'AVAILABLE' && inRange(s.seat)) out.push(s.seat);
    }
    return out;
  } catch (e) {
    return null;
  }
}

// 서로 다른 k개를 균등하게 고른다(부분 Fisher–Yates, Math.random). 짝 좌석을 우선하지 않는다.
function pick(list, k) {
  const a = list.slice();
  for (let i = 0; i < k; i++) {
    const j = i + Math.floor(Math.random() * (a.length - i));
    const t = a[i]; a[i] = a[j]; a[j] = t;
  }
  return a.slice(0, k);
}

function errorCode(res) {
  try {
    const body = JSON.parse(res.body);
    return body && typeof body.code === 'string' ? body.code : null;
  } catch (e) {
    return null;
  }
}

function recordGetError(res) {
  getError.add(1);
  if (res.status === 0) {
    if (res.error_code === REQUEST_TIMEOUT) getTimeout.add(1);
    else getConn.add(1);
  } else if (res.status >= 500) get5xx.add(1);
  else if (res.status !== 200) getNon200.add(1);
  else getBody.add(1);
}

function recordHold(res) {
  if (res.status === 201) {
    hold201.add(1);
    durHold201.add(res.timings.duration);
    obs201.add(elapsedSeconds());
    return;
  }
  const code = res.status === 0 ? null : errorCode(res);
  if (res.status === 409 && code === 'SEAT_TAKEN') {
    hold409.add(1);
    durHold409.add(res.timings.duration);
    return;
  }
  holdError.add(1);
  if (res.status === 0) {
    if (res.error_code === REQUEST_TIMEOUT) holdTimeout.add(1);
    else holdConn.add(1);
  } else if (res.status >= 500) {
    hold5xx.add(1);
  } else {
    holdUnexpected.add(1);
    if (res.status === 409 && code === 'USER_LIMIT_EXCEEDED') unexpected409Limit.add(1);
    else if (res.status === 409) unexpected409Other.add(1);
    else if (res.status === 400) unexpected400.add(1);
    else if (res.status === 404) unexpected404.add(1);
    else if (res.status === 422) unexpected422.add(1);
    else unexpectedOther.add(1);
  }
}

export default function () {
  iterStarted.add(1);
  try {
    const i = exec.scenario.iterationInTest;
    if (i >= PLANNED) {
      // 예정 초과: 조회도 선점도 하지 않는다. 좌석 선택 시작으로 세지 않는다.
      overSkipped.add(1);
      return;
    }
    selectStarted.add(1);
    const g = http.get(`${BASE}/trains/${TRAIN}/seats`, { timeout: '60s', responseType: 'text', tags: { name: 'seats' } });
    getTotal.add(1);
    const free = g.status === 200 ? availableSeats(g) : null;
    if (free === null) {
      // 조회 오류면 선점을 시도하지 않는다.
      recordGetError(g);
      return;
    }
    get200.add(1);
    durGet200.add(g.timings.duration);
    if (free.length < SEATS) {
      insufficient.add(1);
      obsInsufficient.add(elapsedSeconds());
      return;
    }
    const h = http.post(`${BASE}/trains/${TRAIN}/holds`, JSON.stringify({ seats: pick(free, SEATS) }), {
      headers: {
        'Content-Type': 'application/json',
        'X-User-Id': `${RUN}-u-${i}`,
        'Idempotency-Key': `${RUN}-k-${i}`,
      },
      timeout: '60s',
      responseType: 'text',
      tags: { name: 'holds' },
    });
    holdTotal.add(1);
    recordHold(h);
  } catch (e) {
    iterException.add(1);
    throw e;
  } finally {
    iterFinished.add(1);
  }
}

// ---------------------------------------------------------------- 요약
// handleSummary가 돈 경우에만 요약 파일이 생긴다. 파일이 없거나 마지막 줄 summary-complete가 없으면 run-all.sh는 "요약 수집 실패"로 적고
// 누락 지표를 0으로 채우지 않는다.
// 아래 count()가 0을 돌려주는 것은 handleSummary가 돌았는데 그 지표가 요약 자료에 없는 경우다. k6는 표본이 하나도 없는 지표를 요약 자료에 넣지 않는다고 보고
// 0으로 적는다 [추론]. dropped_iterations도 버려진 반복이 있을 때만 생긴다.
function count(data, name) {
  const m = data.metrics[name];
  return m ? m.values.count : 0;
}

function trendMs(data, name) {
  const m = data.metrics[name];
  if (!m || !m.values.count) return 'n=0 none';
  const v = m.values;
  return `p50=${v['p(50)'].toFixed(1)} p95=${v['p(95)'].toFixed(1)} p99=${v['p(99)'].toFixed(1)} max=${v.max.toFixed(1)} n=${v.count}`;
}

function obs(data, name, stat) {
  const m = data.metrics[name];
  if (!m || !m.values.count) return 'none';
  return m.values[stat].toFixed(3);
}

export function handleSummary(data) {
  const c = (name) => `${name}=${count(data, name)}`;
  const line = [
    `run=${RUN} train=${TRAIN} range=${RANGE} seats=${SEATS} rate=${RATE} duration_s=${DURATION_S} planned=${PLANNED}`,
    [c('iter_started'), c('select_started'), c('over_skipped'), c('iter_finished'), c('iter_exception'), c('iterations'), c('dropped_iterations')].join(' '),
    [c('get_total'), c('get_200'), c('get_error'), c('get_timeout'), c('get_conn'), c('get_5xx'), c('get_non200'), c('get_body')].join(' '),
    c('insufficient'),
    [c('hold_total'), c('hold_201'), c('hold_409_seat_taken'), c('hold_error'), c('hold_5xx'), c('hold_timeout'), c('hold_conn'), c('hold_unexpected')].join(' '),
    [c('hold_unexpected_409_user_limit'), c('hold_unexpected_409_other'), c('hold_unexpected_400'), c('hold_unexpected_404'), c('hold_unexpected_422'), c('hold_unexpected_other')].join(' '),
    `dur_get_200(ms) ${trendMs(data, 'dur_get_200')}`,
    `dur_hold_201(ms) ${trendMs(data, 'dur_hold_201')}`,
    `dur_hold_409(ms) ${trendMs(data, 'dur_hold_409')}`,
    `obs_first_insufficient_s=${obs(data, 'obs_insufficient_s', 'min')} obs_last_201_s=${obs(data, 'obs_201_s', 'max')}`,
    `vus_max=${data.metrics.vus_max ? data.metrics.vus_max.values.max : 'none'}`,
    'summary-complete',
  ].join('\n') + '\n';
  return {
    stdout: line,
    [`${OUT}/${RUN}-summary.json`]: JSON.stringify(data, null, 2),
    [`${OUT}/${RUN}-summary.txt`]: line,
  };
}
