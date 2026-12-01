#!/usr/bin/env bash
# CI에서 gitleaks 바이너리를 버전 고정 + 체크섬 확인 후 설치한다 (install-trivy.sh와 같은 이유: 움직이는 액션 태그 대신 고정 릴리스)
set -euo pipefail
V="${GITLEAKS_VERSION:?GITLEAKS_VERSION을 지정하세요}"
TMP="$(mktemp -d)"; cd "$TMP"
BASE="https://github.com/gitleaks/gitleaks/releases/download/v${V}"
F="gitleaks_${V}_linux_x64.tar.gz"
curl -sSfL -o "$F" "$BASE/$F"
curl -sSfL -o checksums.txt "$BASE/gitleaks_${V}_checksums.txt"
grep " ${F}\$" checksums.txt | sha256sum -c -
tar xzf "$F" gitleaks
sudo install -m 0755 gitleaks /usr/local/bin/gitleaks
gitleaks version
