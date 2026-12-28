package com.zippay.outbox;

import com.zippay.TestcontainersConfiguration;
import com.zippay.auth.domain.Email;
import com.zippay.auth.domain.User;
import com.zippay.auth.repository.UserRepository;
import com.zippay.charge.service.ChargeService;
import com.zippay.ledger.repository.LedgerReconciliationRepository;
import com.zippay.ledger.repository.LedgerTransactionRepository;
import com.zippay.outbox.repository.OutboxEventRepository;
import com.zippay.transfer.service.TransferService;
import com.zippay.wallet.domain.Wallet;
import com.zippay.wallet.repository.WalletRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.math.BigDecimal;
import java.util.UUID;

import static com.zippay.common.money.Currency.KRW;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;

/**
 * 원자성: 이벤트 저장이 실패하면 이미 끝난 차감·입금·원장 기록까지 롤백돼야 한다.
 * outbox 리포지토리만 가짜로 바꿔 실패를 만들고, 지갑·원장은 실제 DB로 확인한다.
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class OutboxAtomicityTest {

    @MockitoBean OutboxEventRepository outboxEventRepository;

    @Autowired TransferService transferService;
    @Autowired ChargeService chargeService;
    @Autowired UserRepository userRepository;
    @Autowired WalletRepository walletRepository;
    @Autowired LedgerTransactionRepository ledgerTransactionRepository;
    @Autowired LedgerReconciliationRepository reconciliation;

    @Test
    void transfer_is_rolled_back_when_event_cannot_be_saved() {
        Member alice = member(10_000);      // 여기까지는 가짜 리포지토리가 아무 일도 하지 않고 통과시킨다
        Member bob = member(0);
        String key = newKey();
        given(outboxEventRepository.save(any())).willThrow(new IllegalStateException("outbox 저장 실패"));

        assertThatThrownBy(() -> transferService.transfer(
                alice.userId(), alice.walletId(), key, bob.email(), new BigDecimal("3000")))
                .hasMessageContaining("outbox 저장 실패");

        assertThat(balanceOf(alice)).isEqualByComparingTo("10000");
        assertThat(balanceOf(bob)).isEqualByComparingTo("0");
        assertThat(ledgerTransactionRepository.findByUserIdAndIdempotencyKey(alice.userId(), key)).isEmpty();
        assertThat(reconciliation.findWalletIdsWithBalanceMismatch()).isEmpty();
    }

    // ---------- 헬퍼 ----------

    private BigDecimal balanceOf(Member member) {
        return walletRepository.findById(member.walletId()).orElseThrow().getBalance();
    }

    private record Member(Long userId, String email, Long walletId) {}

    private Member member(int balance) {
        String email = "outbox-" + UUID.randomUUID() + "@zippay.com";
        Long userId = userRepository.save(User.create(new Email(email), "hash")).getId();
        Long walletId = walletRepository.save(Wallet.create(userId, KRW)).getId();
        if (balance > 0) {
            chargeService.charge(userId, walletId, newKey(), BigDecimal.valueOf(balance));
        }
        return new Member(userId, email, walletId);
    }

    private static String newKey() { return UUID.randomUUID().toString(); }
}
