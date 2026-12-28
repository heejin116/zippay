package com.zippay.auth.domain;

import java.util.Locale;

public record Email(String value) {

    private static final int MAX_LENGTH = 254;

    public Email {
        // 1) null → 예외
        if (value == null) {
            throw new IllegalArgumentException("이메일을 입력해주세요");
        }

        // 2) 정규화: 앞뒤 공백 제거 → 소문자 (재할당)
        value = value.strip().toLowerCase(Locale.ROOT);

        // 3) 길이 검증
        if (value.length() > MAX_LENGTH) {
            throw new IllegalArgumentException("이메일이 너무 길어요");
        }

        // 4) @ 위치 검증
        int at = value.indexOf('@');
        if ( at <= 0
                || at == value.length()-1
                || at != value.lastIndexOf('@') ) {
            throw new IllegalArgumentException("올바르지 않은 이메일 형식입니다.");
        }
    }

    /**
     * 다른 사용자에게 보여 줄 때 쓰는 표기: "heejin@gmail.com" → "he***@gmail.com".
     * 앞 2자까지만 보이고, 아이디가 2자 이하면 최소 1자는 가린다 ("ab" → "a***", "a" → "***").
     * '*'는 항상 3개라 아이디 길이도 드러나지 않는다.
     */
    public String masked() {
        int at = value.indexOf('@');
        return value.substring(0, Math.min(2, at - 1)) + "***" + value.substring(at);
    }
}
