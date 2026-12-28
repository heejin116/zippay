package com.zippay.transfer.exception;

/** 미가입 이메일이거나 해당 통화 지갑이 없음 → 404. 둘 중 어느 쪽인지는 알려 주지 않는다 */
public class RecipientNotFoundException extends RuntimeException {
    public RecipientNotFoundException(String message) {
        super(message);
    }
}
