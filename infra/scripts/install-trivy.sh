#!/usr/bin/env bash
# CI에서 Trivy 바이너리를 버전 고정 + 체크섬 확인 후 설치한다.
# aquasecurity/trivy-action·setup-trivy는 쓰지 않는다:
#   2026-03-19 공급망 공격으로 trivy-action 태그 대부분과 setup-trivy 태그가 악성 커밋으로 바뀌고
#   Trivy v0.69.4(바이너리)·v0.69.5/0.69.6(Docker Hub 이미지)가 악성으로 배포됐다(GHSA-69fq-xp46-6x23, CVE-2026-33634).
#   → 움직일 수 있는 태그 대신 고정 버전 릴리스 파일을 받고 sha256을 검증한다.
set -euo pipefail
V="${TRIVY_VERSION:?TRIVY_VERSION을 지정하세요}"
case "$V" in 0.69.4|0.69.5|0.69.6) echo "악성으로 확인된 Trivy 버전($V)" >&2; exit 1;; esac
TMP="$(mktemp -d)"; cd "$TMP"
BASE="https://github.com/aquasecurity/trivy/releases/download/v${V}"
F="trivy_${V}_Linux-64bit.tar.gz"
curl -sSfL -o "$F" "$BASE/$F"
curl -sSfL -o checksums.txt "$BASE/trivy_${V}_checksums.txt"
grep " ${F}\$" checksums.txt | sha256sum -c -
tar xzf "$F" trivy
sudo install -m 0755 trivy /usr/local/bin/trivy
trivy --version
