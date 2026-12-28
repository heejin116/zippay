package com.zippay.outbox;

import com.jayway.jsonpath.JsonPath;
import com.zippay.TestcontainersConfiguration;
import com.zippay.auth.domain.Email;
import com.zippay.auth.domain.User;
import com.zippay.auth.repository.UserRepository;
import com.zippay.charge.service.ChargeService;
import com.zippay.outbox.domain.OutboxEvent;
import com.zippay.outbox.domain.OutboxEventType;
import com.zippay.outbox.repository.OutboxEventRepository;
import com.zippay.outbox.service.OutboxService;
import com.zippay.transfer.service.TransferService;
import com.zippay.wallet.domain.Wallet;
import com.zippay.wallet.exception.InsufficientBalanceException;
import com.zippay.wallet.repository.WalletRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.transaction.IllegalTransactionStateException;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.zippay.common.money.Currency.KRW;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 거래가 성공하면 이벤트가 정확히 1건, 실패·재시도면 늘지 않는지 실제 커밋으로 확인한다. */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class OutboxRecordingTest {

    @Autowired TransferService transferService;
    @Autowired ChargeService chargeService;
    @Autowired OutboxService outboxService;
    @Autowired OutboxEventRepository outboxEventRepository;
    @Autowired UserRepository userRepository;
    @Autowired WalletRepository walletRepository;

    @Test
    void transfer_records_one_event_without_personal_data() {
        Member alice = member(10_000);
        Member bob = member(0);

        Long txId = transferService.transfer(alice.userId(), alice.walletId(), newKey(), bob.email(), new BigDecimal("3000"))
                .response().transactionId();

        OutboxEvent event = onlyEventOf(txId);
        assertThat(event.getEventType()).isEqualTo(OutboxEventType.TRANSFER_COMPLETED);
        assertThat(event.getCreatedAt()).isNotNull();
        assertThat(event.getPublishedAt()).isNull();                 // 아직 안 보냄
        Map<String, Object> payload = JsonPath.read(event.getPayload(), "$");
        // 키 목록을 통째로 비교한다 → 누가 이메일·잔액을 추가하면 여기서 걸린다
        assertThat(payload).containsOnlyKeys("transactionId", "currency", "amount", "fromWalletId", "toWalletId");
        assertThat(payload).containsEntry("currency", "KRW").containsEntry("amount", "3000");
        assertThat(asLong(payload.get("transactionId"))).isEqualTo(txId);
        assertThat(asLong(payload.get("fromWalletId"))).isEqualTo(alice.walletId());
        assertThat(asLong(payload.get("toWalletId"))).isEqualTo(bob.walletId());
    }

    @Test
    void charge_records_event_with_no_source_wallet() {
        Member alice = member(0);

        Long txId = chargeService.charge(alice.userId(), alice.walletId(), newKey(), new BigDecimal("5000"))
                .response().transactionId();

        OutboxEvent event = onlyEventOf(txId);
        assertThat(event.getEventType()).isEqualTo(OutboxEventType.CHARGE_COMPLETED);
        Map<String, Object> payload = JsonPath.read(event.getPayload(), "$");
        assertThat(payload).containsEntry("amount", "5000").containsEntry("fromWalletId", null);
        assertThat(asLong(payload.get("toWalletId"))).isEqualTo(alice.walletId());
    }

    @Test
    void failed_transfer_and_retry_add_no_event() {
        Member alice = member(1_000);
        Member bob = member(0);
        String key = newKey();
        transferService.transfer(alice.userId(), alice.walletId(), key, bob.email(), new BigDecimal("400"));
        long before = outboxEventRepository.count();

        transferService.transfer(alice.userId(), alice.walletId(), key, bob.email(), new BigDecimal("400"));   // 재시도
        assertThatThrownBy(() -> transferService.transfer(
                alice.userId(), alice.walletId(), newKey(), bob.email(), new BigDecimal("601")))
                .isInstanceOf(InsufficientBalanceException.class);

        assertThat(outboxEventRepository.count()).isEqualTo(before);
    }

    @Test
    void recording_outside_a_transaction_is_rejected() {
        assertThatThrownBy(() -> outboxService.record(1L, OutboxEventType.TRANSFER_COMPLETED, Map.of()))
                .isInstanceOf(IllegalTransactionStateException.class);
    }

    // ---------- 헬퍼 ----------

    private OutboxEvent onlyEventOf(Long transactionId) {
        List<OutboxEvent> events = outboxEventRepository.findAll().stream()
                .filter(e -> e.getTransactionId().equals(transactionId))
                .toList();
        assertThat(events).hasSize(1);
        return events.get(0);
    }

    private static long asLong(Object jsonNumber) { return ((Number) jsonNumber).longValue(); }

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
