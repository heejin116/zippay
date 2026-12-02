# THIRD_PARTY — 인프라에 사용한 오픈소스

인프라 설계·구축 과제에서 사용한 오픈소스의 이름, 버전, 라이선스, 출처.
버전은 저장소에 고정한 값, 또는 실제 서버·클러스터에서 확인한 값이다(확인 방법은 맨 아래).
모두 **수정하지 않고** 사용하며(설정 파일만 작성), 소스 코드를 재배포하지 않는다.

> 실제 설치 버전은 2026-12-03 클러스터(kubectl)·서버(dpkg)에서 확인. 12/6 재구축 후 다시 확인한다.

## 1. 인프라에 포함·배포되는 오픈소스 (Terraform·Ansible·Helm으로 설치)

### Kubernetes 클러스터 (Solid Cloud CKS)
| 이름 | 버전 | 라이선스 | 출처 | 쓰는 곳 |
|---|---|---|---|---|
| Kubernetes | 1.32.5 (CKS ISO `Kubernetes_1.32.5_with_Calico`) | Apache-2.0 | https://github.com/kubernetes/kubernetes | 앱 계층 |
| Calico | v3.30.0 (CKS ISO 포함) | Apache-2.0 | https://github.com/projectcalico/calico | CNI, NetworkPolicy |
| ingress-nginx (Helm 차트) | 차트 4.15.1 / 컨트롤러 v1.15.1 | Apache-2.0 | https://github.com/kubernetes/ingress-nginx | 클러스터 입구 |
| metrics-server (Helm 차트) | 차트 3.14.0 / metrics-server v0.9.0 | Apache-2.0 | https://github.com/kubernetes-sigs/metrics-server | HPA 지표 |
| prometheus-node-exporter (Helm 차트) | 차트 4.53.1 / node_exporter 1.11.1 | Apache-2.0 | https://github.com/prometheus-community/helm-charts | worker 지표 |

