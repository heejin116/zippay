package com.zippay.ledger.service;

import com.zippay.ledger.domain.LedgerTransaction;

/**
 * @param transaction 분개까지 읽어 온 거래 (트랜잭션 밖에서 응답을 만들 수 있다)
 * @param replayed    true면 이번에 실행한 것이 아니라 이미 처리된 요청의 원래 거래
 */
public record IdempotentLedgerResult(LedgerTransaction transaction, boolean replayed) {
}
