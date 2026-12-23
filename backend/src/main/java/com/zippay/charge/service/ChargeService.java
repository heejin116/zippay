package com.zippay.charge.service;

import com.zippay.charge.domain.ChargeLimit;
import com.zippay.charge.dto.ChargeResponse;
import com.zippay.common.idempotency.IdempotencyKey;
import com.zippay.common.idempotency.RequestHash;
import com.zippay.common.money.Currency;
import com.zippay.common.money.InvalidAmountException;
import com.zippay.ledger.service.IdempotentLedgerResult;
import com.zippay.ledger.service.IdempotentLedgerService;
import com.zippay.ledger.service.Posting;
import com.zippay.wallet.domain.Wallet;
import com.zippay.wallet.exception.WalletNotFoundException;
import com.zippay.wallet.repository.WalletRepository;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;

import static com.zippay.ledger.domain.LedgerTransactionType.CHARGE;

/**
 * 충전 유스케이스. 외부(은행) 입금은 즉시 성공한다고 가정한다 — 은행 연동·실패·지연은 범위 밖이며,
 * 그래서 원장에 status가 없다 ("커밋된 거래 = 완료된 거래").
 *
 * <p>멱등 처리(키 선조회 → 실행 → 동시 요청이면 재조회)는 IdempotentLedgerService가 맡는다.
 * <b>이 클래스에도 @Transactional을 걸지 않는다</b> — 이유는 IdempotentLedgerService 참고.
 */
@Service
public class ChargeService {

    private final WalletRepository walletRepository;
    private final IdempotentLedgerService idempotentLedgerService;

    public ChargeService(WalletRepository walletRepository,
                         IdempotentLedgerService idempotentLedgerService) {
        this.walletRepository = walletRepository;
        this.idempotentLedgerService = idempotentLedgerService;
    }

    /**
     * 처리 순서:
     *   1. 키 형식 검증, 지갑 소유 확인(남의 지갑은 404), 금액 검증·정규화 → 요청 해시
     *   2. 멱등 실행: 이미 처리된 키면 원래 결과 재생(다른 요청이면 422), 처음이면 아래를 실행
     *      - 1회 충전 한도 확인 (키 조회 뒤에 둔다 — 한도 정책이 바뀌어도 이미 처리된 요청의 재생은 그대로 되도록)
     *      - 지갑 락 → 잔액 증가(보유 한도 검사) → 헤더+분개 저장, 한 트랜잭션
     */
    public ChargeResult charge(Long userId, Long walletId, String rawIdempotencyKey, BigDecimal requestedAmount) {
        String idempotencyKey = IdempotencyKey.normalize(rawIdempotencyKey);
        Wallet wallet = walletRepository.findByIdAndUserId(walletId, userId)
                .orElseThrow(() -> new WalletNotFoundException("지갑을 찾을 수 없습니다."));
        Currency currency = wallet.getCurrency();
        BigDecimal amount = normalizeAmount(currency, requestedAmount);
        String requestHash = RequestHash.sha256Hex(canonicalRequest(walletId, currency, amount));

        IdempotentLedgerResult result = idempotentLedgerService.execute(
                userId, idempotencyKey, requestHash, CHARGE, currency, () -> {
                    ChargeLimit.check(currency, amount);
                    return List.of(
                            Posting.wallet(walletId, amount),
                            Posting.external(amount.negate()));
                });
        return new ChargeResult(ChargeResponse.from(result.transaction()), result.replayed());
    }

    /** 0 이하·자릿수 초과를 거부하고 통화 자릿수로 맞춘다 ("10000.00" → "10000"). Wallet·LedgerEntry 검증과 같은 규칙. */
    private static BigDecimal normalizeAmount(Currency currency, BigDecimal amount) {
        if (amount.signum() <= 0) {
            throw new InvalidAmountException("충전 금액은 0보다 커야 합니다.");
        }
        currency.requireValidScale(amount);
        return amount.setScale(currency.fractionDigits(), RoundingMode.UNNECESSARY);
    }

    /** 해시 대상 정규화 문자열. 형식을 바꾸면 기존 키의 재요청이 전부 422가 되므로 바꾸지 않는다. */
    static String canonicalRequest(Long walletId, Currency currency, BigDecimal normalizedAmount) {
        return "type=" + CHARGE
                + "&walletId=" + walletId
                + "&currency=" + currency.name()
                + "&amount=" + normalizedAmount.toPlainString();
    }

}