- CKS가 함께 설치하는 구성 요소(직접 설치하지 않음): CoreDNS v1.11.3, etcd 3.5.16, Kubernetes Dashboard v2.7.0 · metrics-scraper v1.0.8 — 모두 Apache-2.0 (https://github.com/coredns/coredns, https://github.com/etcd-io/etcd, https://github.com/kubernetes/dashboard)
- ingress-nginx는 Kubernetes 프로젝트가 2026년 3월로 유지보수를 끝냈다(이후 보안 패치 없음). 과제 범위에서는 그대로 쓰고, 상용화 시 Gateway API 등으로 옮기는 것을 리포트 한계에 적는다.

### VM (lb·DB, Ubuntu 패키지 — Ansible이 설치)
| 이름 | 버전 | 라이선스 | 출처 | 쓰는 곳 |
|---|---|---|---|---|
| nginx | 1.24.0 (1.24.0-2ubuntu7.21) | BSD-2-Clause | https://nginx.org | lb: TLS 종료·분산·정적 캐시 |
| PostgreSQL | 16.15 (16.15-0ubuntu0.24.04.1) | PostgreSQL License | https://www.postgresql.org | DB primary·standby |
| Prometheus | 2.45.3 (2.45.3+ds-2ubuntu0.3) | Apache-2.0 | https://github.com/prometheus/prometheus | 지표 수집·알림 룰 |
| Alertmanager | 0.26.0 (0.26.0+ds-1ubuntu0.3) | Apache-2.0 | https://github.com/prometheus/alertmanager | 알림 → Slack |
| blackbox_exporter | 0.24.0 (0.24.0-2ubuntu0.3) | Apache-2.0 | https://github.com/prometheus/blackbox_exporter | 합성 요청(SLI) |
| node_exporter | 1.7.0 (1.7.0-1ubuntu0.3) | Apache-2.0 | https://github.com/prometheus/node_exporter | VM 지표, textfile 지표 |
| Grafana (OSS) | 13.3.1 | AGPL-3.0 | https://github.com/grafana/grafana (apt.grafana.com) | 대시보드 |
| Grafana 대시보드 "Node Exporter Full"(ID 1860) | latest (Ansible이 내려받음) | Apache-2.0 | https://github.com/rfmoz/grafana-dashboards | 노드 대시보드 |
| apt-cacher-ng | 3.7.4 (3.7.4-1ubuntu5.24.04.1) | BSD 계열 허가 라이선스(Debian copyright) | https://www.unix-ag.uni-kl.de/~bloch/acng/ | DB용 패키지 프록시 |
| ufw | 0.36.2 (0.36.2-6) | GPL-3.0 | https://launchpad.net/ufw | 호스트 방화벽 |
| Docker Engine·Compose | Phase 1 당시 Ubuntu 패키지 | Apache-2.0 | https://github.com/moby/moby, https://github.com/docker/compose | Phase 1 web VM(현재 web VM 없음) |
- OS: Ubuntu 24.04.3 LTS (Solid Cloud 템플릿). 괄호 안은 Ubuntu 패키지 버전(lb·DB에서 dpkg로 확인, 2026-12-03)

### 컨테이너 베이스 이미지 (Dockerfile, CI가 빌드)
| 이름 | 태그 | 라이선스 | 출처 | 쓰는 곳 |
|---|---|---|---|---|
| eclipse-temurin | 21-jdk(빌드)·21-jre(실행) | OpenJDK GPL-2.0 with Classpath Exception, 이미지 정의 Apache-2.0 | https://github.com/adoptium/containers | backend 이미지 |
| node | 22-alpine (빌드 단계만, 최종 이미지에 없음) | MIT | https://github.com/nodejs/docker-node | frontend 빌드 |
| nginxinc/nginx-unprivileged | stable-alpine | 이미지 정의 Apache-2.0, nginx BSD-2-Clause | https://github.com/nginx/docker-nginx-unprivileged | frontend 이미지 |
| curlimages/curl | 8.11.1 | curl License(MIT 계열) | https://github.com/curl/curl-container | S4 외부 통신 점검용 임시 파드 |

## 2. 구축·검증에 사용한 도구 (결과물에 포함되지 않음)

| 이름 | 버전 | 라이선스 | 출처 | 쓰는 곳 |
|---|---|---|---|---|
| Terraform | 1.17.1 | BUSL-1.1 | https://github.com/hashicorp/terraform | 인프라 생성 |
| Terraform CloudStack Provider | 0.5.0 | MPL-2.0 | https://github.com/apache/cloudstack-terraform-provider | Solid Cloud 자원 |
| Ansible (ansible-core) | 2.21.6 | GPL-3.0 | https://github.com/ansible/ansible | VM 구성 |
| community.general (Ansible 컬렉션) | 13.5.1 | GPL-3.0 | https://github.com/ansible-collections/community.general | ufw 모듈 |
| Helm | v4.3.2 | Apache-2.0 | https://github.com/helm/helm | K8s 배포 |
| Checkov | 3.4.11 | Apache-2.0 | https://github.com/bridgecrewio/checkov | 정적 분석, 사용자 정의 정책 |
| Trivy | 0.76.2 | Apache-2.0 | https://github.com/aquasecurity/trivy | 설정·이미지 스캔 |
| gitleaks | 8.30.1 | MIT | https://github.com/gitleaks/gitleaks | 시크릿 스캔(pre-commit·CI) |
| k6 | 2.4.0 | AGPL-3.0 | https://github.com/grafana/k6 | 부하 테스트 |
| GitHub Actions: actions/checkout·setup-python | v4·v5 | MIT | https://github.com/actions | infra-ci, secret-scan |
| GitHub Actions: hashicorp/setup-terraform | v3 | MPL-2.0 | https://github.com/hashicorp/setup-terraform | infra-ci |
| GitHub Actions: azure/setup-helm | v4 | MIT | https://github.com/Azure/setup-helm | infra-ci |
| GitHub Actions: docker/setup-buildx·login·build-push | v3·v3·v6 | Apache-2.0 | https://github.com/docker | images |
- Trivy·gitleaks는 액션을 쓰지 않고 고정 버전 릴리스 바이너리를 sha256 확인 후 설치한다(`infra/scripts/install-*.sh`, 2026-03 trivy-action 공급망 공격 대응).

## 라이선스 조건 확인
- **AGPL-3.0 (Grafana, k6)**: 수정하지 않고 실행만 한다. Grafana는 운영자용 내부 대시보드로 사용자에게 서비스로 제공하지 않고, k6는 측정 PC의 도구다 → 소스 공개 의무가 생기는 "수정본의 네트워크 제공"에 해당하지 않음.
- **GPL-3.0 (Ansible, community.general, ufw)**: 도구·OS 패키지로 실행만 하고 재배포하지 않는다.
- **BUSL-1.1 (Terraform)**: 인프라를 정의·적용하는 용도로 사용(Terraform과 경쟁하는 제품을 제공하지 않음).
- **GPL-2.0 with Classpath Exception (OpenJDK)**: 실행 환경으로 사용. 예외 조항으로 앱 코드에 GPL 의무가 번지지 않는다.
- 사용 서비스(오픈소스 아님, 참고): Solid Cloud(Apache CloudStack 기반, 학교 제공), Docker Hub, GitHub, Slack.
- 애플리케이션(zippay backend·frontend)의 라이브러리는 인프라 과제 범위 밖이라 여기 적지 않는다. 목록은 `backend/build.gradle`, `frontend/package.json` 참고.

## 버전 확인 방법
```bash
terraform version; helm version --short; checkov --version; trivy --version; gitleaks version; k6 version; ansible --version | head -1
ansible-galaxy collection list community.general
kubectl version; kubectl get pods -A -o jsonpath='{range .items[*]}{.spec.containers[*].image}{"\n"}{end}' | sort -u
ssh ubuntu@<lb> "lsb_release -ds; dpkg-query -W nginx prometheus prometheus-alertmanager prometheus-blackbox-exporter prometheus-node-exporter grafana apt-cacher-ng ufw"
ssh -p 2211 ubuntu@<db 공인 IP> "dpkg-query -W postgresql-16"
```
