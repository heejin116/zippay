#!/usr/bin/env bash
# JWT 서명 키 교체 절차 — 키가 유출됐을 수 있으면 "지우기"가 아니라 "교체"한다.
# 옛 키로 서명된 토큰(로그인 쿠키)은 교체 즉시 무효가 된다 = 유출된 키로 위조한 토큰도 무효.
# 영향: 모든 사용자가 다시 로그인해야 한다(액세스 토큰만 쓰는 현재 구조).
#
# 순서: ① 시험 계정으로 로그인해 옛 키 토큰 확보 → ② 새 키 생성·secrets.yml 갱신(값은 출력하지 않음)
#       → ③ K8s Secret 갱신 → ④ backend 롤링 재시작 → ⑤ 옛 토큰 거부(401)·새 로그인 성공(200) 확인
# 사용 (zippay 루트, VPN, KUBECONFIG): ./infra/scripts/rotate_jwt.sh
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
SECRETS="$ROOT/ansible/secrets.yml"
MARKS="$ROOT/evidence/.incident_marks"
LB=$(grep -A1 '^\[lb\]' "$ROOT/ansible/inventory.ini" | sed -nE 's/.*ansible_host=([^ ]+).*/\1/p')
API="https://$LB/api"
JAR="$(mktemp)"; trap 'rm -f "$JAR"' EXIT
t0=$(date +%s)
say() { local m="[$(date +%H:%M:%S) +$(( $(date +%s) - t0 ))s] $*"; echo "$m"; echo "$(date +%H:%M:%S) 키교체: $*" >> "$MARKS" 2>/dev/null || true; }
code() { curl -sk -o /dev/null -w '%{http_code}' --max-time 5 "$@"; }

EMAIL="s4-rotation-drill@zippay.dev"
PW="Drill-$(openssl rand -hex 8)!"
J() { printf '{"email":"%s","password":"%s"}' "$EMAIL" "$PW"; }

say "시작"
# ① 시험 계정(매번 새 비밀번호라 처음 한 번만 가입 성공, 이후는 409 → 비밀번호를 모르므로 이메일을 바꿔 가입)
c=$(code -X POST -H 'Content-Type: application/json' -d "$(J)" "$API/auth/signup")
if [ "$c" != 201 ] && [ "$c" != 200 ]; then EMAIL="s4-rotation-$(date +%s)@zippay.dev"; c=$(code -X POST -H 'Content-Type: application/json' -d "$(J)" "$API/auth/signup"); fi
[ "$(code -c "$JAR" -X POST -H 'Content-Type: application/json' -d "$(J)" "$API/auth/login")" = 204 ] || { say "시험 로그인 실패"; exit 1; }
before=$(code -b "$JAR" "$API/users/me")
say "1/5 옛 키 토큰 확보 — /users/me $before (가입 $c)"
[ "$before" = 200 ] || { say "로그인 상태 확인 실패"; exit 1; }

# ② 새 키 (값은 화면·로그에 남기지 않는다)
NEW=$(openssl rand -base64 48 | tr -d '\n')
NEW="$NEW" python3 - "$SECRETS" <<'PY'
import os, re, sys
p = sys.argv[1]; s = open(p).read()
s2, n = re.subn(r'(?m)^jwt_secret:.*$', 'jwt_secret: "' + os.environ["NEW"] + '"', s)
if n != 1: sys.exit("secrets.yml에서 jwt_secret 줄을 하나 찾지 못했다")
open(p, "w").write(s2 if s2.endswith("\n") else s2 + "\n")
PY
unset NEW
say "2/5 새 키 생성, secrets.yml 갱신 (값 출력 안 함)"

# ③ Secret 갱신
"$ROOT/k8s/create-secret.sh" >/dev/null
say "3/5 K8s Secret 갱신"

# ④ 롤링 재시작 (maxUnavailable 0 — 새 파드가 Ready 된 뒤 옛 파드 종료, 무중단)
kubectl -n zippay rollout restart deploy/zippay-backend >/dev/null
kubectl -n zippay rollout status deploy/zippay-backend --timeout=300s >/dev/null
say "4/5 backend 롤링 재시작 완료 (새 파드 Ready)"
# rollout status는 새 파드가 Ready면 끝난다. 옛 키를 가진 옛 파드가 아직 종료 중(preStop 5초)이고 Ingress의 대상 목록 갱신도
# 몇 초 늦어, 로그인은 옛 파드·조회는 새 파드로 가면 401이 난다(12/1 2차 첫 실행에서 확인) → 옛 파드가 다 사라질 때까지 기다린다
while kubectl -n zippay get pods -l app.kubernetes.io/name=zippay-backend -o jsonpath='{range .items[*]}{.metadata.deletionTimestamp}{"\n"}{end}' | grep -q .; do sleep 1; done
sleep 3
say "4/5 옛 파드 종료 확인 (옛 키를 가진 파드 없음)"

# ⑤ 확인 (새 로그인은 몇 번 재시도 — Ingress 대상 갱신 지연 대비)
old=$(code -b "$JAR" "$API/users/me")
new="로그인 실패"
for i in 1 2 3 4 5; do
  : > "$JAR"
  if [ "$(code -c "$JAR" -X POST -H 'Content-Type: application/json' -d "$(J)" "$API/auth/login")" = 204 ]; then
    new=$(code -b "$JAR" "$API/users/me"); [ "$new" = 200 ] && break
  fi
  sleep 2
done
say "5/5 옛 토큰 /users/me $old (401이어야 함) · 새 로그인 /users/me $new (200이어야 함)"
[ "$old" = 401 ] && [ "$new" = 200 ] && say "교체 완료 — 옛 키로 서명된 토큰 무효" || { say "확인 실패"; exit 1; }
