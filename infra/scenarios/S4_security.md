# S4 보안 사고 — 결제 대행사 키가 커밋되고, DB 서버의 외부 통신이 의심된다

> 카드 S4 "비정상 외부 통신과 시크릿 유출이 의심된다". 과제 안전 규칙에 따라 **더미 키와 모의 통신만** 사용했다(실제 키·공격 도구·개인정보 없음).
> 같은 사고를 개선 전(1차)·개선 후(2차) 두 번 재현해 비교했다. 기록 도구는 S1과 같은 `incident_recorder.py`(사람 메모 + 스크립트 단계 자동 기록).
> 증빙: `infra/evidence/20261201_174629_incident_s4_before/`, `infra/evidence/20261201_182045_incident_s4_after/`

## 1. 상황과 대응 목표
- **상황**: 개발자가 결제 대행사 연동 키(`PG_API_KEY=zp_live_…`, 더미)를 담은 파일을 커밋해 공개 저장소에 push했다. 같은 시기 결제 데이터가 있는 DB 서버에서 외부로 나가는 통신이 의심된다.
- **재현**: ① 훈련용 브랜치에 더미 키 파일(`infra/k8s/payment-gateway.env`)을 커밋·push ② `infra/scripts/s4_egress_check.sh` — lb·db01·db02·zippay 네임스페이스 임시 파드에서 `example.com`(IANA 예약 도메인)으로 더미 문자열을 HTTPS POST. 연결되면 "열림"(유출 경로 존재), 시간 초과면 "막힘". 훈련 브랜치는 끝난 뒤 삭제(main 기록에 남기지 않음).
- **목표**: 유출을 커밋 직후(가능하면 커밋 전)에 탐지 → 키 교체 → 결제 데이터 서버의 외부 통신 차단, 시도하면 사람이 안다.

## 2. 타임라인

### 1차 — 개선 전 (2026-12-01 17:46~17:56)
| 시각 | 본 것 / 한 것 |
|---|---|
| 17:46:53 | 훈련 브랜치 `s4/leak-drill`에 더미 키 push (커밋 8f04b0f) |
| 17:47:44 | GitHub Actions에 아무 실패 없음 — 시크릿 스캔이 없고, 브랜치 push는 infra-ci 대상도 아님 → **자동 탐지 수단 없음** |
| 17:48:19 | 사람이 gitleaks를 떠올려 수동 스캔 → generic-api-key 2건 |
| 17:48:53 | 파일 삭제 커밋 후 재스캔 → **여전히 2건** (삭제해도 이전 커밋에 키가 남음) |
| 17:56:01 | 외부 통신 점검: **lb·db01·db02 모두 열림**(HTTP 405 = 연결·전송됨, 약 0.2초), zippay 파드는 막힘(NetworkPolicy) |

### 2차 — 개선 후 (2026-12-01 18:20~18:26)
| 시각 | 경과 | 본 것 / 한 것 |
|---|---|---|
| 18:21:57 | 0s | 같은 더미 키 커밋 시도 → **pre-commit 훅이 차단** (gitleaks 2건, 값은 REDACTED로 표시) |
| 18:22:14 | +17s | 경고를 무시하고 `--no-verify`로 커밋·push (`s4/leak-drill-2`, 커밋 0e902c9) |
| 18:22 | | CI `secret-scan` 실패 (기록 전체 55커밋 검사, 7초, 값 가림) → Slack `[보안] 시크릿 유출 의심`(브랜치·커밋·실행 링크) |
| 18:22:29 | +32s | 사람: Slack 확인, 대응 시작 — **push 후 15초** |
| 18:22:33 | | `rotate_jwt.sh` 시작: 시험 계정으로 옛 키 토큰 확보 |
| 18:22:34~35 | | 새 키 생성·secrets.yml 갱신(값 출력 안 함) → K8s Secret 갱신 |
| 18:23:12 | +39s(교체 시작부터) | backend 롤링 재시작 완료, **옛 토큰 401**(무효화 확인). 새 로그인 확인은 401 — 옛 키를 가진 옛 파드가 아직 종료 중이라 로그인·조회가 서로 다른 키의 파드로 갔다(기록기에 같은 시각 `e4270:Terminating`) |
| 18:23~25 | | 수동 확인: 새 계정 가입 201 · 로그인 204 · 내 정보 **200** → 교체 완료 |
| 18:25:25 | | 외부 통신 재점검: **db01·db02 막힘**(5초 시간 초과), zippay 파드 막힘, lb 열림(의도 — 아래 4절) |
| 18:25:42 | | `DbEgressBlocked` db01 FIRING (시도 끝나고 10초) → Slack, 18:25:58 db02 |
| 18:25:58 | | 사람: Slack 확인 |
- 기록 동안 사용자 요청 641건 중 실패 0건 — 키 교체(롤링 재시작) 중에도 무중단.

