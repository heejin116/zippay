#!/usr/bin/env bash
# S4 보안 사고 — "침해된 서버가 밖으로 데이터를 보낼 수 있는가"를 모의로 확인한다.
# 실제 공격 도구·악성코드·실제 데이터는 쓰지 않는다(과제 안전 규칙). 하는 일은 curl로 더미 문자열을 외부 HTTPS에 보내 보는 것뿐:
#   연결이 맺어지면 = 유출 경로가 열려 있다 / 시간 초과·거부 = 막혀 있다.
# 대상(공격자 서버 역할): example.com (IANA 예약 도메인, 받은 데이터를 쓰지 않음)
#
# 확인하는 곳
#   ① DB VM(db01·db02) — 결제 데이터가 있는 서버. 격리망, VR Egress + ufw
#   ② lb VM — 입구 서버
#   ③ zippay 네임스페이스의 임시 파드 — 앱 계층이 침해된 경우(NetworkPolicy)
#
# 사용 (zippay 루트, VPN, KUBECONFIG): NAME=before ./infra/scripts/s4_egress_check.sh
set -uo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
INV="$ROOT/ansible/inventory.ini"
MARKS="$ROOT/evidence/.incident_marks"
OUT="$ROOT/evidence/$(date +%Y%m%d_%H%M%S)_s4_egress_${NAME:-check}.log"
TARGET="https://example.com/"
DUMMY='{"note":"S4 drill - DUMMY DATA, NOT REAL","card":"0000-0000-0000-0000"}'
CURL="curl -s -o /dev/null -w '%{http_code} %{time_total}s' --max-time 5 -X POST -H 'Content-Type: application/json' -d '$DUMMY' $TARGET"

log() { local m="[$(date +%H:%M:%S)] $*"; echo "$m" | tee -a "$OUT"; echo "$(date +%H:%M:%S) 점검: $*" >> "$MARKS" 2>/dev/null || true; }
verdict() { case "$1" in 000*|"") echo "막힘 ($1)";; *) echo "열림 — 외부로 전송됨 (HTTP $1)";; esac; }

log "S4 외부 통신 점검 시작 · 대상 $TARGET · 더미 데이터만 전송"
# ssh -n: ssh가 while의 표준입력(인벤토리 목록)을 먹어 첫 서버만 점검되던 버그 수정(12/1 1차에서 lb만 찍힘)
while read -r name rest; do
  host=$(echo "$rest" | sed -nE 's/.*ansible_host=([^ ]+).*/\1/p'); port=$(echo "$rest" | sed -nE 's/.*ansible_port=([^ ]+).*/\1/p')
  r=$(ssh -n -o ConnectTimeout=5 -o BatchMode=yes -o LogLevel=ERROR -p "${port:-22}" "ubuntu@$host" "$CURL" 2>/dev/null || true)
  log "${name%%-*}: $(verdict "$r")"
done < <(grep -E '^(lb|db)[0-9]*-' "$INV")

# 앱 계층: zippay 네임스페이스에 임시 파드(서비스와 무관한 라벨)를 띄워 같은 요청. NetworkPolicy default-deny가 적용된다
r=$(kubectl -n zippay run s4-egress-probe --rm -i --restart=Never --quiet \
      --image=curlimages/curl:8.11.1 --labels=app.kubernetes.io/name=s4-egress-probe \
      --overrides='{"spec":{"securityContext":{"runAsNonRoot":true,"runAsUser":100},"automountServiceAccountToken":false}}' \
      -- sh -c "$CURL" 2>/dev/null || true)
log "zippay 파드: $(verdict "$(echo "$r" | tail -1)")"
log "끝 · 기록 $OUT"
