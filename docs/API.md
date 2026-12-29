# ZipPay API

구현된 API와 규칙. 개요는 [README](../README.md), 설계 배경은 [ARCHITECTURE.md](ARCHITECTURE.md).

## 엔드포인트 (구현된 것)
| 메서드 | 경로 | 설명 |
|---|---|---|
| POST | `/api/auth/signup` · `/api/auth/login` · `/api/auth/logout` | 회원가입 · 로그인(HttpOnly 쿠키 JWT) · 로그아웃 |
| GET | `/api/users/me` | 내 정보 |
| POST / GET | `/api/wallets` | 지갑 개설(통화당 1개) / 내 지갑 목록 |
| GET | `/api/wallets/{walletId}` | 지갑 조회 (남의 지갑은 404) |
| POST | `/api/wallets/{walletId}/charges` | 충전. `Idempotency-Key`(UUID) 헤더 필수, 본문 `{"amount": "10000"}` |
| POST | `/api/wallets/{walletId}/transfers` | 송금(walletId = 보내는 지갑). `Idempotency-Key`(UUID) 헤더 필수, 본문 `{"recipientEmail": "b@example.com", "amount": "10000"}` |
| GET | `/api/wallets/{walletId}/entries?before=&size=` | 거래내역(원장 분개) 최신순, 커서 페이지네이션 (남의 지갑은 404) |

## 충전 규칙
- 통화는 지갑에서 정해지므로 본문에 받지 않는다. 금액은 통화 소수 자릿수(KRW·JPY 0, USD 2)를 넘으면 400.
- 외부(은행) 입금은 **즉시 성공으로 가정**한다. 은행 연동·실패·지연은 범위 밖이라 원장에 status가 없다(커밋된 거래 = 완료된 거래).
- 한도(정책 가정값): 1회 충전 한도 KRW 1,000,000 · USD 1,000.00 · JPY 100,000 (초과 시 400 `CHARGE_LIMIT_EXCEEDED`),
  지갑 보유 한도 KRW 2,000,000 · USD 2,000.00 · JPY 200,000 (초과 시 422 `BALANCE_LIMIT_EXCEEDED`, 송금 입금에도 적용).
  정책 값이라 DB CHECK가 아니라 도메인에서만 검사한다.
- 응답: `201 {transactionId, walletId, currency, amount, balanceAfter, createdAt}`. `balanceAfter`는 그 거래 직후 잔액.

## 송금 규칙
- 받는 지갑은 `recipientEmail` + 보내는 지갑의 통화로 찾는다. 같은 통화끼리만 보낸다. 1회 송금 한도는 따로 없다.
- 차감 → 입금 → 원장 기록이 한 트랜잭션이다. 입금이 실패하면 먼저 차감한 금액까지 롤백된다.
- 응답: `201 {transactionId, walletId, recipientEmail, currency, amount, balanceAfter, createdAt}`. `walletId`·`balanceAfter`는 보낸 지갑 기준이며, 받는 사람의 지갑 id·잔액은 주지 않는다.

| 상황 | 응답 |
|---|---|
| 이메일 누락·형식 오류 / 본인에게 송금 | 400 `INVALID_INPUT` / `INVALID_RECIPIENT` |
| 미가입, 또는 받는 사람에게 해당 통화 지갑이 없음 (구분하지 않음) | 404 `RECIPIENT_NOT_FOUND` |
| 보내는 지갑 잔액 부족 | 422 `INSUFFICIENT_BALANCE` |
| 받는 지갑 보유 한도 초과 (이유는 밝히지 않음) | 422 `RECIPIENT_CANNOT_RECEIVE` |
| 지갑 락을 1초 안에 얻지 못함 (충전도 같음). 돈은 움직이지 않았으므로 같은 키로 재시도 | 503 `WALLET_BUSY` + `Retry-After: 1` |

## 거래내역
- 지갑 분개(WALLET) 1줄 = 내역 1줄. 잔액 캐시가 아니라 원장을 그대로 읽는다.
- 응답: `200 {items: [{entryId, transactionId, type, currency, amount, balanceAfter, counterparty, createdAt}], nextCursor}`.
  `amount`는 부호 있는 금액(+입금 / −출금), `balanceAfter`는 그 분개 직후 잔액.
- `counterparty`는 송금 상대의 가린 이메일(`he***@gmail.com`), 충전이면 `null`.
- 페이지네이션은 키셋(분개 id) 방식: `nextCursor`를 다음 요청의 `before`로 넘긴다. `null`이면 마지막 페이지.
  `ix_ledger_entries_wallet_id (wallet_id, id)` 인덱스를 역순으로 타므로 OFFSET과 달리 깊은 페이지도 비용이 일정하고,
  조회 중 새 거래가 들어와도 항목이 밀리거나 중복되지 않는다. 전체 건수(COUNT)는 주지 않는다.
- `size` 1~100(기본 20), `before` 1 이상. 범위·형식 오류는 400 `INVALID_INPUT`.

## 멱등성
| 상황 | 응답 |
|---|---|
| 헤더 없음 / UUID 아님 | 400 `IDEMPOTENCY_KEY_REQUIRED` / `INVALID_IDEMPOTENCY_KEY` |
| 처음 보는 키 | 처리 후 201 |
| 같은 키 · 같은 요청 | 원래 결과 그대로 201 + `Idempotent-Replayed: true` (잔액은 한 번만 반영) |
| 같은 키 · 다른 요청 (금액·지갑·받는 사람·거래 유형이 다름) | 422 `IDEMPOTENCY_KEY_REUSED` |

- 키는 사용자별로 유일하다: UNIQUE(user_id, idempotency_key). 대소문자만 다른 키는 같은 키로 본다.
- "같은 요청"은 원본 JSON 바이트가 아니라 정규화한 값(충전 `type=CHARGE&walletId=..&currency=..&amount=..`, 송금 `type=TRANSFER&fromWalletId=..&currency=..&amount=..&recipientEmail=..`)의 SHA-256으로 판정한다. 공백·필드 순서·`10000`/`10000.00` 차이는 같은 요청이다.