## 3. 증거
- 1차: `gitleaks_1_after_push.png`, `gitleaks_2_after_file_delete.png`, `egress_check_before.png`, `*_s4_egress_before.log`, `summary_terminal.png`
- 2차: `precommit_hook_blocked.png`, `ci_secret_scan_failed.png`, `ci_secret_scan_log_redacted.png`, `slack_leak_and_egress_alerts.png`, `rotate_jwt_first_run.png`, `rotation_manual_verify_200.png`, `egress_check_after.png`, `*_s4_egress_after.log`

## 4. 조치와 설계 변경
| 1차에서 드러난 약점 | 조치 | 변경 파일 |
|---|---|---|
| 시크릿을 커밋·push해도 탐지 없음 | ① pre-commit 훅(gitleaks): 커밋 단계에서 차단 ② CI `secret-scan`: 모든 브랜치 push·PR, 기록 전체 검사, 실패 시 Slack. gitleaks는 액션 대신 고정 버전 바이너리 + sha256 확인 | `infra/githooks/pre-commit`, `.github/workflows/secret-scan.yml`, `infra/scripts/install-gitleaks.sh` |
| 유출된 키 대응 절차 없음, 파일 삭제로는 기록에 남음 | 키 교체 절차 스크립트: 옛 토큰 확보 → 새 키 → Secret → 롤링 재시작 → 옛 토큰 거부·새 로그인 성공 확인. (더미 결제 키는 교체할 실체가 없어, 실제로 쓰는 JWT 서명 키로 절차를 실측) | `infra/scripts/rotate_jwt.sh` |
| **DB가 인터넷으로 HTTPS 전송 가능** — VR Egress가 apt를 위해 격리망 전체에 80·443을 허용 | ① **Terraform**: Egress 80·443·앱·모니터링 포트의 출발지를 격리망 전체 → lb /32로 (DNS 53만 격리망 전체 유지) ② lb에 패키지 프록시(apt-cacher-ng), DB의 apt는 이 프록시로만 ③ DB ufw 나가는 연결 기본 거부 + 허용 목록(lb:3142, 상대 DB 5432, DNS, NTP, 가상 라우터 메타데이터) ④ 외부 80·443 차단 횟수를 지표로 → `DbEgressBlocked` 알림 → Slack | `infra/terraform/main.tf`, `modules/edge/main.tf`·`variables.tf`, `infra/ansible/site.yml`, `files/zippay-egress-metric.sh`, `files/zippay-alerts.yml` |

**Terraform 변경 내역** (`modules/edge/main.tf`, Egress 규칙)
```hcl
# 전: 80·443·앱·모니터링 포트를 격리망 전체(network_cidr)에서 허용 — DB도 인터넷으로 나갈 수 있었다
rule { cidr_list = [var.network_cidr]  protocol = "tcp"  ports = concat(["53","80","443"], var.app_ports, var.monitoring_ports) }
# 후: DNS만 격리망 전체, 나머지는 lb만
rule { cidr_list = [var.network_cidr]        protocol = "tcp"  ports = ["53"] }
rule { cidr_list = var.egress_source_cidrs   protocol = "tcp"  ports = concat(["80","443"], var.app_ports, var.monitoring_ports) }
# main.tf: egress_source_cidrs = ["${module.lb.ips[0]}/32"]
```
- lb가 계속 외부로 나갈 수 있는 이유: 패키지 프록시, Slack 알림, 앱 계층(K8s 노드)으로 가는 유일한 출구라서. 외부로 나가는 서버를 lb 1대로 좁히고 나머지는 막는 구조.

