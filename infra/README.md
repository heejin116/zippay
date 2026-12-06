# zippay 인프라 — Solid Cloud(Apache CloudStack) 배포

「인프라 설계 및 구축」 최종 과제. 결제 서비스 zippay를 **1순위 가용성, 2순위 보안·규제** 기준으로 설계하고, Terraform으로 만들고, 측정과 장애·보안 사고 대응으로 검증했다.

- 공개 저장소: https://github.com/heejin116/zippay
- zippay는 내가 개발 중인 개인 프로젝트이며 실제 Zip Pay(Zip Co)와는 무관하다.
- 리포트: [docs/REPORT.md](docs/REPORT.md) · 시나리오: [scenarios/](scenarios/) · AI 활용 기록: [ai-log.md](ai-log.md) · 오픈소스: [THIRD_PARTY.md](THIRD_PARTY.md)

## 구성
![전체 구성도](docs/images/architecture.png)

| 계층 | 구성 |
|---|---|
| 입구 | 가상 라우터(VR) + lb VM — nginx(TLS 종료, `/api`·`/` 분기, 정적 파일 캐시) |
| 앱 | CKS 클러스터(Kubernetes 1.32, Calico): control 1 + worker 3(N+1) · ingress-nginx(DaemonSet) · backend 2~4(HPA) · frontend 2 |
| 데이터 | PostgreSQL 16 primary + standby(비동기 스트리밍 복제), standby에서 15분 백업 |
| 관측 | lb에 Prometheus · Alertmanager(→ Slack) · Grafana · blackbox(합성 요청 SLI) |
| 망·보안 | lb·DB는 격리망(VR 방화벽·Egress — 외부로 나가는 건 lb만), 앱 계층은 Shared Network(NetworkPolicy 기본 거부), 모든 VM ufw |

자원: VM 7대 · 11 vCPU · 22 GiB. 퍼블릭 클라우드(AWS 서울) 환산 약 $242/월.

## 주요 수치
| 항목 | 결과 |
|---|---|
| 부하 (k6) | 50·100 RPS 서버 p95 38~44ms, 500 RPS(수요 10배)까지 에러 0% |
| 노드·파드 장애 | worker 1대 정지·drain·파드 삭제 모두 요청 실패 0건 |
| 무중단 배포 | 롤링 재배포·롤백 실패 0건 (VM 단계는 재배포 중 약 8초 중단) |
| DB 장애 | 승격 RTO 약 2.8초(즉시) · 59초(알림 → 사람 대응 포함), 복제 지연 0 bytes |
| 백업·복구 | 복구 4.09초, 테이블 행 수 일치, RPO 15분(백업)·복제 기준 0 bytes |
| 캐시 | 정적 파일 요청의 K8s 도달 1,200 → 0건 |
| 정적 분석 | CloudStack용 사용자 정의 정책 5개(자체 시험 5/5), 조치 후 고위험 0(미조치는 사유 기록) |
| 시나리오 | S1 장애: DB RTO 91 → 59초, 노드 장애 중 실패 13 → 0건 / S4 보안 사고: 시크릿 커밋 차단, DB 외부 통신 차단·알림 |
| SLO | 99.9% 목표 → 합성 요청 가용성 99.979% 달성(11/29~12/6, 6.6일 · 실패 20회 중 17회는 S1 장애 드릴) |

## 디렉터리
```
infra/
├─ terraform/   모듈 network·edge·vm·k8s-cluster, terraform.tfvars.example (실제 값은 커밋 금지)
├─ ansible/     site.yml(lb·DB 구성), templates·files(nginx·Prometheus·알림 룰·Alertmanager), secrets.yml.example
├─ k8s/         bootstrap.sh(클러스터 기본 구성), create-secret.sh, deploy-app.sh, values·netpol
├─ helm/zippay/ 앱 차트(Deployment·Service·Ingress·HPA·PDB·NetworkPolicy)
├─ policy/      Checkov 사용자 정의 정책(CloudStack) + 위반 예제(자체 시험)
├─ scripts/     측정·대응 도구(페일오버, 백업·복구, 장애 기록기, DB 승격 절차, 키 교체, 스캔)
├─ tests/       k6 부하 테스트, 캐시 측정
├─ githooks/    pre-commit(gitleaks)
├─ scenarios/   S1 장애 · S4 보안 사고 기록(포스트모템)
├─ docs/        REPORT.md, 도식 이미지
└─ evidence/    측정 결과·캡처 (저장소 제외, 마스킹본은 제출 파일에)
```
인프라 관련 파일 중 `infra/` 밖에 있는 것(옮길 수 없는 이유):
- `.github/workflows/` — `infra-ci`·`secret-scan`·`images`. GitHub은 저장소 루트의 이 경로만 워크플로로 읽는다.
- `backend/Dockerfile`, `frontend/Dockerfile`, `frontend/nginx.conf` — 이미지 빌드의 재료(빌드 컨텍스트)가 각 앱 폴더다.

## 실행
준비: VPN 연결, `infra/terraform/terraform.tfvars`·`infra/ansible/secrets.yml`(각 `.example` 참고, 저장소 제외), kubeconfig(저장소 밖).
```bash
git config core.hooksPath infra/githooks                               # 시크릿 검사 훅
terraform -chdir=infra/terraform apply
terraform -chdir=infra/terraform output -raw ansible_inventory > infra/ansible/inventory.ini
(cd infra/ansible && ansible-playbook site.yml)                        # lb·DB 구성
./infra/k8s/bootstrap.sh && ./infra/k8s/create-secret.sh
IMAGE_REPO=<Docker Hub 계정> IMAGE_TAG=<커밋 SHA> ./infra/k8s/deploy-app.sh
```
측정·대응:
```bash
RATE=50 STAGE=k8s ./infra/tests/k6/run.sh             # 부하 (SCENARIO=stress: 계단식)
MODE=drain python3 infra/scripts/failover_test.py      # 페일오버 (MODE=pod|drain|db|watch)
./infra/scripts/backup_restore_test.sh                 # 백업·복구
NAME=s1 python3 infra/scripts/incident_recorder.py     # 장애 대응 타임라인 기록
./infra/scripts/db_failover.sh                         # DB 승격 절차
./infra/scripts/scan.sh                                # 정적 분석·이미지 스캔
```
