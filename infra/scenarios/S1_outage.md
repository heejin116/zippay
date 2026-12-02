# S1 장애 — 새벽에 worker 노드와 DB primary가 연달아 멈춘다

> 카드 S1 "새벽에 서버 일부가 멈춰 서비스가 흔들린다". 같은 장애를 개선 전(1차)·개선 후(2차) 두 번 재현해 비교했다.
> 기록 도구: `infra/scripts/incident_recorder.py` — 사용자 요청(POST 로그인, 0.5초 간격, lb → K8s → backend → DB), 알림 상태, 노드·파드 변화, 사람의 행동(메모)을 한 타임라인에 시각과 함께 남긴다.
> 증빙: `infra/evidence/20261201_162003_incident_s1_before/`, `infra/evidence/20261201_172143_incident_s1_after/` (timeline.csv, probes.csv, summary.txt, 캡처)

## 1. 상황과 대응 목표
- **상황**: 새벽, 당직자는 화면을 보고 있지 않다. ① backend 파드가 떠 있는 worker 노드 VM 1대가 멈추고, ② 이어서 DB primary가 크래시한다.
- **재현**: ① Solid Cloud 콘솔에서 worker VM Stop ② `pg_ctlcluster 16 main stop -m immediate`(크래시와 같은 종료, 자동 시작 끔). 대응 규칙: 1차는 알림이 FIRING된 뒤에만, 2차는 Slack 알림이 도착한 뒤에만 대응을 시작한다.
- **목표**: 10분 안에 서비스 복구, 사람보다 알림이 먼저 안다(SLO 가용성 99.9% — 30일 약 43분 허용).

## 2. 타임라인

### 1차 — 개선 전 (2026-12-01 16:20~16:32)
| 시각 | 경과 | 본 것 / 한 것 |
|---|---|---|
| 16:21:24 | 0s | 콘솔에서 worker eb321 Stop |
| 16:21:25 | +1s | 요청 실패 시작 — 이후 48초간 끊겼다 이어졌다 반복(13건, 전부 3초 무응답) |
| 16:21:33 | +9s | InstanceDown·ZippayApiDown PENDING |
| 16:21:48 | +24s | ZippayApiDown **해제** — 실패가 띄엄띄엄이라 "30초 연속 실패" 조건이 중간 성공에 초기화됨 |
| 16:22:12 | +48s | K8s가 노드 NotReady 판정 → 죽은 파드가 대상에서 빠지며 실패 멈춤 |
| 16:22:33 | +69s | InstanceDown FIRING (첫 알림, 사람에게 전달 수단 없음) |
| 16:27:18 | +5m54s | 대체 파드 생성 시작 (NotReady 후 300초 = 기본 toleration) |
| 16:27:38 | +6m14s | backend 2개 복구 — **백엔드 1개로 5분 26초를 버팀** |
| 16:28:15 | 0s | DB primary(db01) 크래시 → 요청 실패 시작 |
| 16:28:47 | +32s | PostgresDown FIRING |
| 16:29:03 | +48s | ZippayApiDown FIRING |
| 16:29:20 | +65s | 사람: 알림 확인, 대응 시작 (FIRING 후 33초) |
| 16:29:39 | +84s | 사람: 상태 확인 후 standby(db02) 승격 명령 (손 명령) |
| 16:29:46 | +91s | **요청 다시 성공 — DB RTO 91초** (연속 실패 88.5초·30건) |
| 16:32:04 | | worker 재시작 → 16:32:36 Ready |

### 2차 — 개선 후 (2026-12-01 17:21~17:27, 역할이 바뀌어 db02가 primary)
| 시각 | 경과 | 본 것 / 한 것 |
|---|---|---|
| 17:23:08 | 0s | 콘솔에서 worker 89c88 Stop |
| 17:23:48 | +40s | NotReady — **이 구간 요청 실패 0건** |
| 17:24:17 | +69s | InstanceDown FIRING |
| 17:24:23 | +75s | 대체 파드 생성 (NotReady 후 약 30초) |
| 17:24:45 | +1m37s | backend 2개 복구 |
| 17:24:46 | | 사람: Slack 알림 도착 확인 |
| 17:25:23 | 0s | DB primary(db02) 크래시 → 요청 실패 시작 |
| 17:26:02 | +39s | PostgresDown·ZippayApiDown·ZippayApiDegraded FIRING → Slack |
| 17:26:10 | +47s | 사람: Slack 보고 대응 시작 (FIRING 후 8초) |
| 17:26:15~23 | | 절차서 `db_failover.sh`: 옛 primary 응답 없음 확인·자동 시작 끔(격리) → standby 상태·WAL 위치 확인 → 승격 → 앱 경로 401 확인 (7초) |
| 17:26:22 | +59s | **요청 다시 성공 — DB RTO 59초** (실패 20건) |
| 17:26:51 | | worker 재시작 → 17:27:23 Ready |

## 3. 증거
- 타임라인·요청 기록: 위 두 폴더의 `timeline.csv`·`probes.csv`·`summary.txt`, 터미널 요약 캡처(`summary_terminal.png`)
- Slack 알림 화면: `20261201_172143_incident_s1_after/slack_alerts_1724.png`, `slack_alerts_1728.png`
- 절차서 실행 출력: `20261201_172143_incident_s1_after/db_failover_runbook.png`

