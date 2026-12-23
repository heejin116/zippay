package com.zippay.transfer.exception;

/** 받는 지갑의 보유 한도 초과 → 422. 받는 사람의 잔액을 짐작할 단서라 보내는 사람에게 이유를 밝히지 않는다 */
public class RecipientCannotReceiveException extends RuntimeException {
    public RecipientCannotReceiveException(String message, Throwable cause) {
        super(message, cause);
    }
}
