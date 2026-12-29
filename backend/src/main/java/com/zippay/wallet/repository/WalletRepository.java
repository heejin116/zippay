package com.zippay.wallet.repository;

import com.zippay.common.money.Currency;
import com.zippay.wallet.domain.Wallet;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface WalletRepository extends JpaRepository<Wallet, Long> {
    List<Wallet> findAllByUserIdOrderByIdAsc(Long userId);

    // 소유자 조건을 쿼리에 같이 건다 → 남의 지갑은 "없음"과 구분되지 않는다 (404)
    Optional<Wallet> findByIdAndUserId(Long id, Long userId);

    // 송금 받는 지갑 찾기 (uk_wallets_user_currency라 최대 1개)
    Optional<Wallet> findByUserIdAndCurrency(Long userId, Currency currency);

    boolean existsByUserIdAndCurrency(Long userId, Currency currency);

    /**
     * 지금 트랜잭션에서 락을 기다리는 시간을 1초로 제한한다. 넘으면 PessimisticLockingFailureException → 전체 롤백 → 503.
     * 제한이 없으면 누군가 락을 오래 쥔 동안 기다리는 송금들이 커넥션 풀(10개)을 전부 붙잡아,
     * 락과 무관한 조회까지 커넥션을 못 얻고 실패한다 (12/29 실험: 60초 점유 중 무관한 조회 450건 중 151건 실패).
     * 1초인 이유: 한 지갑에 50명이 몰려도 송금 전체가 최대 0.65초라, 정상적인 대기는 끊지 않는다.
     * SET LOCAL이라 트랜잭션이 끝나면 원래 값으로 돌아간다 → 같은 커넥션을 쓰는 다른 요청에 영향이 없다.
     */
    @Modifying
    @Query(value = "SET LOCAL lock_timeout = '1s'", nativeQuery = true)
    void limitLockWaitInCurrentTransaction();

    /**
     * SELECT ... FOR UPDATE — 커밋할 때까지 다른 트랜잭션의 락·수정을 막는다 (Lost Update 방지).
     * 데드락 방지 규칙(지갑 id 오름차순, 필요한 락을 처음에 한꺼번에)을 한 곳에서 지키기 위해
     * LedgerService만 호출한다. 다른 곳에서 직접 부르지 말 것.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select w from Wallet w where w.id = :id")
    Optional<Wallet> findByIdForUpdate(@Param("id") Long id);
}
