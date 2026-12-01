#!/usr/bin/env bash
# lb 정적 파일 캐시 효과 측정 — 같은 부하(RATE RPS × DURATION)를 캐시 적용 전후에 걸고 비교한다.
#   클라이언트: k6 응답 시간 / 서버: lb 로그의 rt(lb 처리 전체)·urt(뒤쪽 K8s까지 간 시간, 캐시 HIT이면 "-")
#   히트율 = 뒤쪽(K8s)까지 가지 않고 lb가 바로 준 비율
# 사용 (zippay 루트, VPN): NAME=before RATE=100 ./infra/tests/cache_test.sh
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
LB="$(terraform -chdir="$ROOT/terraform" output -raw lb_ip)"
OUT="$ROOT/evidence/$(date +%Y%m%d_%H%M%S)_cache_${NAME:-test}"
LOG=/var/log/nginx/zippay_timing.log
start=$(ssh ubuntu@"$LB" "sudo wc -l < $LOG")
k6 run -q -e BASE_URL="https://$LB" -e RATE="${RATE:-100}" -e DURATION="${DURATION:-1m}" \
  "$ROOT/tests/k6/static.js" 2>&1 | tee "$OUT.k6.txt"
sleep 2
ssh ubuntu@"$LB" "sudo tail -n +$((start + 1)) $LOG" | grep '"GET /assets/' > "$OUT.lb.log" || true
python3 - "$OUT.lb.log" <<'PY' | tee "$OUT.summary.txt"
import re, statistics, sys
rows = [l for l in open(sys.argv[1]) if l.strip()]
def f(k, l):
    m = re.search(rf'\b{k}=(\S+)', l); return m.group(1) if m else '-'
rt = sorted(float(f('rt', l)) for l in rows)
# urt는 재시도하면 "1.000, 0.025"처럼 쉼표+공백으로 여러 값 — 마지막(실제 응답한 서버) 값을 쓴다
def urt_of(l):
    m = re.search(r'urt=(.*?) uct=', l); v = re.findall(r'[\d.]+', m.group(1)) if m else []
    return float(v[-1]) if v else None
up = [l for l in rows if urt_of(l) is not None]
urt = sorted(urt_of(l) for l in up)
cs = {}
for l in rows: cs[f('cs', l)] = cs.get(f('cs', l), 0) + 1
q = lambda a, p: a[min(len(a) - 1, int(len(a) * p))] if a else 0
n = len(rows)
print(f"lb 로그 /assets/ 요청 {n}건 · 뒤쪽(K8s)까지 간 요청 {len(up)}건 → 히트율 {(n - len(up)) / max(1, n) * 100:.1f}%")
print(f"캐시 상태(cs): {cs}")
print(f"lb 처리 시간 rt: p50 {q(rt, .5) * 1000:.1f}ms · p95 {q(rt, .95) * 1000:.1f}ms · 최대 {rt[-1] * 1000 if rt else 0:.1f}ms")
print(f"뒤쪽 응답 urt (간 요청만): p50 {q(urt, .5) * 1000:.1f}ms · p95 {q(urt, .95) * 1000:.1f}ms")
PY
echo "기록: $OUT.*"
