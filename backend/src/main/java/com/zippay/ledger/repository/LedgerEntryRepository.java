package com.zippay.ledger.repository;

import com.zippay.ledger.domain.LedgerEntry;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;

/** 분개 조회 전용. 분개는 LedgerTransaction.create()로만 만들어지므로 여기서 저장하지 않는다. */
public interface LedgerEntryRepository extends JpaRepository<LedgerEntry, Long> {

    /**
     * 지갑 거래내역 (최신순, 키셋 페이지네이션). 분개 id보다 작은 것만 limit개.
     * - ix_ledger_entries_wallet_id (wallet_id, id) WHERE wallet_id IS NOT NULL 인덱스를 역순으로 탄다.
     *   OFFSET과 달리 페이지가 깊어져도 비용이 일정하고, 조회 중 새 거래가 들어와도 항목이 밀리거나 중복되지 않는다.
     * - wallet_id가 있으면 WALLET 분개이므로 account_type 조건은 따로 걸지 않는다.
     * - 헤더(유형·일시)를 fetch join — 트랜잭션 밖에서 응답을 만들지 않더라도 N+1을 막는다.
     */
    @Query("""
            select e from LedgerEntry e
            join fetch e.transaction
            where e.walletId = :walletId and e.id < :beforeId
            order by e.id desc
            """)
    List<LedgerEntry> findWalletHistory(@Param("walletId") Long walletId,
                                        @Param("beforeId") Long beforeId,
                                        Limit limit);

    /**
     * 거래들의 상대방 = 같은 거래에서 내 지갑이 아닌 WALLET 분개의 주인. 충전은 상대 분개가 EXTERNAL(wallet_id NULL)이라 나오지 않는다.
     * 한 페이지를 id 목록으로 한 번에 조회해 건수만큼 쿼리가 나가는 것(N+1)을 막는다. ix_ledger_entries_tx 인덱스를 탄다.
     */
    @Query("""
            select new com.zippay.ledger.repository.Counterparty(e.transaction.id, u.email)
            from LedgerEntry e
            join Wallet w on w.id = e.walletId
            join User u on u.id = w.userId
            where e.transaction.id in :transactionIds and e.walletId <> :walletId
            """)
    List<Counterparty> findCounterparties(@Param("transactionIds") Collection<Long> transactionIds,
                                          @Param("walletId") Long walletId);
}
