// 송금 부하 + 무관한 조회 (k6) — 한 지갑에 송금이 몰리면 상관없는 요청까지 느려지는지 본다.
// 실행은 transfer.sh로 한다 (테스트용 DB 확인, 락 대기 기록, 장애 재현을 함께 한다).
//   MODE=spread : 보내는 지갑·받는 지갑이 거의 겹치지 않음 (비교 기준)
//   MODE=hot    : 모두 한 지갑으로 송금 (lock 실험도 같은 부하에 락 붙잡기만 더한다)
// 두 가지를 동시에 돌린다
//   transfer : VUS명이 응답을 받는 대로 다음 송금을 보낸다
//   probe    : 송금과 무관한 사용자가 초당 5번 지갑을 조회한다. 응답이 늦어져도 초당 횟수는 유지한다
//              (30초씩 막히면 동시에 150건이 쌓이므로 가상 사용자를 200명 미리 만들어 둔다)
import http from 'k6/http';
import exec from 'k6/execution';
import { Counter, Trend } from 'k6/metrics';

const BASE_URL = __ENV.BASE_URL || 'http://localhost:8080';
const HOT = (__ENV.MODE || 'spread') !== 'spread';
const VUS = Number(__ENV.VUS || 50);
const DURATION = __ENV.DURATION || '30s';
const RUN = Date.now();                       // 실행마다 새 계정을 만든다
const PASSWORD = 'k6-load-test!';             // 테스트 전용
const TIMEOUT = '100s';                       // 서버가 끝까지 기다리는 시간을 재려고 k6 쪽은 넉넉히 둔다

const transferMs = new Trend('transfer_ms');
const transferCount = new Counter('transfer_count');   // 태그 status
const probeMs = new Trend('probe_ms');
const probeCount = new Counter('probe_count');
// 요약에 상태 코드별 수를 남기려면 그 태그의 기준이 있어야 한다 → 항상 통과하는 기준을 단다 (판정용 아님)
const STATUSES = ['201', '200', '422', '500', '503', '0'];
const thresholds = {};
for (const s of STATUSES) {
  thresholds[`transfer_count{status:${s}}`] = ['count>=0'];
  thresholds[`probe_count{status:${s}}`] = ['count>=0'];
}

export const options = {
  setupTimeout: '5m',
  summaryTrendStats: ['med', 'p(95)', 'max'],
  thresholds,
  scenarios: {
    transfer: { executor: 'constant-vus', vus: VUS, duration: DURATION, exec: 'transfer', gracefulStop: '100s' },
    probe: { executor: 'constant-arrival-rate', rate: 5, timeUnit: '1s', duration: DURATION, exec: 'probe',
             preAllocatedVUs: 200, maxVUs: 500, gracefulStop: '100s' },
  },
};

const uuidv4 = () => 'xxxxxxxx-xxxx-4xxx-yxxx-xxxxxxxxxxxx'.replace(/[xy]/g, (c) => {
  const r = (Math.random() * 16) | 0;
  return (c === 'x' ? r : (r & 0x3) | 0x8).toString(16);
});

// 한 스크립트가 여러 사용자로 요청하므로 쿠키를 헤더로 직접 보낸다 (k6의 자동 쿠키는 로그인 직후 비운다)
const headers = (token, extra) => ({ 'Content-Type': 'application/json', Cookie: `access_token=${token}`, ...extra });

function must(res, status, what) {
  if (res.status !== status) throw new Error(`준비 실패(${what}): HTTP ${res.status} ${res.body}`);
  return res;
}

function createMember(email, charge) {
  const body = JSON.stringify({ email, password: PASSWORD });
  const json = { headers: { 'Content-Type': 'application/json' } };
  must(http.post(`${BASE_URL}/api/auth/signup`, body, json), 201, '가입');
  const token = must(http.post(`${BASE_URL}/api/auth/login`, body, json), 204, '로그인').cookies.access_token[0].value;
  http.cookieJar().clear(BASE_URL);
  const wallet = must(http.post(`${BASE_URL}/api/wallets`, '{"currency":"KRW"}', { headers: headers(token) }), 201, '지갑').json('id');
  if (charge) {
    must(http.post(`${BASE_URL}/api/wallets/${wallet}/charges`, `{"amount":"${charge}"}`,
      { headers: headers(token, { 'Idempotency-Key': uuidv4() }) }), 201, '충전');
  }
  return { email, token, wallet };
}

export function setup() {
  const senders = [];
  const recipients = [];
  for (let i = 0; i < VUS; i++) {
    senders.push(createMember(`sender-${RUN}-${i}@load.test`, 1000000));
    if (!HOT) recipients.push(createMember(`recipient-${RUN}-${i}@load.test`).email);
  }
  if (HOT) recipients.push(createMember(`hot-${RUN}@load.test`).email);   // transfer.sh가 이 이메일로 지갑을 찾는다
  return { senders, recipients, bystander: createMember(`bystander-${RUN}@load.test`) };
}

export function transfer(data) {
  const i = exec.scenario.iterationInTest;
  const from = data.senders[i % data.senders.length];
  const body = JSON.stringify({ recipientEmail: data.recipients[i % data.recipients.length], amount: '1' });
  const res = http.post(`${BASE_URL}/api/wallets/${from.wallet}/transfers`, body,
    { headers: headers(from.token, { 'Idempotency-Key': uuidv4() }), timeout: TIMEOUT });
  transferMs.add(res.timings.duration);
  transferCount.add(1, { status: String(res.status) });
}

export function probe(data) {
  const { wallet, token } = data.bystander;
  const res = http.get(`${BASE_URL}/api/wallets/${wallet}`, { headers: headers(token), timeout: TIMEOUT });
  probeMs.add(res.timings.duration);
  probeCount.add(1, { status: String(res.status) });
}

export function handleSummary(data) {
  const m = data.metrics;
  const count = (name, s) => (m[`${name}{status:${s}}`] ? m[`${name}{status:${s}}`].values.count : 0);
  const row = (label, trend, counter, okStatus) => {
    const t = m[trend] ? m[trend].values : { med: 0, 'p(95)': 0, max: 0 };
    const total = m[counter] ? m[counter].values.count : 0;
    const ok = count(counter, okStatus);
    const failed = STATUSES.filter((s) => s !== okStatus && count(counter, s) > 0)
      .map((s) => `${s === '0' ? '응답 없음' : s}: ${count(counter, s)}`).join(', ');
    return `${label} | ${total} | ${ok} | ${total - ok}${failed ? ` (${failed})` : ''} | `
      + `${t.med.toFixed(0)} | ${t['p(95)'].toFixed(0)} | ${t.max.toFixed(0)}`;
  };
  return {
    stdout: ['', '요청 | 전체 | 성공 | 실패 | 중앙값 ms | p95 ms | 최대 ms', '---|---|---|---|---|---|---',
      row('송금', 'transfer_ms', 'transfer_count', '201'),
      row('무관한 조회', 'probe_ms', 'probe_count', '200'), ''].join('\n'),
  };
}
