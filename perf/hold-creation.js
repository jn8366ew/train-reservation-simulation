// 실험 5(ADR 0008), 실험 6(ADR 0009)의 k6 스크립트. 실행 명령과 환경 변수의 값은 실험 5 문서의 실행 절차에 있다.
// 9단계(실험 6)부터는 Windows에서 직접 실행한다(ADR 0009). 기본값(BASE, OUT)은 그 실행에 맞춘다. perf/run-all.sh가 값을 모두 넘긴다.
//
// MODE=hold : POST /trains/{TRAIN}/holds, 요청마다 1석, 사용자와 요청 키가 다르다(목표 장면, 몰리지 않을 때, 처음부터 매진)
// MODE=get  : GET /trains/{TRAIN} (이 환경의 천장)
// MODE=warmup : hold(열차 3)와 get(열차 4)을 번갈아 보낸다. 기록하지 않는 예열이다.
//
// k6 설정(미리 만들어 두는 수, 최대 수, 요청 타임아웃, 기다리는 시간)은 앞으로 모든 방식에 같은 값을 쓴다(실험 5 문서).
import http from 'k6/http';
import exec from 'k6/execution';
import { Counter, Trend } from 'k6/metrics';

const MODE = __ENV.MODE || 'hold';
const TRAIN = __ENV.TRAIN || '1';
const RATE = parseInt(__ENV.RATE || '1000', 10);
const DURATION = __ENV.DURATION || '60s';
const RUN = __ENV.RUN || 'run';
const BASE = __ENV.BASE || 'http://127.0.0.1:18080';
const OUT = __ENV.OUT || '.';

export const options = {
  discardResponseBodies: true,
  summaryTrendStats: ['p(50)', 'p(95)', 'p(99)', 'max', 'count'],
  scenarios: {
    main: {
      executor: 'constant-arrival-rate',
      rate: RATE,
      timeUnit: '1s',
      duration: DURATION,
      preAllocatedVUs: parseInt(__ENV.PRE || '200', 10),
      maxVUs: parseInt(__ENV.MAX || '10000', 10),
      // 요청 타임아웃(60초)보다 길게 둔다. 짧으면 끝 무렵의 요청이 타임아웃이 아니라 중단으로 잡힌다. k6 기본값은 30초다.
      gracefulStop: '90s',
    },
  },
};

// 결과의 분류. 201과 409가 아닌 결과는 모두 목표의 둘째 기준에 든다(ADR 0008).
const res201 = new Counter('res_201');
const res409 = new Counter('res_409');
const res200 = new Counter('res_200');
const res5xx = new Counter('res_5xx');
const resTimeout = new Counter('res_timeout');
const resConn = new Counter('res_conn');
const resOther = new Counter('res_other');
const dur201 = new Trend('dur_201', true);
const dur409 = new Trend('dur_409', true);
const dur200 = new Trend('dur_200', true);

// k6 요청 타임아웃의 오류 코드
const REQUEST_TIMEOUT = 1050;

function record(res, expected) {
  const d = res.timings.duration;
  if (res.status === 0) {
    if (res.error_code === REQUEST_TIMEOUT) resTimeout.add(1);
    else resConn.add(1);
  } else if (res.status >= 500) {
    res5xx.add(1);
  } else if (expected === 'hold' && res.status === 201) {
    res201.add(1); dur201.add(d);
  } else if (expected === 'hold' && res.status === 409) {
    res409.add(1); dur409.add(d);
  } else if (expected === 'get' && res.status === 200) {
    res200.add(1); dur200.add(d);
  } else {
    resOther.add(1);
  }
}

function hold(train) {
  const i = exec.scenario.iterationInTest;
  const res = http.post(`${BASE}/trains/${train}/holds`, '{"seats":1}', {
    headers: {
      'Content-Type': 'application/json',
      'X-User-Id': `${RUN}-u-${i}`,
      'Idempotency-Key': `${RUN}-k-${i}`,
    },
    timeout: '60s',
  });
  record(res, 'hold');
}

function get(train) {
  const res = http.get(`${BASE}/trains/${train}`, { timeout: '60s' });
  record(res, 'get');
}

export default function () {
  if (MODE === 'hold') hold(TRAIN);
  else if (MODE === 'get') get(TRAIN);
  else if (exec.scenario.iterationInTest % 2 === 0) hold('3');
  else get('4');
}

function count(data, name) {
  const m = data.metrics[name];
  return m ? m.values.count : 0;
}

function trend(data, name) {
  const m = data.metrics[name];
  if (!m) return 'n/a';
  const v = m.values;
  return `p50=${v['p(50)'].toFixed(1)} p95=${v['p(95)'].toFixed(1)} p99=${v['p(99)'].toFixed(1)} max=${v.max.toFixed(1)} n=${v.count}`;
}

export function handleSummary(data) {
  const line = [
    `run=${RUN} mode=${MODE} train=${TRAIN} rate=${RATE} duration=${DURATION}`,
    `201=${count(data, 'res_201')} 409=${count(data, 'res_409')} 200=${count(data, 'res_200')}`,
    `5xx=${count(data, 'res_5xx')} timeout=${count(data, 'res_timeout')} conn=${count(data, 'res_conn')} other=${count(data, 'res_other')}`,
    `dropped=${count(data, 'dropped_iterations')} vus_peak=${data.metrics.vus ? data.metrics.vus.values.max : 'n/a'} vus_allocated=${data.metrics.vus_max ? data.metrics.vus_max.values.max : 'n/a'}`,
    `dur_201(ms) ${trend(data, 'dur_201')}`,
    `dur_409(ms) ${trend(data, 'dur_409')}`,
    `dur_200(ms) ${trend(data, 'dur_200')}`,
  ].join('\n') + '\n';
  return {
    stdout: line,
    [`${OUT}/${RUN}-summary.json`]: JSON.stringify(data, null, 2),
    [`${OUT}/${RUN}-summary.txt`]: line,
  };
}
