#!/usr/bin/env bash
# 정적 분석·이미지 스캔 한 번에 → infra/evidence/<시각>_scan/
# 준비(Mac): brew install trivy checkov helm   (checkov는 pip install checkov 도 가능)
# 사용(zippay 루트): IMAGE_REPO=<Docker Hub 계정> IMAGE_TAG=<커밋 SHA> ./infra/scripts/scan.sh
#
# 무엇을 보나
#   1) Terraform: Checkov 기본 규칙 + zippay 사용자 정의 정책(infra/policy/checkov, Policy as Code)
#      — 기본 규칙은 AWS·Azure·GCP용이라 cloudstack_* 리소스에는 0건이 정상(검사 대상 없음)
#   2) 정책 자체 시험: 일부러 어긴 코드(infra/policy/tests/bad)에서 5개 규칙이 모두 실패해야 통과
#   3) Dockerfile·GitHub Actions: Checkov
#   4) Helm 차트(렌더링 결과)·K8s values: Checkov kubernetes + Trivy config
#   5) 이미지: Trivy image (HIGH·CRITICAL)
set -uo pipefail
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"; cd "$ROOT"
: "${IMAGE_REPO:?IMAGE_REPO(Docker Hub 계정)를 지정하세요}"
IMAGE_TAG="${IMAGE_TAG:-$(git rev-parse HEAD)}"
OUT="infra/evidence/$(date +%Y%m%d_%H%M%S)_scan"; mkdir -p "$OUT"
CK=(checkov --quiet --compact --skip-download)   # --quiet: 실패한 검사만 출력
CKV=(checkov --compact --skip-download)          # 통과 목록까지(Terraform 정책 결과 기록용)
POL=infra/policy/checkov

echo "== 1) Terraform (Checkov 기본 + zippay 정책)"
"${CKV[@]}" -d infra/terraform --framework terraform --external-checks-dir "$POL" | tee "$OUT/1_terraform_checkov.txt" | tail -5

echo "== 2) 정책 자체 시험 (위반 예제에서 5건 실패해야 정상)"
"${CK[@]}" -d infra/policy/tests/bad --framework terraform --external-checks-dir "$POL" \
  --check CKV_ZIPPAY_1,CKV_ZIPPAY_2,CKV_ZIPPAY_3,CKV_ZIPPAY_4,CKV_ZIPPAY_5 > "$OUT/2_policy_selftest.txt"
n=$(grep -c "FAILED for resource" "$OUT/2_policy_selftest.txt" || true)
echo "   위반 예제 실패 ${n}건 / 기대 5건 → $([ "$n" = 5 ] && echo '정책 동작 ✓' || echo '정책 확인 필요 ✗')" | tee -a "$OUT/2_policy_selftest.txt"

echo "== 3) Dockerfile·GitHub Actions (Checkov)"
"${CK[@]}" -f backend/Dockerfile -f frontend/Dockerfile --framework dockerfile | tee "$OUT/3_dockerfile_checkov.txt" | tail -3
"${CK[@]}" -d .github --framework github_actions | tee "$OUT/3_gha_checkov.txt" | tail -3

echo "== 4) Helm 차트 렌더링 → Checkov kubernetes, Trivy config"
helm template zippay infra/helm/zippay -n zippay \
  --set image.repository="$IMAGE_REPO" --set image.tag="$IMAGE_TAG" \
  --set backend.dbUrl=jdbc:postgresql://192.0.2.1:5432/zippay --set networkPolicy.dbCidr=192.0.2.1/32 \
  > "$OUT/zippay-rendered.yaml"
"${CK[@]}" -f "$OUT/zippay-rendered.yaml" --framework kubernetes | tee "$OUT/4_k8s_checkov.txt" | tail -3
# Trivy는 대상을 하나씩 받는다(여러 개를 주면 실패). Helm 차트는 Trivy가 스스로 렌더링한다
: > "$OUT/4_trivy_config.txt"
for t in infra/helm/zippay infra/k8s infra/terraform backend/Dockerfile frontend/Dockerfile; do
  echo "### $t" >> "$OUT/4_trivy_config.txt"
  trivy config --quiet "$t" >> "$OUT/4_trivy_config.txt" 2>&1
done
grep -E "^###|Failures:" "$OUT/4_trivy_config.txt"

echo "== 5) 이미지 (Trivy, HIGH·CRITICAL)"
for app in backend frontend; do
  trivy image --quiet --severity HIGH,CRITICAL "$IMAGE_REPO/zippay-$app:$IMAGE_TAG" > "$OUT/5_trivy_image_$app.txt" 2>&1
  echo "   $app: $(grep -E '^Total:' "$OUT/5_trivy_image_$app.txt" | head -3 | tr '\n' ' ')"
done

echo "결과: $OUT"
