// 프론트엔드 정적 파일(JS·CSS 등 /assets/) 부하 — lb 캐시 적용 전후 비교용 (cache_test.sh로 실행)
// 첫 화면(index.html)에서 /assets/ 경로를 뽑아 그 파일들을 도착률 고정(RATE RPS)으로 요청한다.
import http from 'k6/http';
import { check } from 'k6';
import { Counter } from 'k6/metrics';

const BASE_URL = __ENV.BASE_URL;
const RATE = Number(__ENV.RATE || 100);
const DURATION = __ENV.DURATION || '1m';
const cacheStatus = new Counter('cache_status');   // 태그 status=HIT/MISS/... (헤더 없으면 NONE)

export const options = {
  insecureSkipTLSVerify: true,   // lb 자체 서명 인증서
  scenarios: {
    static: { executor: 'constant-arrival-rate', rate: RATE, timeUnit: '1s', duration: DURATION,
              preAllocatedVUs: 50, maxVUs: 200 },
  },
  summaryTrendStats: ['avg', 'med', 'p(95)', 'p(99)', 'max'],
};

export function setup() {
  const r = http.get(`${BASE_URL}/`);
  const assets = [...new Set((r.body.match(/\/assets\/[^"' )]+/g) || []))];
  if (assets.length === 0) throw new Error('index.html에서 /assets/ 경로를 찾지 못했다');
  console.log(`정적 파일 ${assets.length}개: ${assets.join(', ')}`);
  return { assets };
}

export default function (data) {
  const path = data.assets[__ITER % data.assets.length];
  const r = http.get(`${BASE_URL}${path}`, { tags: { name: 'asset' } });
  cacheStatus.add(1, { status: r.headers['X-Cache-Status'] || 'NONE' });
  check(r, { 'status 200': (x) => x.status === 200 });
}