## 4. 조치와 설계 변경
| 1차에서 드러난 약점 | 조치 | 변경 파일 |
|---|---|---|
| 노드 정지 후 NotReady 판정까지 48초 동안 POST 실패 — 살아 있는 노드의 Ingress가 죽은 파드로 연결을 시도하고, 연결 대기(기본 5초)가 클라이언트 제한(3초)보다 길었다 | ingress-nginx `proxy-connect-timeout` 5 → 1초, lb nginx `proxy_connect_timeout` 2 → 1초. 연결 단계 실패는 요청이 아직 전달되지 않은 상태라 POST(결제)를 다른 파드로 넘겨도 중복 처리가 없다 | `infra/k8s/values/ingress-nginx.yaml`, `infra/ansible/templates/lb.conf.j2` |
| 사용자 경로 알림이 간헐 실패를 놓침 | `ZippayApiDegraded`(1분 성공률 < 90%) 추가, 합성 요청 15 → 5초 | `infra/ansible/files/zippay-alerts.yml`, `templates/prometheus.yml.j2` |
| 대체 파드가 NotReady 후 300초 뒤에야 생성 | backend·frontend `tolerationSeconds` 300 → 30초 (not-ready·unreachable) | `infra/helm/zippay/values.yaml`, `templates/_helpers.tpl` |
| 알림이 Prometheus 화면에만 있어 사람에게 전달 안 됨 | Alertmanager → Slack Incoming Webhook(앱 권한 incoming-webhook 1개). 웹훅 주소는 secrets.yml → 서버 별도 파일(0640) | `infra/ansible/site.yml`, `files/alertmanager.yml` |
| DB 승격이 기억에 의존하는 손 명령 | 절차서 스크립트: 옛 primary가 primary로 응답하면 중단(split-brain 방지), 격리 → 확인 → 승격 → 앱 확인, 단계 시각 자동 기록 | `infra/scripts/db_failover.sh` |
- **Terraform 변경**: 이 시나리오의 개선은 앱 계층·관측 설정이라 Terraform 변경이 없다. 다만 시나리오 전 설계 변경으로 worker를 2 → 3대(N+1)로 늘린 것(`k8s_worker_count = 3`, 11/29)이 1차에서도 노드 1대 장애를 견딘 바탕이다 — 2대 구성에서는 남은 노드에 파드가 다 들어가지 않았다.

## 5. 전후 수치
| 지표 | 1차 | 2차 |
|---|---|---|
| 노드 장애 중 실패 요청 | 13건 (48초간 간헐) | **0건** |
| 노드 정지 → backend 2개 복구 | 6분 14초 | **1분 37초** |
| backend 1개로 버틴 시간 | 5분 26초 | **57초** |
| 알림 → 사람 | 전달 수단 없음 | **Slack** (노드 약 29초, DB 8초 안에 인지) |
| DB 크래시 → 알림 FIRING | 32초 | 39초 (변화 없음 — PG 포트 확인 15초 간격, 남은 약점) |
| 알림 → 대응 시작 | 33초 | **8초** |
| 대응 시작 → 서비스 복구 | 26초 | **12초** (절차서 7초) |
| **DB RTO** (첫 실패 → 다시 성공) | **91초** | **59초** |
| DB 구간 실패 요청 | 30건 | 20건 |
- 목표 판정: "10분 안에 복구"는 1·2차 모두 충족. "사람보다 알림이 먼저 안다"는 1차 미충족(전달 수단 없음, 노드 장애 때 사용자 경로 알림 누락) → 2차 충족.
- 한계: Slack 화면은 분 단위만 보여 줘 전달 지연을 초 단위로 재지 못했다(메모 시각 = 전달 + 사람이 알아챈 시간).

## 6. 근본 원인
| 분류 | 내용 |
|---|---|
| 트리거 | worker VM 정지, DB primary 크래시 (재현 주입) |
| 잠재 요인 | 노드 장애를 K8s가 판정하기 전(약 40~50초) 죽은 파드가 여전히 요청 대상에 남고, 연결 대기 시간이 사용자 제한보다 길었다 · 대체 파드 생성 대기가 기본값 300초 · DB 자동 승격 없음(설계상 수동) |
| 증폭 요인 | 알림이 사람에게 전달되지 않았다 · "30초 연속" 알림 조건이 간헐 실패를 놓쳤다 · 승격 절차가 문서·스크립트 없이 기억에 의존 |
- 원인을 "VM을 멈춘 것"에서 끝내지 않고, 탐지·전달·복구 절차의 약점까지 적었다.

## 7. 재발 방지와 남은 약점
| 남은 약점 | 대응 방향 | 기한 |
|---|---|---|
| PG 포트 확인 15초 간격 → DB 탐지 30~45초 | blackbox_pg 간격 5초로 단축 | 상용화 전 |
| DB 자동 승격 없음 — 사람 1명이 깨어 있어야 함 | Patroni 등 자동 승격 + 펜싱. 결제 서비스라 split-brain 위험 때문에 이번엔 수동 + 절차서를 택함(트레이드오프) | 상용화 시 |
| lb VM 1대에 입구·Prometheus·Alertmanager가 함께 있음 — lb가 죽으면 서비스와 관측·알림을 함께 잃음 | LB 이중화, 관측 서버 분리 | 상용화 시 |
| K8s control 노드 1대 | control 3대(HA) | 상용화 시 |
| 노드 대기 시간 30초 — 짧은 네트워크 끊김에도 파드를 옮겨 불필요한 재시작 가능 | 운영 데이터로 값 조정 | 운영 중 |
