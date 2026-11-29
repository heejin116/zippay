#!/usr/bin/env bash
# zippay 앱 계층 배포·재배포 (K8s 단계). VM 단계 deploy.sh와 비교할 재배포 시간을 잰다.
# 사용: IMAGE_REPO=<Docker Hub 계정> IMAGE_TAG=<커밋 SHA> ./infra/k8s/deploy-app.sh
# 롤백: helm -n zippay rollback zippay  (직전 revision)
# HPA: HPA=true 를 붙이면 백엔드 HPA(최소 2·최대 4, CPU 70%)를 켠다. 빼면 끈다(파드 2개 고정)
set -euo pipefail
cd "$(dirname "$0")"
: "${IMAGE_REPO:?IMAGE_REPO(Docker Hub 계정)를 지정하세요}"
IMAGE_TAG="${IMAGE_TAG:-$(git rev-parse HEAD)}"

DB_IP="$(terraform -chdir=../terraform output -raw db_ip)"   # VR 포트포워딩 주소
# DB 포트(db01·db02 순, 예: 5432 5433) → JDBC 다중 호스트. targetServerType=primary로 지금의 primary에만 붙는다
#   승격(db02가 primary)하면 커넥션 풀이 끊긴 연결을 버리고 다시 붙을 때 db02를 고른다 — Terraform·재배포 불필요
#   connectTimeout=3: 죽은 DB에서 오래 기다리지 않고 다음 호스트로, hostRecheckSeconds=2: primary 여부를 자주 다시 확인
DB_PORTS="$(terraform -chdir=../terraform output -json db_ports | tr -d '[] ' )"   # "5432,5433"
DB_HOSTS="$(echo "$DB_PORTS" | tr ',' '\n' | sed "s/^/${DB_IP}:/" | paste -sd, -)"
DB_URL="jdbc:postgresql://${DB_HOSTS}/zippay?targetServerType=primary&connectTimeout=3&hostRecheckSeconds=2"
kubectl -n zippay get secret zippay-backend >/dev/null || { echo "Secret이 없다: ./create-secret.sh 먼저" >&2; exit 1; }

start=$(date +%s)
helm upgrade --install zippay ../helm/zippay -n zippay \
  --set image.repository="$IMAGE_REPO" \
  --set image.tag="$IMAGE_TAG" \
  --set-string backend.dbUrl="${DB_URL//,/\\,}" \
  --set networkPolicy.dbCidr="${DB_IP}/32" \
  --set "networkPolicy.dbPorts={${DB_PORTS}}" \
  --set hpa.enabled="${HPA:-false}" \
  --wait --timeout 5m
echo "배포 완료: $(( $(date +%s) - start ))초 (모든 파드 Ready까지) · DB_URL=${DB_URL}"
kubectl -n zippay get pods -o wide
