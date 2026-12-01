#!/usr/bin/env bash
# DB 백업·복구 측정 (RTO·RPO) — Phase 2(primary + standby)
#   백업: standby에서 뜬다(cron 15분, 백업 전용 디스크) → primary와 다른 VM에 보관 (Phase 1 한계 "같은 VM 백업" 해소)
#   복구: 최신 백업을 primary로 옮겨 새 DB(zippay_restore_test)에 복구 — 운영 DB는 건드리지 않는다
#   RTO(백업 복구) = 복구 소요 시간(전송 시간은 따로 표시 — 측정 PC를 거쳐 옮기므로 실제 운영보다 길다)
#   RPO: 백업 기준 상한 = 백업 주기(15분) / 복제 기준 = 장애 시점의 복제 지연(아래 [5])
# DB가 1대(db_role 없음)면 그 DB에서 백업·복구한다(Phase 1과 같은 방식)
# 사용 (zippay 루트, VPN): ./infra/scripts/backup_restore_test.sh | tee infra/evidence/$(date +%Y%m%d_%H%M%S)_backup_restore_p2.log
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
INV="$ROOT/ansible/inventory.ini"
pick() { grep -E "^db[0-9]+-.*db_role=$1" "$INV" | head -1 || true; }
first() { awk '/^\[db\]/{getline; print}' "$INV"; }
BK="$(pick standby)"; RS="$(pick primary)"; [ -n "$BK" ] || BK="$(first)"; [ -n "$RS" ] || RS="$(first)"
ip() { sed -E 's/.*ansible_host=([^ ]+).*/\1/' <<<"$1"; }
pt() { grep -oE 'ansible_port=[0-9]+' <<<"$1" | cut -d= -f2 || echo 22; }
on() { local l="$1"; shift; ssh -o LogLevel=ERROR -p "$(pt "$l")" "ubuntu@$(ip "$l")" "$@"; }
now() { date +%s.%N; }
dt() { awk -v a="$1" -v b="$2" 'BEGIN{printf "%.2f", b-a}'; }
BKN=$(awk '{print $1}' <<<"$BK"); RSN=$(awk '{print $1}' <<<"$RS")
echo "백업 $BKN · 복구 $RSN · $(date -Iseconds)"

echo "== [1] $BKN 에서 지금 백업 1회"
a=$(now); on "$BK" "sudo -u postgres /usr/local/bin/zippay-backup.sh"; b=$(now)
LATEST=$(on "$BK" "sudo ls -1t /backup/pg/ | grep '\.dump$' | head -1")
SIZE=$(on "$BK" "sudo stat -c %s /backup/pg/$LATEST")
echo "  파일 $LATEST ($SIZE bytes), 백업 $(dt "$a" "$b")s"

echo "== [2] 장애 가정: primary 데이터를 잃었다고 보고 백업으로 새 DB 복구 (on $RSN)"
c=$(now); on "$BK" "sudo cat /backup/pg/$LATEST" </dev/null | on "$RS" "cat > /tmp/zp_restore.dump"; d=$(now)
echo "  전송(측정 PC 경유) $(dt "$c" "$d")s"
on "$RS" "sudo -u postgres dropdb --if-exists zippay_restore_test"
e=$(now); on "$RS" "sudo -u postgres createdb zippay_restore_test && sudo -u postgres pg_restore -d zippay_restore_test --no-owner /tmp/zp_restore.dump"; f=$(now)
RTO=$(dt "$e" "$f")
echo "  복구 ${RTO}s"

echo "== [3] 검증: 테이블별 행 수 (원본 zippay vs 복구)"
on "$RS" 'sudo -u postgres bash -s' <<'REMOTE'
M=0
for t in $(psql -At -d zippay -c "select tablename from pg_tables where schemaname='public' order by 1"); do
  x=$(psql -At -d zippay -c "select count(*) from \"$t\""); y=$(psql -At -d zippay_restore_test -c "select count(*) from \"$t\"")
  [ "$x" = "$y" ] && fl=OK || { fl=DIFF; M=$((M+1)); }
  printf "  %-28s 원본 %7s  복구 %7s  %s\n" "$t" "$x" "$y" "$fl"
done
echo "  불일치 테이블 ${M}개 (백업 뒤에 쓰기가 있었다면 그만큼 차이 = 잃는 데이터)"
dropdb zippay_restore_test
REMOTE
on "$RS" "rm -f /tmp/zp_restore.dump"   # ubuntu 소유 파일 — postgres로는 못 지운다(/tmp sticky)

echo "== [4] RPO(백업): 주기 백업 기록 ($BKN)"
on "$BK" "sudo crontab -u postgres -l | grep zippay-backup || echo '  cron 없음'; sudo tail -n 5 /backup/pg/backup.log"

echo "== [5] RPO(복제): primary가 지금 죽으면 잃는 양 = standby가 아직 못 받은/반영 못 한 WAL"
on "$RS" "sudo -u postgres psql -At -c \"select client_addr || ' ' || state || ' ' || sync_state || ' · 미반영 ' || pg_wal_lsn_diff(pg_current_wal_lsn(), replay_lsn) || ' bytes · replay_lag ' || coalesce(replay_lag::text, '0') from pg_stat_replication\"" || true

echo
echo "RTO(백업 복구) ${RTO}s · 백업 크기 $SIZE bytes · RPO 상한: 복제 장애 시 위 [5] 미반영분, 복제까지 깨진 경우(잘못된 쓰기 등) 백업 주기 15분"
