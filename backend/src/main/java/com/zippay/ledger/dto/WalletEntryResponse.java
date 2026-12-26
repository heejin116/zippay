package com.zippay.ledger.dto;

import com.zippay.ledger.domain.LedgerEntry;
import com.zippay.ledger.domain.LedgerTransaction;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;

/**
 * 지갑 거래내역 1줄 = 지갑 분개 1줄.
 * amount는 부호 있는 금액(+입금 / −출금), balanceAfter는 그 분개 직후 잔액 — 재계산 없이 원장 값을 그대로 보여 준다.
 * counterparty는 송금 상대의 가린 이메일(he***@gmail.com), 충전이면 null.
 * 금액은 WalletResponse·ChargeResponse와 같은 이유로 문자열, 통화 자릿수로 표시한다.
 */
public record WalletEntryResponse(Long entryId,
                                  Long transactionId,
                                  String type,
                                  String currency,
                                  String amount,
                                  String balanceAfter,
                                  String counterparty,
                                  Instant createdAt) {

    public static WalletEntryResponse from(LedgerEntry entry, String counterparty) {
        LedgerTransaction tx = entry.getTransaction();
        int scale = entry.getCurrency().fractionDigits();
        return new WalletEntryResponse(
                entry.getId(),
                tx.getId(),
                tx.getType().name(),
                entry.getCurrency().name(),
                format(entry.getAmount(), scale),
                format(entry.getBalanceAfter(), scale),
                counterparty,
                tx.getCreatedAt());
    }

    // UNNECESSARY: 자릿수 불변식이 깨져 있으면 반올림으로 숨기지 않고 예외로 드러낸다
    private static String format(BigDecimal value, int scale) {
        return value.setScale(scale, RoundingMode.UNNECESSARY).toPlainString();
    }
}
