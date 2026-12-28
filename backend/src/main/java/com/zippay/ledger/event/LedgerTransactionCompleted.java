package com.zippay.ledger.event;

import com.zippay.ledger.domain.LedgerEntry;
import com.zippay.ledger.domain.LedgerTransaction;
import com.zippay.outbox.domain.OutboxEventType;

import java.math.RoundingMode;

/**
 * 거래 완료 이벤트의 내용. 다른 서비스로 나가는 형식이라 원장 엔티티를 그대로 내보내지 않고 필요한 값만 고른다.
 * 이메일과 balance_after(거래 후 잔액)는 넣지 않는다.
 *
 * @param amount       움직인 금액 (양수). 정밀도를 지키려고 API 응답처럼 문자열로 보낸다
 * @param fromWalletId 돈이 나간 지갑. 충전은 ZipPay 밖에서 들어오므로 null
 * @param toWalletId   돈이 들어온 지갑
 */
public record LedgerTransactionCompleted(Long transactionId,
                                         String currency,
                                         String amount,
                                         Long fromWalletId,
                                         Long toWalletId) {

    public static LedgerTransactionCompleted from(LedgerTransaction tx) {
        // 충전·송금 모두 분개가 2줄(−, +)이다 (LedgerTransaction 검증)
        LedgerEntry out = entryWithSign(tx, -1);
        LedgerEntry in = entryWithSign(tx, 1);
        return new LedgerTransactionCompleted(
                tx.getId(),
                tx.getCurrency().name(),
                in.getAmount().setScale(tx.getCurrency().fractionDigits(), RoundingMode.UNNECESSARY).toPlainString(),
                out.getWalletId(),      // EXTERNAL 분개면 null
                in.getWalletId());
    }

    public static OutboxEventType typeOf(LedgerTransaction tx) {
        return switch (tx.getType()) {
            case CHARGE -> OutboxEventType.CHARGE_COMPLETED;
            case TRANSFER -> OutboxEventType.TRANSFER_COMPLETED;
        };
    }

    private static LedgerEntry entryWithSign(LedgerTransaction tx, int sign) {
        return tx.getEntries().stream()
                .filter(e -> e.getAmount().signum() == sign)
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("거래 분개의 부호 구성이 잘못됐습니다: " + tx.getId()));
    }
}
