# ZipPay

지갑·충전·P2P 송금을 처리하는 **거래원장 기반 결제 서비스**. 동시 요청과 재시도에도 잔액이 틀리지 않는 결제 코어를 만들고, 그 서비스를 이중화·모니터링·장애 대응까지 갖춘 인프라에 직접 올려 검증했다.

다음 단계: 메트릭·로그를 근거로 장애 원인과 조치안을 제시하는 AIOps 에이전트. **제안은 에이전트, 실행은 사람의 승인 후**.

## 핵심 설계
| 목표 | 방법 |
|---|---|
| 잔액의 근거 보존 | 수정·삭제가 불가능한 거래원장, 거래마다 분개 합 = 0 |
| 동시 요청에도 정확한 잔액 | 지갑 비관적 락, 항상 작은 id부터 잠가 데드락 방지 |
| 재시도에도 한 번만 실행 | 멱등성 키 + DB UNIQUE 제약 |
| 이벤트 유실 방지 | 송금과 이벤트를 한 트랜잭션에 저장 (Transactional Outbox) |
| 락 장애의 전파 차단 | 락 대기 1초 제한, 초과 시 503 응답 |

설계 근거: [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md)

## 스택
| 구분 | 기술 |
|---|---|
| Backend | Java 21, Spring Boot 4.1, Spring Data JPA, Spring Security(JWT) |
| DB | PostgreSQL 16, Flyway |
| Frontend | React, TypeScript, Vite |
| Test·CI | JUnit, Testcontainers, k6, GitHub Actions |
| 인프라 | Terraform, Ansible, Kubernetes(Helm), nginx, Prometheus·Alertmanager·Grafana |

## 인프라
![전체 구성도](infra/docs/images/architecture.png)

| 계층 | 구성 |
|---|---|
| 환경 | Solid Cloud (Apache CloudStack 기반 프라이빗 클라우드) |
| 입구 | nginx LB, TLS, 정적 파일 캐시 |
| 앱 | Kubernetes worker 3대, HPA |
| 데이터 | PostgreSQL primary + standby, 15분 간격 백업 |
| 관측 | Prometheus, Grafana, Alertmanager → Slack |

- [구성·실행 방법](infra/README.md)
- [장애·보안 사고 대응 기록](infra/scenarios/)
- [AI 활용 기록](infra/ai-log.md)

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
> 최초 `./gradlew` 실행 시 Gradle 배포판을 자동 다운로드(인터넷 필요)

## 진행 단계
**1단계: 결제 코어**
- [x] STEP 0~2 프로젝트 골격, 사용자, 인증
- [x] STEP 3 지갑
- [x] STEP 4 거래원장
- [x] STEP 5 충전
- [x] STEP 6 P2P 송금
- [x] STEP 7 Transactional Outbox
- [x] STEP 8 동시 송금 검증, 락 장애 재현·개선

**2단계: AIOps 에이전트**
- [ ] STEP 10 앱 메트릭·로그 수집
- [ ] STEP 11 장애 재현 (DB 커넥션 풀 고갈)
- [ ] STEP 12 원인·조치안 제시, 사람 승인 후 실행
- [ ] STEP 13 장애 시나리오 확장

**이후**: refresh 토큰, Kafka 연결, 이상거래탐지(FDS), 다통화 환전

## 검증 결과
### 결제 코어
실제 PostgreSQL을 띄운 자동 테스트, CI에서 매번 실행

| 상황 | 결과 | 대조 실험 |
|---|---|---|
| 동시 송금 500건 | 지갑 10개 잔액 모두 일치 | 락 제거 시 5,611원 오차 |
| 반대 방향 동시 송금 160건 | 데드락 0건 | 락 순서 제거 시 데드락 발생 |
| 같은 요청 8건 동시 재시도 | 송금 1회만 실행 | |
| 차감 후 입금 실패 | 차감까지 롤백 | |

### 락 장애 재현
한 지갑의 락을 60초간 점유한 상태에서 무관한 지갑 조회 450건 측정 (로컬, 전후 비교용)

| 항목 | 개선 전 | 개선 후 (락 대기 1초 제한) |
|---|---|---|
| 조회 실패 | 151건 (34%) | 0건 |
| 조회 p95 | 30.0초 | 2.8초 |

원인: 락을 기다리는 송금이 DB 커넥션 10개를 모두 점유

### 인프라
송금 기능 추가 전 버전으로 측정, 방법과 한계는 [리포트](infra/docs/REPORT.md) 참고

| 항목 | 결과 |
|---|---|
| 부하 (조회·충전) | 500 RPS까지 에러 0%, 100 RPS에서 서버 p95 44ms 이하 |
| 가용성 | 합성 요청 기준 99.979% (6.6일, 목표 99.9%) |
| 노드 장애 | 요청 실패 0건 |
| DB 장애 | 복구 시간 91초 → 59초 |
| 전체 재구축 | 명령 실행 15분 53초 |

---
개인 프로젝트, 실제 Zip Pay(Zip Co)와 무관
