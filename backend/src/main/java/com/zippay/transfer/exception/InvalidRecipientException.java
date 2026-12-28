package com.zippay.transfer.exception;

/** 받는 사람 지정이 잘못됨(이메일 형식 오류, 본인에게 송금) → 400 */
public class InvalidRecipientException extends RuntimeException {
    public InvalidRecipientException(String message) {
        super(message);
    }
}
