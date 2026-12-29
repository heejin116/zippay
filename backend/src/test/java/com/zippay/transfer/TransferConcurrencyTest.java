package com.zippay.transfer;

import com.zippay.TestcontainersConfiguration;
import com.zippay.auth.domain.Email;
import com.zippay.auth.domain.User;
import com.zippay.auth.repository.UserRepository;
import com.zippay.charge.service.ChargeService;
import com.zippay.ledger.domain.LedgerTransaction;
import com.zippay.ledger.domain.LedgerTransactionType;
import com.zippay.ledger.repository.LedgerReconciliationRepository;
import com.zippay.ledger.repository.LedgerTransactionRepository;
import com.zippay.outbox.repository.OutboxEventRepository;
import com.zippay.transfer.service.TransferResult;
import com.zippay.transfer.service.TransferService;
import com.zippay.wallet.domain.Wallet;
import com.zippay.wallet.exception.InsufficientBalanceException;
import com.zippay.wallet.repository.WalletRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.stream.Collectors;

import static com.zippay.common.money.Currency.KRW;
import static com.zippay.support.ConcurrentRunner.runConcurrently;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * 송금의 동시성 검증: 데드락 없음, 중복 실행 없음, 초과 출금 없음.
 * ChargeConcurrencyTest와 같은 이유로 테스트 트랜잭션 없이 실제 커밋으로 검증한다.
 * 여기서는 "돈이 맞는가"만 본다. 처리량·응답시간은 실행 환경에 좌우되므로 k6로 따로 잰다.
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class TransferConcurrencyTest {

    // Hikari 기본 풀(10)보다 작게: 스레드마다 커넥션을 하나씩 잡고 락을 기다린다
    static final int THREADS = 8;
    static final int ROUNDS = 20;

    @Autowired TransferService transferService;
    @Autowired ChargeService chargeService;
    @Autowired UserRepository userRepository;
    @Autowired WalletRepository walletRepository;
    @Autowired LedgerTransactionRepository ledgerTransactionRepository;
    @Autowired LedgerReconciliationRepository reconciliation;
    @Autowired OutboxEventRepository outboxEventRepository;

    /**
     * A→B와 B→A가 엇갈리면, 락을 "보내는 지갑 먼저"로 잡을 때 서로 상대의 지갑을 기다리는 데드락이 난다.
     * LedgerService.lockWalletsInIdOrder()의 .sorted()를 지우면 이 테스트가 deadlock detected 또는 lock timeout으로 실패해야 한다.
     * 한 번은 운 좋게 비껴갈 수 있어 여러 라운드를 돌린다.
     */
    @Test
    void opposite_direction_transfers_do_not_deadlock_and_preserve_total() throws Exception {
        Member alice = member(100_000);
        Member bob = member(100_000);

        for (int round = 0; round < ROUNDS; round++) {
            List<Callable<TransferResult>> tasks = new ArrayList<>();
            for (int i = 0; i < THREADS / 2; i++) {
                tasks.add(transfer(alice, bob, newKey(), 100));
                tasks.add(transfer(bob, alice, newKey(), 300));
            }
            assertThat(successes(runConcurrently(tasks))).hasSize(THREADS).noneMatch(TransferResult::replayed);
        }

        // 라운드마다 alice는 -400 +1200
        int netToAlice = ROUNDS * (THREADS / 2) * (300 - 100);
        assertThat(balanceOf(alice)).isEqualByComparingTo(String.valueOf(100_000 + netToAlice));
        assertThat(balanceOf(bob)).isEqualByComparingTo(String.valueOf(100_000 - netToAlice));
        assertReconciled();
    }

    @Test
    void concurrent_retries_with_same_key_move_money_exactly_once() throws Exception {
        Member alice = member(30_000);
        Member bob = member(0);
        String key = newKey();

        List<TransferResult> results = successes(runConcurrently(
                Collections.nCopies(THREADS, transfer(alice, bob, key, 10_000))));

        assertThat(results).hasSize(THREADS);                              // 전원 성공 응답
        assertThat(results).filteredOn(r -> !r.replayed()).hasSize(1);    // 실제 실행은 1번
        assertThat(results).extracting(TransferResult::response).containsOnly(results.get(0).response());
        assertThat(balanceOf(alice)).isEqualByComparingTo("20000");
        assertThat(balanceOf(bob)).isEqualByComparingTo("10000");
        assertReconciled();
    }

    @Test
    void concurrent_retries_of_full_balance_transfer_are_not_reported_as_insufficient() throws Exception {
        // 전액 송금: 후행은 락을 얻은 뒤 잔액 0을 본다. 그래도 "잔액 부족"이 아니라 원래 성공 결과를 받아야 한다
        Member alice = member(10_000);
        Member bob = member(0);

        List<Object> outcomes = runConcurrently(
                Collections.nCopies(THREADS, transfer(alice, bob, newKey(), 10_000)));

        assertThat(outcomes).noneMatch(o -> o instanceof InsufficientBalanceException);
        assertThat(successes(outcomes)).hasSize(THREADS)
                .filteredOn(r -> !r.replayed()).hasSize(1);
        assertThat(balanceOf(alice)).isEqualByComparingTo("0");
        assertThat(balanceOf(bob)).isEqualByComparingTo("10000");
        assertReconciled();
    }

    @Test
    void concurrent_withdrawals_never_exceed_balance() throws Exception {
        // 잔액 5,000원에서 1,000원씩 8건. 락 없이 "잔액 확인 → 차감"을 하면 5건보다 많이 통과할 수 있다
        Member alice = member(5_000);
        Member bob = member(0);

        List<Callable<TransferResult>> tasks = new ArrayList<>();
        for (int i = 0; i < THREADS; i++) {
            tasks.add(transfer(alice, bob, newKey(), 1_000));
        }
        List<Object> outcomes = runConcurrently(tasks);

        assertThat(outcomes).filteredOn(o -> o instanceof InsufficientBalanceException).hasSize(3);
        assertThat(successes(outcomes))
                .extracting(r -> r.response().balanceAfter())
                .containsExactlyInAnyOrder("4000", "3000", "2000", "1000", "0");   // 하나씩 차례로 처리됨
        assertThat(balanceOf(alice)).isEqualByComparingTo("0");
        assertThat(balanceOf(bob)).isEqualByComparingTo("5000");
        assertReconciled();
    }

    /**
     * 지갑 10개 사이의 무작위 송금 500건을 한꺼번에 보낸다: 정상 380 + 같은 키 재시도 100 + 잔액 부족 20.
     * 처리 순서는 매번 달라도 결과는 정해져 있게 만들었다 — 정상 송금은 어떤 순서로 처리돼도 잔액이 모자라지 않고,
     * 부족 건은 전체 돈보다 큰 금액이라 항상 실패한다. 그래서 총액뿐 아니라 지갑별 최종 잔액까지 정확히 비교할 수 있다.
     * (총액만 보면 "A에게 갈 돈이 B에게 간" 오류를 놓친다)
     */
    @Test
    void five_hundred_mixed_concurrent_transfers_keep_every_wallet_exact() throws Exception {
        int wallets = 10, normal = 380, retries = 100, insufficient = 20;
        int maxAmount = 1_000;
        int initial = normal * maxAmount;                     // 한 지갑이 정상 송금을 전부 떠안아도 모자라지 않는 금액
        int moreThanAllMoney = wallets * initial + 1;
        Random random = new Random(42);                       // 실패하면 같은 요청 구성으로 다시 돌려볼 수 있게 고정

        List<Member> members = new ArrayList<>();
        for (int i = 0; i < wallets; i++) {
            members.add(member(initial));
        }
        long[] expected = new long[wallets];
        Arrays.fill(expected, initial);

        List<Callable<TransferResult>> normals = new ArrayList<>();
        for (int i = 0; i < normal; i++) {
            int from = random.nextInt(wallets);
            int to = (from + 1 + random.nextInt(wallets - 1)) % wallets;     // from과 항상 다르다
            int amount = 1 + random.nextInt(maxAmount);
            normals.add(transfer(members.get(from), members.get(to), newKey(), amount));
            expected[from] -= amount;
            expected[to] += amount;
        }
        List<Callable<TransferResult>> tasks = new ArrayList<>(normals);
        for (int i = 0; i < retries; i++) {
            tasks.add(normals.get(random.nextInt(normal)));                  // 같은 키·같은 내용
        }
        for (int i = 0; i < insufficient; i++) {
            int from = random.nextInt(wallets);
            tasks.add(transfer(members.get(from), members.get((from + 1) % wallets), newKey(), moreThanAllMoney));
        }
        Collections.shuffle(tasks, random);

        long startedAt = System.nanoTime();
        List<Object> outcomes = runConcurrently(tasks);
        System.out.printf("동시 송금 %d건 처리: %d ms%n", tasks.size(), (System.nanoTime() - startedAt) / 1_000_000);

        // 1. 요청별 결과: 데드락·타임아웃 등 예상 밖 오류가 있으면 successes()가 실패시킨다
        List<TransferResult> results = successes(outcomes);
        assertThat(outcomes).filteredOn(o -> o instanceof InsufficientBalanceException).hasSize(insufficient);
        assertThat(results).filteredOn(r -> !r.replayed()).hasSize(normal);
        assertThat(results).filteredOn(TransferResult::replayed).hasSize(retries);

        // 2. 지갑별 최종 잔액이 계산한 값과 정확히 같다
        for (int i = 0; i < wallets; i++) {
            assertThat(balanceOf(members.get(i))).as("지갑 %d", i).isEqualByComparingTo(BigDecimal.valueOf(expected[i]));
        }

        // 3. 원장의 송금 거래 수 = 실제로 실행된 송금 수 (재시도·실패는 기록을 늘리지 않는다)
        Set<Long> userIds = members.stream().map(Member::userId).collect(Collectors.toSet());
        Set<Long> transferIds = ledgerTransactionRepository.findAll().stream()
                .filter(tx -> tx.getType() == LedgerTransactionType.TRANSFER && userIds.contains(tx.getUserId()))
                .map(LedgerTransaction::getId)
                .collect(Collectors.toSet());
        assertThat(transferIds).hasSize(normal);

        // 4. outbox 이벤트도 실행된 송금마다 정확히 1건 (uk_outbox_transaction이 거래당 2건을 막는다)
        assertThat(outboxEventRepository.findAll())
                .filteredOn(e -> transferIds.contains(e.getTransactionId()))
                .hasSize(normal);
        assertReconciled();
    }

    // ---------- 헬퍼 ----------

    private record Member(Long userId, String email, Long walletId) {}

    /** 잔액은 원장을 거쳐 충전으로 채운다 — 직접 넣으면 대사 쿼리가 불일치로 잡는다 */
    private Member member(int balance) {
        String email = "transfer-concurrency-" + UUID.randomUUID() + "@zippay.com";
        Long userId = userRepository.save(User.create(new Email(email), "hash")).getId();
        Long walletId = walletRepository.save(Wallet.create(userId, KRW)).getId();
        if (balance > 0) {
            chargeService.charge(userId, walletId, newKey(), BigDecimal.valueOf(balance));
        }
        return new Member(userId, email, walletId);
    }

    private Callable<TransferResult> transfer(Member from, Member to, String key, int amount) {
        return () -> transferService.transfer(
                from.userId(), from.walletId(), key, to.email(), BigDecimal.valueOf(amount));
    }

    /** 성공 결과만 모은다. 잔액 부족 외의 실패(데드락 등)는 원인을 붙여 테스트를 실패시킨다. */
    private static List<TransferResult> successes(List<Object> outcomes) {
        List<TransferResult> results = new ArrayList<>();
        for (Object o : outcomes) {
            if (o instanceof TransferResult r) {
                results.add(r);
            } else if (!(o instanceof InsufficientBalanceException)) {
                throw new AssertionError("예상하지 못한 실패", (Throwable) o);
            }
        }
        return results;
    }

    private BigDecimal balanceOf(Member member) {
        return walletRepository.findById(member.walletId()).orElseThrow().getBalance();
    }

    private void assertReconciled() {
        assertThat(reconciliation.findUnbalancedTransactionIds()).isEmpty();
        assertThat(reconciliation.findWalletIdsWithBalanceMismatch()).isEmpty();
        assertThat(reconciliation.findCurrenciesWithTotalMismatch()).isEmpty();
    }

    private static String newKey() { return UUID.randomUUID().toString(); }
}
