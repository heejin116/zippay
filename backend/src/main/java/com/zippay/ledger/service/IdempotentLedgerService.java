package com.zippay.ledger.service;

import com.zippay.common.error.DbConstraints;
import com.zippay.common.idempotency.IdempotencyKeyReusedException;
import com.zippay.common.money.Currency;
import com.zippay.ledger.domain.LedgerTransaction;
import com.zippay.ledger.domain.LedgerTransactionType;
import com.zippay.ledger.repository.LedgerTransactionRepository;
import com.zippay.wallet.exception.BalanceLimitExceededException;
import com.zippay.wallet.exception.InsufficientBalanceException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * "같은 키는 한 번만 실행"을 보장하며 원장에 기록한다. 충전·송금이 같은 경로를 쓰도록 한 곳에 모았다.
 *
 * <p><b>이 클래스와 이를 호출하는 서비스에는 의도적으로 @Transactional을 걸지 않는다.</b>
 * 실제로 돈이 움직이는 트랜잭션은 LedgerService.post() 하나다. 그 트랜잭션에서 멱등성 UNIQUE 위반이 나면
 * Postgres는 트랜잭션을 aborted 상태로 만들어 이후 SELECT도 거부하므로, "먼저 커밋된 거래를 재조회"하는 일은
 * 롤백이 끝난 뒤 새 트랜잭션에서만 할 수 있다. 바깥까지 한 트랜잭션으로 묶으면 그 재조회가 불가능하다.
 * 키 선조회도 트랜잭션 밖에서 해서, 재요청이 지갑 락을 잡지 않고 바로 응답하게 한다.
 */
@Service
public class IdempotentLedgerService {

    private static final String IDEMPOTENCY_CONSTRAINT = "uk_ledger_tx_user_idem_key";

    private final LedgerService ledgerService;
    private final LedgerTransactionRepository ledgerTransactionRepository;

    public IdempotentLedgerService(LedgerService ledgerService,
                                   LedgerTransactionRepository ledgerTransactionRepository) {
        this.ledgerService = ledgerService;
        this.ledgerTransactionRepository = ledgerTransactionRepository;
    }

    /**
     * 처리 순서:
     *   1. 키 선조회: 이미 있으면 해시 비교 → 같으면 원래 거래 반환, 다르면 422
     *   2. 처음 보는 키일 때만 postings를 평가 (한도 확인 등 "새로 실행할 때만" 할 검사를 여기에 둔다)
     *   3. LedgerService.post() — 락 → 잔액 변경 → 헤더+분개 저장, 한 트랜잭션
     *   4. 3에서 멱등성 UNIQUE 위반 = 같은 키의 동시 요청이 먼저 커밋됨 → 롤백 후 재조회해서 1과 같이 처리
     *      잔액 부족·보유 한도 초과도 선행 요청이 잔액을 바꿔서 난 것일 수 있으므로, 던지기 전에 같은 키의 거래를 확인한다
     * 실패한 요청은 롤백되어 키가 남지 않으므로, 같은 키로 재시도하면 다시 실행된다 (효과가 없었으므로 안전).
     *
     * @param idempotencyKey IdempotencyKey.normalize()를 거친 키
     * @param requestHash    거래 유형을 포함한 정규화 요청의 해시 (RequestHash)
     * @param postings       새로 실행할 때만 호출된다. 여기서 던진 예외는 그대로 전파되고 아무것도 기록되지 않는다
     */
    public IdempotentLedgerResult execute(Long userId,
                                          String idempotencyKey,
                                          String requestHash,
                                          LedgerTransactionType type,
                                          Currency currency,
                                          Supplier<List<Posting>> postings) {
        Optional<LedgerTransaction> existing = findWithEntries(userId, idempotencyKey);
        if (existing.isPresent()) {
            return replay(existing.get(), requestHash);
        }

        List<Posting> newPostings = postings.get();
        try {
            ledgerService.post(userId, idempotencyKey, requestHash, type, currency, newPostings);
        } catch (DataIntegrityViolationException e) {
            if (!DbConstraints.isViolationOf(e, IDEMPOTENCY_CONSTRAINT)) {
                throw e;
            }
            // 여기는 post()의 트랜잭션이 이미 롤백된 뒤라 새 트랜잭션에서 커밋된 선행 거래가 보인다
            LedgerTransaction winner = findWithEntries(userId, idempotencyKey).orElseThrow(() -> e);
            return replay(winner, requestHash);
        } catch (InsufficientBalanceException | BalanceLimitExceededException e) {
            // 같은 키의 선행 요청이 끝날 때까지 지갑 락을 기다렸다면, 여기서 본 잔액은 그 거래가 이미 반영된 값이다.
            // (예: 전액 송금의 동시 재시도 → 잔액 0을 보고 "부족") 이때 오류를 내면 성공한 거래를 실패로 알리게 되고,
            // 사용자가 새 키로 다시 보내 중복 송금할 수 있다. 같은 키의 거래가 없으면 진짜 실패이므로 그대로 던진다.
            LedgerTransaction winner = findWithEntries(userId, idempotencyKey).orElseThrow(() -> e);
            return replay(winner, requestHash);
        }

        // createdAt은 DB DEFAULT로 채워지므로 커밋 후 다시 읽는다. 재생 경로와 같은 방식으로 응답을 만들기 위해서이기도 하다.
        LedgerTransaction created = findWithEntries(userId, idempotencyKey)
                .orElseThrow(() -> new IllegalStateException("방금 커밋한 " + type + " 거래를 찾을 수 없습니다."));
        return new IdempotentLedgerResult(created, false);
    }

    private Optional<LedgerTransaction> findWithEntries(Long userId, String idempotencyKey) {
        return ledgerTransactionRepository.findWithEntriesByUserIdAndIdempotencyKey(userId, idempotencyKey);
    }

    private static IdempotentLedgerResult replay(LedgerTransaction existing, String requestHash) {
        // 해시에 거래 유형이 들어 있으므로, 같은 키를 충전과 송금에 섞어 써도 여기서 422가 된다
        if (!existing.getRequestHash().equals(requestHash)) {
            throw new IdempotencyKeyReusedException("이미 사용한 Idempotency-Key로 다른 요청을 보낼 수 없습니다.");
        }
        return new IdempotentLedgerResult(existing, true);
    }
}
