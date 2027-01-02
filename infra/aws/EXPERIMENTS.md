# AWS 실험 기록

## 1. RDS Multi-AZ 생성과 강제 장애 전환 (2027-01-02)

**목적**: 무료 플랜 계정에서 Multi-AZ 생성과 장애 전환이 가능한지 확인

**환경**: 시드니(ap-southeast-2), PostgreSQL 16, db.t4g.micro, gp3 20GB, 앱 연결과 데이터 없음

### 결과
| 항목 | 결과 |
|---|---|
| Multi-AZ 생성 | 성공, 유료 전환 불필요 |
| Multi-AZ 전환 작업 | 6분 54초 |
| 첫 백업 | 2분 33초 |
| 강제 장애 전환 | **49초** (RDS 이벤트 기준) |
| 주 DB 위치 | 2b → 2a |
| 대기 DB 위치 | 2a → 2b |

### RDS 이벤트 (한국 시간)
| 시각 | 이벤트 |
|---|---|
| 18:16:28 | DB instance created |
| 18:16:36 | Applying modification to convert to a Multi-AZ DB Instance |
| 18:23:29 | Finished applying modification to convert to a Multi-AZ DB Instance |
| 18:24:40 | Backing up DB instance |
| 18:27:13 | Finished DB Instance backup |
| 18:35:21 | Multi-AZ instance failover started |
| 18:35:38 | DB instance restarted |
| 18:36:10 | Multi-AZ instance failover completed |

### 한계
- 49초는 RDS가 기록한 전환 시간, 앱이 실제로 끊긴 시간은 측정하지 않음
- 직접 요청한 전환이라 실제 장애의 감지 시간은 포함되지 않음
- 1회 측정

### 다음
송금 요청을 보내는 중에 전환해 실패 건수, 끊긴 시간, 원장·잔액 일치 여부 측정
