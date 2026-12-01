#!/usr/bin/env bash
# DB primary 장애 대응 절차서(runbook)를 스크립트로 — 옛 primary 차단 확인 → standby 상태 확인 → 승격 → 앱 확인
# S1 1차(12/1): 손 명령으로 상태 확인 19초 + 승격, 순서를 기억에 의존. 새벽에 실수하기 쉬운 단계를 고정한다.
#
# 가장 중요한 안전장치: 옛 primary가 아직 쓰기를 받고 있으면 승격하지 않는다(primary 2대 = split-brain → 데이터 갈라짐).
# 옛 primary에 SSH가 되면 PostgreSQL 자동 시작을 꺼서(재부팅해도 primary로 살아나지 않게) 격리한다.
#
# 사용 (zippay 루트, VPN): ./infra/scripts/db_failover.sh
# 진행 시각은 incident_recorder.py 타임라인에도 남는다(evidence/.incident_marks)
set -uo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
INV="$ROOT/ansible/inventory.ini"
MARKS="$ROOT/evidence/.incident_marks"
t0=$(date +%s)
say() { local m="[$(date +%H:%M:%S) +$(( $(date +%s) - t0 ))s] $*"; echo "$m"; echo "$(date +%H:%M:%S) 절차서: $*" >> "$MARKS"; }
die() { say "중단: $*"; exit 1; }

line() { grep -E "db_role=$1" "$INV" | head -1; }
P=$(line primary); S=$(line standby)
[ -n "$P" ] && [ -n "$S" ] || die "인벤토리에서 primary·standby를 찾지 못했다"
host() { echo "$1" | sed -E 's/.*ansible_host=([^ ]+).*/\1/'; }
port() { echo "$1" | sed -E 's/.*ansible_port=([^ ]+).*/\1/'; }
PN=$(echo "$P" | awk '{print $1}'); SN=$(echo "$S" | awk '{print $1}')
pssh() { ssh -o ConnectTimeout=3 -o BatchMode=yes -o LogLevel=ERROR -p "$(port "$P")" "ubuntu@$(host "$P")" "$@"; }
sssh() { ssh -o ConnectTimeout=3 -o BatchMode=yes -o LogLevel=ERROR -p "$(port "$S")" "ubuntu@$(host "$S")" "$@"; }
LB=$(grep -A1 '^\[lb\]' "$INV" | sed -nE 's/.*ansible_host=([^ ]+).*/\1/p')

say "시작 — primary $PN · standby $SN"

# 1) 옛 primary가 정말 죽었는가 (살아 있으면 승격 금지)
if out=$(pssh "sudo -u postgres psql -tAc 'select pg_is_in_recovery()'" 2>/dev/null) && [ "$out" = "f" ]; then
  die "$PN 이 아직 primary로 응답한다 — 승격하면 primary 2대(split-brain). 원인부터 확인할 것"
fi
if pssh true 2>/dev/null; then
  pssh "sudo systemctl disable postgresql@16-main >/dev/null 2>&1; sudo pg_ctlcluster 16 main stop -m immediate >/dev/null 2>&1; true"
  say "1/4 $PN: PostgreSQL 응답 없음 확인, 자동 시작 끔(격리)"
else
  say "1/4 $PN: SSH 안 됨 — VM째 죽은 것으로 보임. 격리를 확인할 수 없다"
  read -r -p "    콘솔에서 $PN 이 꺼져 있는 것을 확인했으면 y: " a; [ "$a" = y ] || die "격리 미확인"
  say "1/4 $PN: 콘솔에서 꺼짐 확인(사람)"
fi

# 2) standby 상태 — 복제 중이었는지, 어디까지 받았는지(잃을 수 있는 데이터 = RPO 판단 근거)
st=$(sssh "sudo -u postgres psql -tAc \"select pg_is_in_recovery() || ' · 마지막 반영 ' || coalesce(to_char(pg_last_xact_replay_timestamp(), 'HH24:MI:SS'), '-') || ' · 받은/반영 ' || pg_last_wal_receive_lsn() || '/' || pg_last_wal_replay_lsn()\"") \
  || die "$SN 에 접속하지 못했다"
case "$st" in t*) say "2/4 $SN: standby 확인 ($st)";; *) die "$SN 이 standby가 아니다 ($st)";; esac

# 3) 승격
sssh "sudo pg_ctlcluster 16 main promote" >/dev/null || die "승격 명령 실패"
for i in $(seq 1 60); do
  [ "$(sssh "sudo -u postgres psql -tAc 'select pg_is_in_recovery()'")" = f ] && break; sleep 0.5
done
[ "$(sssh "sudo -u postgres psql -tAc 'select pg_is_in_recovery()'")" = f ] || die "30초 안에 승격이 끝나지 않았다"
say "3/4 $SN: 승격 완료 (쓰기 가능)"

# 4) 사용자 경로 확인 — lb → K8s → backend → 새 primary (없는 계정 로그인 → 401이 정상)
for i in $(seq 1 30); do
  c=$(curl -sk -o /dev/null -w '%{http_code}' --max-time 3 -X POST -H 'Content-Type: application/json' \
      -d '{"email":"runbook-check@zippay.invalid","password":"wrongpass1!"}' "https://$LB/api/auth/login")
  [ "$c" = 401 ] && break; sleep 1
done
[ "$c" = 401 ] && say "4/4 앱 확인: 로그인 경로 401 (DB까지 정상)" || say "4/4 앱 확인 실패: 마지막 응답 $c — 백엔드 로그 확인"

cat <<MSG

후속 작업 (서비스 복구 뒤, 급하지 않음)
  1) terraform.tfvars 의 db_primary_index 를 $SN 쪽으로 바꾸고 terraform apply (출력만 바뀜)
  2) terraform -chdir=infra/terraform output -raw ansible_inventory > infra/ansible/inventory.ini
  3) (cd infra/ansible && ansible-playbook site.yml --limit db -e db_init_standby=true)  — $PN 을 standby로 재구성
MSG