### 후속: 차단 알림 오탐과 정리 (12/1 18:56 ~ 12/2 01:28)
- 차단 후 `DbEgressBlocked`가 1~2시간마다 울리고 3분 뒤 해제(7회). ufw 기록(8시간): db01 → `146.75.50.49:443` 70건 등. 펌웨어 갱신 타이머(`fwupd-refresh`)의 마지막 실행 시각이 알림 시각과 일치 → 침해가 아니라 **apt 프록시를 따르지 않고 직접 나가는 OS 기본 프로그램**.
- 조치: DB에서 `fwupd-refresh`·`motd-news`·`update-notifier-download` 타이머 끄기(가상 머신 DB에 불필요). 알림 조건은 그대로(느슨하게 하면 진짜 침해도 놓침). 적용(01:27) 후 약 22시간 알림 0건.
- 교훈: 차단 규칙을 넣으면 정상 소음이 먼저 드러난다. 소음을 방치하면 사람이 알림을 무시하게 된다(알림 피로).

## 5. 전후 수치
| 지표 | 1차 | 2차 |
|---|---|---|
| 시크릿 커밋 | 그대로 커밋됨 | **커밋 단계에서 차단** |
| 훅을 우회한 push 탐지 | 자동 탐지 없음(사람이 떠올려야 수동 스캔) | CI 실패 + Slack, **push 후 15초에 사람 인지** |
| 유출 대응 | 파일 삭제(기록에 남음) | **키 교체 39초**, 무중단, 옛 토큰 401 확인 |
| DB → 외부 HTTPS | **열림** (0.2초 만에 전송) | **막힘** (VR + ufw 두 겹) |
| DB 외부 통신 시도 탐지 | 없음 | Slack 알림, 시도 후 약 10~15초 |
| 앱 파드 → 외부 | 막힘 | 막힘 (원래 NetworkPolicy default-deny) |

## 6. 근본 원인
| 분류 | 내용 |
|---|---|
| 트리거 | 개발자가 키가 든 파일을 커밋·push / 침해된 프로세스가 외부로 데이터를 보내려 함(모의) |
| 잠재 요인 | 커밋·push 단계에 시크릿 검사가 없었다 · VR Egress를 apt 편의를 위해 격리망 전체에 열어, 결제 데이터 서버도 인터넷에 직접 닿았다 · 호스트 방화벽이 들어오는 연결만 막았다 |
| 증폭 요인 | 외부 통신을 기록·알리는 수단이 없어 시도 자체를 알 수 없었다 · 유출 시 "지우면 된다"는 오해(기록에 남음) · 키 교체 절차가 없었다 |

## 7. 재발 방지와 남은 약점
| 남은 약점 | 대응 방향 | 기한 |
|---|---|---|
| DNS(53)는 격리망 전체 허용 — DNS로 데이터를 빼내는 경로 | 내부 DNS 리졸버 + 질의 기록, 외부 DNS 차단 | 상용화 시 |
| K8s 노드는 Shared Network라 VR Egress 밖 — 파드는 NetworkPolicy로 막히지만 노드 자체는 열림 | 노드 egress 제어(별도 격리망·클라우드 방화벽) | 상용화 시 |
| 키 교체 중 옛·새 키 파드가 섞이는 수 초 동안 일부 요청이 401 | 서명 키 두 개를 함께 검증하는 키 교체(현재 키 + 이전 키 유예) | 상용화 시 |
| 실제 결제 대행사 키라면 대행사 쪽 폐기·재발급이 필요(스크립트 범위 밖) | 대행사별 키 교체 절차를 런북으로 | 상용화 시 |
| 훅은 개발자가 켜야 동작(`git config core.hooksPath infra/githooks`) | CI가 두 번째 방어선, 팀이면 브랜치 보호로 secret-scan 필수 검사 | 운영 중 |
