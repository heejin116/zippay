package com.zippay.transfer;

import com.jayway.jsonpath.JsonPath;
import com.zippay.TestcontainersConfiguration;
import com.zippay.ledger.repository.LedgerReconciliationRepository;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.util.UUID;

import static com.zippay.common.security.CookieBearerTokenResolver.ACCESS_TOKEN_COOKIE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 송금 API. ChargeApiTest와 같은 이유로 @Transactional을 걸지 않고, 테스트마다 고유 이메일을 쓴다. */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class TransferApiTest {

    static final String URL = "/api/wallets/{id}/transfers";

    @Autowired MockMvc mockMvc;
    @Autowired LedgerReconciliationRepository reconciliation;
    @Autowired DataSource dataSource;

    // ---------- 정상 ----------

    @Test
    void transfer_moves_money_and_records_both_sides() throws Exception {
        Member alice = member("KRW", 30000);
        Member bob = member("KRW", 5000);

        transfer(alice, key(), bob.email, "10000")
                .andExpect(status().isCreated())
                .andExpect(header().doesNotExist("Idempotent-Replayed"))
                .andExpect(jsonPath("$.transactionId").isNumber())
                .andExpect(jsonPath("$.walletId").value(alice.wallet))
                .andExpect(jsonPath("$.recipientEmail").value(bob.email))
                .andExpect(jsonPath("$.currency").value("KRW"))
                .andExpect(jsonPath("$.amount").value("10000"))
                .andExpect(jsonPath("$.balanceAfter").value("20000"))
                .andExpect(jsonPath("$.createdAt").isNotEmpty());

        assertBalance(alice, "20000");
        assertBalance(bob, "15000");
        entries(alice).andExpect(jsonPath("$.items[0].type").value("TRANSFER"))
                .andExpect(jsonPath("$.items[0].amount").value("-10000"))
                .andExpect(jsonPath("$.items[0].balanceAfter").value("20000"));
        entries(bob).andExpect(jsonPath("$.items[0].type").value("TRANSFER"))
                .andExpect(jsonPath("$.items[0].amount").value("10000"))
                .andExpect(jsonPath("$.items[0].balanceAfter").value("15000"));
        assertReconciled();
    }

    @Test
    void response_shows_only_senders_wallet_even_when_sender_id_is_higher() throws Exception {
        // 받는 지갑 id가 더 작은 경우에도 보낸 사람 분개를 골라야 한다 (상대 잔액 노출 방지)
        Member bob = member("USD", 700);
        Member alice = member("USD", 100);

        transfer(alice, key(), bob.email, "12.5")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.walletId").value(alice.wallet))
                .andExpect(jsonPath("$.amount").value("12.50"))
                .andExpect(jsonPath("$.balanceAfter").value("87.50"))
                .andExpect(content().string(not(containsString("712.50"))));
        assertBalance(bob, "712.50");
    }

    @Test
    void history_shows_masked_counterparty_on_both_sides_and_none_for_charge() throws Exception {
        Member alice = member("KRW", 30000);
        Member bob = member("KRW", 0);
        Member carol = memberWithEmail("carol-" + UUID.randomUUID() + "@zippay.com", "KRW");
        transfer(alice, key(), bob.email, "1000").andExpect(status().isCreated());
        transfer(alice, key(), carol.email, "2000").andExpect(status().isCreated());

        entries(alice)   // 최신순: carol에게, bob에게, 충전
                .andExpect(jsonPath("$.items.length()").value(3))
                .andExpect(jsonPath("$.items[0].counterparty").value("ca***@zippay.com"))
                .andExpect(jsonPath("$.items[1].counterparty").value("tr***@zippay.com"))
                .andExpect(jsonPath("$.items[2].type").value("CHARGE"))
                .andExpect(jsonPath("$.items[2].counterparty").isEmpty())
                .andExpect(content().string(not(containsString(bob.email))))      // 전체 이메일은 어디에도 없다
                .andExpect(content().string(not(containsString(carol.email))));
        entries(carol)
                .andExpect(jsonPath("$.items[0].counterparty").value("tr***@zippay.com"))
                .andExpect(content().string(not(containsString(alice.email))));
    }

    @Test
    void entire_balance_can_be_sent() throws Exception {
        Member alice = member("KRW", 1000);
        Member bob = member("KRW", 0);

        transfer(alice, key(), bob.email, "1000").andExpect(status().isCreated())
                .andExpect(jsonPath("$.balanceAfter").value("0"));
        assertBalance(bob, "1000");
    }

    // ---------- 롤백 ----------

    @Test
    void deposit_failure_rolls_back_the_withdrawal_already_applied() throws Exception {
        // 차감(A) → 입금(B) 순서로 적용되고 B가 보유 한도(200만)에 걸린다 = 차감이 끝난 뒤의 실패
        Member alice = member("KRW", 10000);
        Member bob = member("KRW", 1000000, 1000000);
        String key = key();

        transfer(alice, key, bob.email, "1")
                .andExpect(status().is(422))
                .andExpect(jsonPath("$.code").value("RECIPIENT_CANNOT_RECEIVE"))
                .andExpect(jsonPath("$.message").value(not(containsString("한도"))));   // 상대 잔액 단서 비노출

        assertBalance(alice, "10000");       // 먼저 차감한 돈까지 원래대로
        assertBalance(bob, "2000000");
        entries(alice).andExpect(jsonPath("$.items.length()").value(1));   // 충전 1건뿐, 송금 기록 0건
        entries(bob).andExpect(jsonPath("$.items.length()").value(2));
        assertReconciled();

        // 실패는 키를 남기지 않는다 → 받을 수 있게 된 뒤 같은 키로 재시도하면 새로 실행된다
        transfer(bob, key(), alice.email, "1000").andExpect(status().isCreated());
        transfer(alice, key, bob.email, "1")
                .andExpect(status().isCreated())
                .andExpect(header().doesNotExist("Idempotent-Replayed"));
        assertBalance(alice, "10999");
        assertBalance(bob, "1999001");
        assertReconciled();
    }

    @Test
    void insufficient_balance_returns_422_and_changes_nothing() throws Exception {
        Member alice = member("KRW", 1000);
        Member bob = member("KRW", 0);

        transfer(alice, key(), bob.email, "1001")
                .andExpect(status().is(422))
                .andExpect(jsonPath("$.code").value("INSUFFICIENT_BALANCE"));
        assertBalance(alice, "1000");
        assertBalance(bob, "0");
        assertReconciled();
    }

    // ---------- 락 대기 제한 ----------

    @Test
    @Timeout(value = 20, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)   // 제한이 사라지면 영원히 기다리므로 테스트를 끊는다
    void gives_up_when_wallet_lock_is_held_too_long_and_same_key_works_later() throws Exception {
        Member alice = member("KRW", 10000);
        Member bob = member("KRW", 0);
        String key = key();

        // 별도 커넥션이 bob의 지갑 행을 잠그고 놓지 않는다 = 멈춘 작업이 락을 쥔 상황
        try (Connection holder = dataSource.getConnection()) {
            holder.setAutoCommit(false);
            try (PreparedStatement lock = holder.prepareStatement("select id from wallets where id = ? for update")) {
                lock.setLong(1, bob.wallet);
                lock.executeQuery();

                transfer(alice, key, bob.email, "3000")
                        .andExpect(status().isServiceUnavailable())
                        .andExpect(header().string("Retry-After", "1"))
                        .andExpect(jsonPath("$.code").value("WALLET_BUSY"));
                assertBalance(alice, "10000");      // 락과 무관한 조회는 바로 된다
            } finally {
                holder.rollback();
            }
        }

        transfer(alice, key, bob.email, "3000")
                .andExpect(status().isCreated())
                .andExpect(header().doesNotExist("Idempotent-Replayed"));   // 앞 요청은 아무것도 남기지 않았다
        assertBalance(alice, "7000");
        assertBalance(bob, "3000");
        assertReconciled();
    }

    // ---------- 멱등성 ----------

    @Test
    void retry_after_lost_response_returns_original_result_and_moves_money_once() throws Exception {
        Member alice = member("KRW", 30000);
        Member bob = member("KRW", 0);
        String key = key();
        String first = transfer(alice, key, bob.email, "10000")
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        transfer(alice, key(), bob.email, "5000").andExpect(status().isCreated());   // 그 사이 다른 송금

        // 표기만 다른 같은 요청 (키·이메일 대소문자, 금액 소수점)
        String second = transfer(alice, key.toUpperCase(), bob.email.toUpperCase(), "10000.00")
                .andExpect(status().isCreated())
                .andExpect(header().string("Idempotent-Replayed", "true"))
                .andReturn().getResponse().getContentAsString();

        assertThat(second).isEqualTo(first);     // balanceAfter도 그 거래 시점(20000) 그대로
        assertBalance(alice, "15000");
        assertBalance(bob, "15000");
    }

    @Test
    void same_key_with_different_amount_or_recipient_returns_422() throws Exception {
        Member alice = member("KRW", 30000);
        Member bob = member("KRW", 0);
        Member carol = member("KRW", 0);
        String key = key();
        transfer(alice, key, bob.email, "10000").andExpect(status().isCreated());

        transfer(alice, key, bob.email, "20000")
                .andExpect(status().is(422)).andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_REUSED"));
        transfer(alice, key, carol.email, "10000")
                .andExpect(status().is(422)).andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_REUSED"));
        assertBalance(alice, "20000");
        assertBalance(carol, "0");
    }

    @Test
    void key_used_for_charge_cannot_be_reused_for_transfer() throws Exception {
        Member alice = member("KRW", 0);
        Member bob = member("KRW", 0);
        String key = key();
        charge(alice, key, 10000);

        transfer(alice, key, bob.email, "10000")
                .andExpect(status().is(422)).andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_REUSED"));
        assertBalance(alice, "10000");
    }

    @Test
    void missing_idempotency_key_returns_400() throws Exception {
        Member alice = member("KRW", 0);
        mockMvc.perform(post(URL, alice.wallet).cookie(alice.cookie)
                        .contentType(MediaType.APPLICATION_JSON).content(body("bob@zippay.com", "1000")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_REQUIRED"));
    }

    // ---------- 받는 사람 ----------

    @Test
    void unknown_user_and_missing_currency_wallet_are_indistinguishable() throws Exception {
        Member alice = member("KRW", 1000);
        Member usdOnly = member("USD", 0);

        String unknown = transfer(alice, key(), "nobody-" + UUID.randomUUID() + "@zippay.com", "1000")
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("RECIPIENT_NOT_FOUND"))
                .andReturn().getResponse().getContentAsString();
        String noWallet = transfer(alice, key(), usdOnly.email, "1000")
                .andExpect(status().isNotFound())
                .andReturn().getResponse().getContentAsString();

        assertThat(noWallet).isEqualTo(unknown);
        assertBalance(alice, "1000");
    }

    @Test
    void transfer_to_self_returns_400() throws Exception {
        Member alice = member("KRW", 1000);
        transfer(alice, key(), alice.email, "1000")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_RECIPIENT"));
        assertBalance(alice, "1000");
    }

    // ---------- 입력·권한 ----------

    @Test
    void invalid_input_returns_400() throws Exception {
        Member alice = member("KRW", 1000);
        Member bob = member("KRW", 0);

        for (String amount : new String[]{"0", "-1", "0.5", "1e10000000"}) {
            transfer(alice, key(), bob.email, amount)
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_AMOUNT"));
        }
        transfer(alice, key(), "not-an-email", "1000")
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_INPUT"));
        send(alice, key(), "{\"amount\":\"1000\"}")
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_INPUT"));
        send(alice, key(), "{\"recipientEmail\":\"" + bob.email + "\"}")
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_INPUT"));
        assertBalance(alice, "1000");
    }

    @Test
    void sending_from_other_users_wallet_returns_404() throws Exception {
        Member alice = member("KRW", 1000);
        Member mallory = member("KRW", 0);

        mockMvc.perform(post(URL, alice.wallet).cookie(mallory.cookie)
                        .header("Idempotency-Key", key())
                        .contentType(MediaType.APPLICATION_JSON).content(body(mallory.email, "1000")))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("WALLET_NOT_FOUND"));
        assertBalance(alice, "1000");
    }

    @Test
    void transfer_requires_authentication() throws Exception {
        mockMvc.perform(post(URL, 1)
                        .header("Idempotency-Key", key())
                        .contentType(MediaType.APPLICATION_JSON).content(body("bob@zippay.com", "1000")))
                .andExpect(status().isUnauthorized());
    }

    // ---------- 헬퍼 ----------

    private record Member(String email, Cookie cookie, long wallet) {}

    /** 가입·로그인 → 지갑 개설 → 금액이 0보다 크면 차례로 충전 (1회 충전 한도 때문에 나눠서 받는다) */
    private Member member(String currency, int... charges) throws Exception {
        return memberWithEmail("transfer-" + UUID.randomUUID() + "@zippay.com", currency, charges);
    }

    private Member memberWithEmail(String email, String currency, int... charges) throws Exception {
        String credentials = "{\"email\":\"" + email + "\",\"password\":\"password123!\"}";
        mockMvc.perform(post("/api/auth/signup").contentType(MediaType.APPLICATION_JSON).content(credentials))
                .andExpect(status().isCreated());
        Cookie cookie = mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON).content(credentials))
                .andExpect(status().isNoContent())
                .andReturn().getResponse().getCookie(ACCESS_TOKEN_COOKIE);
        String wallet = mockMvc.perform(post("/api/wallets").cookie(cookie)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"currency\":\"" + currency + "\"}"))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        Member member = new Member(email, cookie, ((Number) JsonPath.read(wallet, "$.id")).longValue());
        for (int amount : charges) {
            if (amount > 0) charge(member, key(), amount);
        }
        return member;
    }

    private void charge(Member member, String key, int amount) throws Exception {
        mockMvc.perform(post("/api/wallets/{id}/charges", member.wallet).cookie(member.cookie)
                        .header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"amount\":" + amount + "}"))
                .andExpect(status().isCreated());
    }

    private ResultActions transfer(Member from, String key, String recipientEmail, String amount) throws Exception {
        return send(from, key, body(recipientEmail, amount));
    }

    private ResultActions send(Member from, String key, String body) throws Exception {
        return mockMvc.perform(post(URL, from.wallet).cookie(from.cookie)
                .header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private static String body(String recipientEmail, String amount) {
        return "{\"recipientEmail\":\"" + recipientEmail + "\",\"amount\":\"" + amount + "\"}";
    }

    private ResultActions entries(Member member) throws Exception {
        return mockMvc.perform(get("/api/wallets/{id}/entries", member.wallet).cookie(member.cookie))
                .andExpect(status().isOk());
    }

    private void assertBalance(Member member, String expected) throws Exception {
        mockMvc.perform(get("/api/wallets/{id}", member.wallet).cookie(member.cookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.balance").value(expected));
    }

    private void assertReconciled() {
        assertThat(reconciliation.findUnbalancedTransactionIds()).isEmpty();
        assertThat(reconciliation.findWalletIdsWithBalanceMismatch()).isEmpty();
        assertThat(reconciliation.findCurrenciesWithTotalMismatch()).isEmpty();
    }

    private static String key() { return UUID.randomUUID().toString(); }
}
