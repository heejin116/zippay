# ZipPay

지갑·충전·P2P 송금을 처리하는 **거래원장 기반 결제 서비스**. 동시 요청과 재시도에도 잔액이 틀리지 않는 결제 코어를 만들고, 그 서비스를 이중화·모니터링·장애 대응까지 갖춘 인프라에 직접 올려 검증했다.

다음 단계는 메트릭·로그를 근거로 장애 원인과 조치안을 제시하는 AIOps 에이전트다. 에이전트는 **제안만 하고, 실행은 사람이 승인한 뒤에만** 한다.

## 핵심 설계
- **원장이 진실의 원천**: 거래 헤더 + 분개(append-only), 거래당 분개 합 = 0, `wallets.balance`는 같은 트랜잭션에서 갱신하는 캐시
- **동시성**: 지갑 비관적 락(지갑 id 오름차순으로 데드락 방지), 락부터 원장 기록까지 한 트랜잭션
- **멱등성**: UNIQUE(user_id, idempotency_key) + 정규화한 요청의 SHA-256으로 재요청·재사용 판별
- 설계 근거와 처리 순서는 **[docs/ARCHITECTURE.md](docs/ARCHITECTURE.md)**

## 스택
- **Backend**: Java 21, Spring Boot 4.1, Spring Data JPA, Spring Security(JWT)
- **DB**: PostgreSQL 16, Flyway
- **Frontend**: React, TypeScript, Vite
- **Test·CI**: JUnit, Testcontainers, k6, GitHub Actions
- **인프라**: Terraform, Ansible, Kubernetes(Helm), nginx, Prometheus·Alertmanager·Grafana

## 인프라
![전체 구성도](infra/docs/images/architecture.png)

Solid Cloud(Apache CloudStack 기반 프라이빗 클라우드)에 Terraform으로 자원을 만들고 Ansible·Helm으로 구성했다 — 격리 네트워크(lb·DB) + Kubernetes 앱 계층(worker 3대, HPA), nginx LB(TLS·정적 캐시), DB primary+standby(스트리밍 복제·백업), Prometheus·Alertmanager(Slack) 관측, 장애·보안 사고 시나리오 대응.

- 구성·실행 방법: [infra/README.md](infra/README.md) · 장애·보안 사고 기록: [infra/scenarios/](infra/scenarios/) · AI 활용 기록: [infra/ai-log.md](infra/ai-log.md)

## 로컬 실행
```bash
docker compose up -d
cd backend
cp .env.example .env
set -a; source .env; set +a
./gradlew bootRun
# 새 터미널, 저장소 루트에서
cd frontend && npm install && npm run dev
```
> 최초 `./gradlew` 실행 시 Gradle 배포판을 자동 내려받습니다(인터넷 필요).

## 진행 단계
**1단계 — 결제 코어**
- [x] STEP 0 부트스트랩 (저장소·백엔드·프론트 골격, CI)
- [x] STEP 1 DB/User
- [x] STEP 2 인증 (JWT, HttpOnly 쿠키)
- [x] STEP 3 지갑 (사용자·통화당 1개, 잔액 음수 금지)
- [x] STEP 4 원장 (거래 헤더 + 분개, append-only)
- [x] STEP 5 충전 (멱등성 키)
- [x] STEP 6 P2P 송금 (같은 통화 지갑끼리, 지갑 id 오름차순 락, 멱등성 키)
- [ ] STEP 7 Transactional Outbox (테이블·기록까지)
- [ ] STEP 8 동시성 테스트 (수백 건 동시 송금 → 총 잔액 정합성, 결과 수치 기록)
- [ ] STEP 9 refresh 토큰 회전 (해시 저장, 재사용 감지)

**2단계 — 관측성 + AIOps 에이전트 MVP**
- [ ] STEP 10 Actuator/Micrometer + Prometheus·Grafana·Loki (Docker Compose)
- [ ] STEP 11 장애 시나리오 재현 (DB 커넥션 풀 고갈) + 알림 룰
- [ ] STEP 12 에이전트: 알림 → 메트릭·로그 조회 → 원인 후보·조치안 제시 → 사람 승인 후 실행
- [ ] STEP 13 시나리오 2~3개로 확장, 아키텍처 다이어그램 (배포는 [infra/README.md](infra/README.md) 참고)

**이후 확장**
- Outbox → Kafka 연결
- FDS: 룰 기반 → ML. 동기(결제 경로 내 빠른 룰) vs 비동기(사후 분석) 트레이드오프 설계
- 다통화 환전·외화송금 (KRW·USD·JPY)

## 검증 결과
**결제 코어** — 실제 PostgreSQL을 띄운 자동 테스트로 CI에서 매번 확인한다.

| 확인한 것 | 결과 |
|---|---|
| 동시 송금 500건 (재시도 100·잔액 부족 20 포함) | 지갑 10개의 잔액이 계산값과 모두 일치. 락을 뺀 대조 실험에서는 한 지갑에서 5,611원 오차 |
| 서로 반대 방향의 동시 송금 160건 | 데드락 0건. 락 순서를 뺀 대조 실험에서는 데드락 발생 |
| 같은 요청 8건 동시 재시도 | 돈은 한 번만 이동하고 모두 같은 결과를 응답 |
| 입금 실패 시 | 먼저 차감한 금액까지 롤백, 원장 기록 0건 |

**인프라** — 송금 기능을 추가하기 전 버전(조회·충전)으로 측정했다. 측정 방법과 한계는 [리포트](infra/docs/REPORT.md)에 있다.

| 항목 | 결과 |
|---|---|
| 부하 (조회·충전) | 50·100 RPS 서버 p95 38~44ms, 500 RPS(수요 10배)까지 에러 0% |
| 가용성 | SLO 99.9% 목표 → 합성 요청 가용성 99.979% (6.6일, 실패 20회 중 17회는 장애 드릴) |
| 장애 대응 | 노드 장애 중 실패 0건, DB 복구 시간(RTO) 91 → 59초 |
| 재현성 | 전체 삭제 후 재구축, 명령 실행 15분 53초 |

---
개인 프로젝트이며 실제 Zip Pay(Zip Co)와는 무관하다.
