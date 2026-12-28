package com.zippay.ledger.repository;

import com.zippay.auth.domain.Email;

/** 거래의 상대방 (조회 전용). 이메일은 응답에 그대로 싣지 말고 masked()로 내보낸다. */
public record Counterparty(Long transactionId, Email email) {
}
