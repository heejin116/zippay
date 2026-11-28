package com.zippay.ledger;

import com.jayway.jsonpath.JsonPath;
import com.zippay.TestcontainersConfiguration;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;
import java.util.UUID;

import static com.zippay.common.security.CookieBearerTokenResolver.ACCESS_TOKEN_COOKIE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 지갑 거래내역 API. 데이터는 충전 API로 만든다 — 원장을 직접 INSERT하지 않고 실제 쓰기 경로를 거친 데이터만 본다.
 * ChargeApiTest와 같은 이유로 @Transactional 없이 고유 이메일로 데이터를 분리한다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class WalletEntryApiTest {

    @Autowired MockMvc mockMvc;

    @Test
    void new_wallet_has_empty_history() throws Exception {
        Cookie alice = signupAndLogin();
        long wallet = openWallet(alice, "KRW");

        mockMvc.perform(get("/api/wallets/{id}/entries", wallet).cookie(alice))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items").isEmpty())
                .andExpect(jsonPath("$.nextCursor").doesNotExist());
    }

    @Test
    void charge_appears_in_history_right_after_charging() throws Exception {
        Cookie alice = signupAndLogin();
        long wallet = openWallet(alice, "KRW");
        String chargeBody = charge(alice, wallet, "10000");
        long txId = ((Number) JsonPath.read(chargeBody, "$.transactionId")).longValue();

        mockMvc.perform(get("/api/wallets/{id}/entries", wallet).cookie(alice))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].entryId").isNumber())
                .andExpect(jsonPath("$.items[0].transactionId").value(txId))
                .andExpect(jsonPath("$.items[0].type").value("CHARGE"))
                .andExpect(jsonPath("$.items[0].currency").value("KRW"))
                .andExpect(jsonPath("$.items[0].amount").value("10000"))
                .andExpect(jsonPath("$.items[0].balanceAfter").value("10000"))
                .andExpect(jsonPath("$.items[0].createdAt").isNotEmpty());
    }

    @Test
    void history_is_newest_first_with_balance_after_per_entry() throws Exception {
        Cookie alice = signupAndLogin();
        long wallet = openWallet(alice, "USD");
        charge(alice, wallet, "10");
        charge(alice, wallet, "2.5");
        charge(alice, wallet, "0.01");

        String body = history(alice, wallet, null, null);
        assertThat(field(body, "amount")).containsExactly("0.01", "2.50", "10.00");
        assertThat(field(body, "balanceAfter")).containsExactly("12.51", "12.50", "10.00");
    }

    @Test
    void cursor_pagination_walks_all_entries_without_gaps_or_duplicates() throws Exception {
        Cookie alice = signupAndLogin();
        long wallet = openWallet(alice, "KRW");
        for (int i = 1; i <= 5; i++) {
            charge(alice, wallet, String.valueOf(i * 100));
        }

        String page1 = history(alice, wallet, null, 2);
        assertThat(field(page1, "amount")).containsExactly("500", "400");
        long cursor1 = ((Number) JsonPath.read(page1, "$.nextCursor")).longValue();

        String page2 = history(alice, wallet, cursor1, 2);
        assertThat(field(page2, "amount")).containsExactly("300", "200");
        long cursor2 = ((Number) JsonPath.read(page2, "$.nextCursor")).longValue();

        // 마지막 페이지: 남은 1건, nextCursor 없음
        String page3 = history(alice, wallet, cursor2, 2);
        assertThat(field(page3, "amount")).containsExactly("100");
        assertThat((Object) JsonPath.read(page3, "$.nextCursor")).isNull();
    }

    @Test
    void exact_page_size_has_no_next_cursor() throws Exception {
        Cookie alice = signupAndLogin();
        long wallet = openWallet(alice, "KRW");
        charge(alice, wallet, "100");
        charge(alice, wallet, "200");

        mockMvc.perform(get("/api/wallets/{id}/entries", wallet).cookie(alice).param("size", "2"))
                .andExpect(jsonPath("$.items.length()").value(2))
                .andExpect(jsonPath("$.nextCursor").doesNotExist());
    }

    @Test
    void history_shows_only_entries_of_that_wallet() throws Exception {
        Cookie alice = signupAndLogin();
        long krw = openWallet(alice, "KRW");
        long usd = openWallet(alice, "USD");
        charge(alice, krw, "10000");
        charge(alice, usd, "5");

        String body = mockMvc.perform(get("/api/wallets/{id}/entries", usd).cookie(alice))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        List<String> currencies = JsonPath.read(body, "$.items[*].currency");
        assertThat(currencies).containsExactly("USD");
    }

    // ---------- 권한·입력 ----------

    @Test
    void other_users_wallet_history_returns_404() throws Exception {
        Cookie alice = signupAndLogin();
        Cookie bob = signupAndLogin();
        long aliceWallet = openWallet(alice, "KRW");
        charge(alice, aliceWallet, "10000");

        mockMvc.perform(get("/api/wallets/{id}/entries", aliceWallet).cookie(bob))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("WALLET_NOT_FOUND"));
    }

    @Test
    void history_requires_authentication() throws Exception {
        mockMvc.perform(get("/api/wallets/{id}/entries", 1))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void invalid_paging_parameters_return_400() throws Exception {
        Cookie alice = signupAndLogin();
        long wallet = openWallet(alice, "KRW");

        for (String[] p : List.of(new String[]{"size", "0"}, new String[]{"size", "101"},
                new String[]{"before", "0"}, new String[]{"size", "abc"})) {
            mockMvc.perform(get("/api/wallets/{id}/entries", wallet).cookie(alice).param(p[0], p[1]))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("INVALID_INPUT"));
        }
    }

    // ---------- 헬퍼 ----------

    private String history(Cookie cookie, long walletId, Long before, Integer size) throws Exception {
        var request = get("/api/wallets/{id}/entries", walletId).cookie(cookie);
        if (before != null) request.param("before", String.valueOf(before));
        if (size != null) request.param("size", String.valueOf(size));
        return mockMvc.perform(request)
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
    }

    private static List<String> field(String body, String name) {
        return JsonPath.read(body, "$.items[*]." + name);
    }

    private String charge(Cookie cookie, long walletId, String amount) throws Exception {
        return mockMvc.perform(post("/api/wallets/{id}/charges", walletId).cookie(cookie)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"amount\":\"" + amount + "\"}"))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
    }

    private long openWallet(Cookie cookie, String currency) throws Exception {
        String body = mockMvc.perform(post("/api/wallets").cookie(cookie)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"currency\":\"" + currency + "\"}"))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return ((Number) JsonPath.read(body, "$.id")).longValue();
    }

    private Cookie signupAndLogin() throws Exception {
        String email = "entries-" + UUID.randomUUID() + "@zippay.com";
        String body = "{\"email\":\"" + email + "\",\"password\":\"password123!\"}";
        mockMvc.perform(post("/api/auth/signup").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isCreated());
        return mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isNoContent())
                .andReturn().getResponse().getCookie(ACCESS_TOKEN_COOKIE);
    }
}
