package com.zippay.transfer.dto;

import com.zippay.auth.domain.Email;
import com.zippay.ledger.domain.LedgerEntry;
import com.zippay.ledger.domain.LedgerTransaction;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;

/**
 * 송금 결과 (보낸 사람용). 첫 요청과 재요청 모두 원장 거래에서 만든다.
 * <b>보낸 사람의 분개(−)만 사용한다</b> — 같은 거래에 받는 사람의 지갑 id와 balance_after도 들어 있어 섞이면 잔액이 노출된다.
 * recipientEmail은 원장에 없어 요청 값을 쓴다. 재요청도 해시가 같아야 여기까지 오므로 항상 원래 요청의 값과 같다.
 *
 * @param walletId     보낸 지갑
 * @param amount       보낸 금액 (양수)
 * @param balanceAfter 이 거래 직후 보낸 지갑의 잔액
 */
public record TransferResponse(Long transactionId,
                               Long walletId,
                               String recipientEmail,
                               String currency,
                               String amount,
                               String balanceAfter,
                               Instant createdAt) {

    public static TransferResponse from(LedgerTransaction tx, Email recipientEmail) {
        LedgerEntry sent = tx.getEntries().stream()
                .filter(e -> e.isWallet() && e.getAmount().signum() < 0)
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("송금 거래에 출금 분개가 없습니다: " + tx.getId()));
        int scale = tx.getCurrency().fractionDigits();
        return new TransferResponse(
                tx.getId(),
                sent.getWalletId(),
                recipientEmail.value(),
                tx.getCurrency().name(),
                format(sent.getAmount().negate(), scale),
                format(sent.getBalanceAfter(), scale),
                tx.getCreatedAt());
    }

    // UNNECESSARY: 자릿수 불변식이 깨져 있으면 반올림으로 숨기지 않고 예외로 드러낸다 (ChargeResponse와 같음)
    private static String format(BigDecimal value, int scale) {
        return value.setScale(scale, RoundingMode.UNNECESSARY).toPlainString();
    }
}
