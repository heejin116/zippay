package com.zippay.ledger.service;

import com.zippay.common.error.InvalidQueryParameterException;
import com.zippay.ledger.domain.LedgerEntry;
import com.zippay.ledger.domain.LedgerTransaction;
import com.zippay.ledger.domain.LedgerTransactionType;
import com.zippay.ledger.dto.WalletEntryPage;
import com.zippay.ledger.dto.WalletEntryResponse;
import com.zippay.ledger.repository.Counterparty;
import com.zippay.ledger.repository.LedgerEntryRepository;
import com.zippay.wallet.exception.WalletNotFoundException;
import com.zippay.wallet.repository.WalletRepository;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 원장 읽기 전용 유스케이스. 쓰기(LedgerService.post)와 분리해 락·잔액 변경 경로에 섞이지 않게 한다.
 * 잔액 캐시(wallets.balance)가 아니라 원장(분개)을 그대로 보여 주므로, 화면의 내역과 잔액이 어긋나면 대사 문제로 드러난다.
 */
@Service
public class LedgerQueryService {

    static final int DEFAULT_SIZE = 20;
    static final int MAX_SIZE = 100;

    private final WalletRepository walletRepository;
    private final LedgerEntryRepository ledgerEntryRepository;

    public LedgerQueryService(WalletRepository walletRepository, LedgerEntryRepository ledgerEntryRepository) {
        this.walletRepository = walletRepository;
        this.ledgerEntryRepository = ledgerEntryRepository;
    }

    /**
     * @param before 이 분개 id보다 오래된 것부터 (null이면 최신부터)
     * @param size   1~100, null이면 20
     */
    @Transactional(readOnly = true)
    public WalletEntryPage walletHistory(Long userId, Long walletId, Long before, Integer size) {
        int pageSize = size == null ? DEFAULT_SIZE : size;
        if (pageSize < 1 || pageSize > MAX_SIZE) {
            throw new InvalidQueryParameterException("size는 1~" + MAX_SIZE + " 사이여야 합니다.");
        }
        if (before != null && before < 1) {
            throw new InvalidQueryParameterException("before는 1 이상이어야 합니다.");
        }
        // 소유자 조건을 함께 건다 → 남의 지갑은 없는 지갑과 똑같이 404 (존재 여부 비노출)
        if (walletRepository.findByIdAndUserId(walletId, userId).isEmpty()) {
            throw new WalletNotFoundException("지갑을 찾을 수 없습니다.");
        }

        // 1건 더 읽어서 다음 페이지 유무를 판단한다 (COUNT 쿼리 없이)
        List<LedgerEntry> rows = ledgerEntryRepository.findWalletHistory(
                walletId, before == null ? Long.MAX_VALUE : before, Limit.of(pageSize + 1));
        boolean hasNext = rows.size() > pageSize;
        List<LedgerEntry> page = hasNext ? rows.subList(0, pageSize) : rows;
        Map<Long, String> counterparties = maskedCounterparties(page, walletId);
        List<WalletEntryResponse> items = page.stream()
                .map(e -> WalletEntryResponse.from(e, counterparties.get(e.getTransaction().getId())))
                .toList();
        Long nextCursor = hasNext ? items.getLast().entryId() : null;
        return new WalletEntryPage(items, nextCursor);
    }

    /** 거래 id → 상대방의 가린 이메일. 송금이 없는 페이지면 조회하지 않는다. */
    private Map<Long, String> maskedCounterparties(List<LedgerEntry> page, Long walletId) {
        List<Long> transferIds = page.stream()
                .map(LedgerEntry::getTransaction)
                .filter(tx -> tx.getType() == LedgerTransactionType.TRANSFER)
                .map(LedgerTransaction::getId)
                .toList();
        if (transferIds.isEmpty()) {
            return Map.of();
        }
        // 송금은 WALLET 분개가 2줄이라(LedgerTransaction 검증) 상대는 거래당 정확히 1명이다
        return ledgerEntryRepository.findCounterparties(transferIds, walletId).stream()
                .collect(Collectors.toMap(Counterparty::transactionId, c -> c.email().masked()));
    }
}
