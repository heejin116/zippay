package com.zippay.transfer.service;

import com.zippay.auth.domain.Email;
import com.zippay.auth.domain.User;
import com.zippay.auth.repository.UserRepository;
import com.zippay.common.idempotency.IdempotencyKey;
import com.zippay.common.idempotency.RequestHash;
import com.zippay.common.money.Currency;
import com.zippay.common.money.InvalidAmountException;
import com.zippay.ledger.service.IdempotentLedgerResult;
import com.zippay.ledger.service.IdempotentLedgerService;
import com.zippay.ledger.service.Posting;
import com.zippay.transfer.dto.TransferResponse;
import com.zippay.transfer.exception.InvalidRecipientException;
import com.zippay.transfer.exception.RecipientCannotReceiveException;
import com.zippay.transfer.exception.RecipientNotFoundException;
import com.zippay.wallet.domain.Wallet;
import com.zippay.wallet.exception.BalanceLimitExceededException;
import com.zippay.wallet.exception.WalletNotFoundException;
import com.zippay.wallet.repository.WalletRepository;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.List;

import static com.zippay.ledger.domain.LedgerTransactionType.TRANSFER;

/**
 * P2P 송금 유스케이스. 같은 통화 지갑끼리만 보낸다 (환전은 범위 밖).
 * 차감·입금·원장 기록은 LedgerService.post()의 한 트랜잭션이라 중간에 실패하면 차감까지 전부 롤백된다.
 *
 * <p><b>이 클래스에도 @Transactional을 걸지 않는다</b> — 이유는 IdempotentLedgerService 참고.
 */
@Service
public class TransferService {

    private final WalletRepository walletRepository;
    private final UserRepository userRepository;
    private final IdempotentLedgerService idempotentLedgerService;

    public TransferService(WalletRepository walletRepository,
                           UserRepository userRepository,
                           IdempotentLedgerService idempotentLedgerService) {
        this.walletRepository = walletRepository;
        this.userRepository = userRepository;
        this.idempotentLedgerService = idempotentLedgerService;
    }

    /**
     * 처리 순서:
     *   1. 키 형식 검증, 보내는 지갑 소유 확인(남의 지갑은 404), 이메일·금액 검증·정규화 → 요청 해시
     *   2. 멱등 실행: 이미 처리된 키면 원래 결과 재생(다른 요청이면 422), 처음이면 아래를 실행
     *      - 받는 지갑 찾기 (본인 400, 미가입·지갑 없음 404)
     *      - 두 지갑 락(id 오름차순) → 차감 → 입금 → 헤더+분개 저장, 한 트랜잭션
     */
    public TransferResult transfer(Long userId, Long fromWalletId, String rawIdempotencyKey,
                                   String rawRecipientEmail, BigDecimal requestedAmount) {
        String idempotencyKey = IdempotencyKey.normalize(rawIdempotencyKey);
        Wallet from = walletRepository.findByIdAndUserId(fromWalletId, userId)
                .orElseThrow(() -> new WalletNotFoundException("지갑을 찾을 수 없습니다."));
        Currency currency = from.getCurrency();
        Email recipientEmail = parseEmail(rawRecipientEmail);
        BigDecimal amount = normalizeAmount(currency, requestedAmount);
        String requestHash = RequestHash.sha256Hex(canonicalRequest(fromWalletId, currency, amount, recipientEmail));

        IdempotentLedgerResult result;
        try {
            result = idempotentLedgerService.execute(
                    userId, idempotencyKey, requestHash, TRANSFER, currency, () -> {
                        Long toWalletId = findRecipientWalletId(userId, recipientEmail, currency);
                        // 분개는 이 순서대로 적용된다: 차감 먼저, 입금 나중
                        return List.of(
                                Posting.wallet(fromWalletId, amount.negate()),
                                Posting.wallet(toWalletId, amount));
                    });
        } catch (BalanceLimitExceededException e) {
            // 송금에서 잔액이 늘어나는 쪽은 받는 지갑뿐이다. 이 시점에 차감까지 이미 롤백돼 있다
            throw new RecipientCannotReceiveException("받는 분이 지금 이 금액을 받을 수 없습니다.", e);
        }
        return new TransferResult(TransferResponse.from(result.transaction(), recipientEmail), result.replayed());
    }

    private Long findRecipientWalletId(Long senderId, Email email, Currency currency) {
        Long recipientId = userRepository.findByEmail(email)
                .map(User::getId)
                .orElseThrow(TransferService::recipientNotFound);
        // 여기서 막지 않으면 LedgerTransaction의 구조 검증에 걸려 500이 된다. 지갑이 통화당 1개라 본인 = 같은 지갑이다
        if (recipientId.equals(senderId)) {
            throw new InvalidRecipientException("본인에게는 송금할 수 없습니다.");
        }
        return walletRepository.findByUserIdAndCurrency(recipientId, currency)
                .map(Wallet::getId)
                .orElseThrow(TransferService::recipientNotFound);
    }

    private static RecipientNotFoundException recipientNotFound() {
        return new RecipientNotFoundException("받는 분을 찾을 수 없습니다. 이메일과 통화를 확인해주세요.");
    }

    private static Email parseEmail(String raw) {
        try {
            return new Email(raw);
        } catch (IllegalArgumentException e) {
            // @Email을 통과해도 길이 등 도메인 규칙에 걸릴 수 있다. 입력 오류이므로 500이 아니라 400
            throw new InvalidRecipientException(e.getMessage());
        }
    }

    private static BigDecimal normalizeAmount(Currency currency, BigDecimal amount) {
        if (amount.signum() <= 0) {
            throw new InvalidAmountException("송금 금액은 0보다 커야 합니다.");
        }
        return currency.normalize(amount);
    }

    /**
     * 해시 대상 정규화 문자열. 형식을 바꾸면 기존 키의 재요청이 전부 422가 되므로 바꾸지 않는다.
     * 이메일에는 '&'와 '='가 들어갈 수 있어 맨 뒤에 둔다 — 다른 필드로 오인될 여지가 없다.
     */
    static String canonicalRequest(Long fromWalletId, Currency currency, BigDecimal normalizedAmount, Email recipient) {
        return "type=" + TRANSFER
                + "&fromWalletId=" + fromWalletId
                + "&currency=" + currency.name()
                + "&amount=" + normalizedAmount.toPlainString()
                + "&recipientEmail=" + recipient.value();
    }
}
