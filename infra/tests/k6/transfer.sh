#!/usr/bin/env bash
# 한 지갑 집중 송금 실험 (로컬). 결과: infra/evidence/<시각>_transfer_<MODE>[_LABEL].txt
#   MODE=spread ./infra/tests/k6/transfer.sh   # 분산 (비교 기준)
#   MODE=hot    ./infra/tests/k6/transfer.sh   # 한 지갑에 집중
#   MODE=lock   ./infra/tests/k6/transfer.sh   # 집중 + 그 지갑의 락을 다른 세션이 LOCK_SECONDS초 동안 붙잡음
# 선택: VUS=50 DURATION=30s LOCK_SECONDS=60 LABEL=after
# 준비: 테스트용 DB zippay_load에 연결한 백엔드 (원장은 지울 수 없어서 개발 DB에는 돌리지 않는다)
#   docker exec zippay-postgres createdb -U zippay zippay_load
#   DB_URL=jdbc:postgresql://localhost:5432/zippay_load ./gradlew bootRun
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
MODE="${MODE:?MODE=spread|hot|lock 중 하나를 지정하세요}"
case "$MODE" in spread|hot|lock) ;; *) echo "MODE는 spread, hot, lock 중 하나: $MODE"; exit 1 ;; esac
VUS="${VUS:-50}"
LOCK_SECONDS="${LOCK_SECONDS:-60}"
if [ "$MODE" = lock ]; then DURATION="${DURATION:-$((LOCK_SECONDS + 30))s}"; else DURATION="${DURATION:-30s}"; fi
export BASE_URL="${BASE_URL:-http://localhost:8080}"
DB=zippay_load
OUT="$ROOT/evidence/$(date +%Y%m%d_%H%M%S)_transfer_${MODE}${LABEL:+_$LABEL}.txt"
sql() { docker exec zippay-postgres psql -U zippay -d "$DB" -qAt -v ON_ERROR_STOP=1 -c "$1"; }

# --- 사전 점검: 백엔드가 떠 있고, 개발 DB가 아니라 테스트용 DB에 붙어 있는지
curl -sf -o /dev/null --max-time 5 "$BASE_URL/actuator/health" || { echo "백엔드가 응답하지 않습니다: $BASE_URL"; exit 1; }
APP="datname = '$DB' and application_name = 'PostgreSQL JDBC Driver'"
[ "$(sql "select count(*) from pg_stat_activity where $APP")" -gt 0 ] || {
  echo "백엔드가 $DB 에 연결돼 있지 않습니다. DB_URL을 확인하세요 (개발 DB에 부하를 주지 않도록 중단)"; exit 1; }

TMP="$(mktemp -d)"
PIDS=""
cleanup() { for p in $PIDS; do kill "$p" 2>/dev/null || true; wait "$p" 2>/dev/null || true; done; rm -rf "$TMP"; }
trap cleanup EXIT

# --- 1초마다: 락을 기다리느라 묶여 있는 백엔드 커넥션 수
( while true; do sql "select count(*) from pg_stat_activity where $APP and wait_event_type = 'Lock'" >> "$TMP/waiting" 2>/dev/null || true; sleep 1; done ) &
PIDS="$PIDS $!"

# --- lock: 송금이 시작되고 10초 뒤, 받는 지갑의 행 락을 잡고 놓지 않는 세션을 만든다
if [ "$MODE" = lock ]; then
  before="$(sql "select coalesce(max(id), 0) from ledger_transactions")"
  ( until [ "$(sql "select count(*) from ledger_transactions where type = 'TRANSFER' and id > $before")" -gt 0 ]; do sleep 1; done
    sleep 10
    echo ">> 락 붙잡기 시작 (${LOCK_SECONDS}초)"
    sql "select w.id from wallets w join users u on u.id = w.user_id where u.email like 'hot-%' order by w.id desc limit 1 for update of w; select pg_sleep($LOCK_SECONDS)" > /dev/null
    echo ">> 락 해제" ) &
  PIDS="$PIDS $!"
fi

echo "== $MODE: 동시 송금 ${VUS}명, $DURATION (계정 준비에 시간이 조금 걸립니다)"
k6 run --quiet -e MODE="$MODE" -e VUS="$VUS" -e DURATION="$DURATION" -e BASE_URL="$BASE_URL" "$ROOT/tests/k6/transfer.js" > "$TMP/k6"

{
  echo "# 송금 실험: $MODE${LABEL:+ ($LABEL)} — $(date '+%Y-%m-%d %H:%M'), 커밋 $(git -C "$ROOT" rev-parse --short HEAD)"
  echo "동시 송금 ${VUS}명 · ${DURATION}$([ "$MODE" = lock ] && echo " · 락 ${LOCK_SECONDS}초 점유") · 로컬 맥 1대에서 측정 (같은 환경의 전후 비교용)"
  cat "$TMP/k6"
  echo "락을 기다린 커넥션: 최대 $(sort -n "$TMP/waiting" | tail -1)개 (1초 간격 관찰, 커넥션 풀 기본값 10)"
  echo "원장과 잔액이 다른 지갑: $(sql "select count(*) from (select w.id from wallets w left join ledger_entries e on e.wallet_id = w.id group by w.id, w.balance having w.balance <> coalesce(sum(e.amount), 0)) x")개"
} | tee "$OUT"
echo "저장: infra/evidence/$(basename "$OUT")"
