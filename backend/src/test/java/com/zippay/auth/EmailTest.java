package com.zippay.auth;

import com.zippay.auth.domain.Email;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class EmailTest {

    @Test
    void masked_shows_at_most_two_leading_characters_and_hides_length() {
        assertThat(new Email("heejin@gmail.com").masked()).isEqualTo("he***@gmail.com");
        assertThat(new Email("abc@x.com").masked()).isEqualTo("ab***@x.com");
        assertThat(new Email("ab@x.com").masked()).isEqualTo("a***@x.com");   // 짧아도 최소 1자는 가린다
        assertThat(new Email("a@x.com").masked()).isEqualTo("***@x.com");
    }
}
