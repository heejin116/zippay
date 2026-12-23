package com.zippay.transfer.dto;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

import java.math.BigDecimal;

/**
 * 통화는 받지 않는다 — 보내는 지갑의 통화로 정해지고, 받는 지갑은 (이메일, 그 통화)로 찾는다.
 * 받는 지갑 id를 직접 받지 않는 이유: 사용자가 상대의 내부 id를 알 필요가 없게 하기 위해서.
 */
public record TransferRequest(
        @NotBlank(message = "받는 사람 이메일은 필수입니다.")
        @Email(message = "올바른 이메일 형식이 아닙니다.")
        String recipientEmail,

        @NotNull(message = "송금 금액은 필수입니다.")
        BigDecimal amount) {
}
