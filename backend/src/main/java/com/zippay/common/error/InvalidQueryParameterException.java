package com.zippay.common.error;

/** 쿼리 파라미터 값이 허용 범위를 벗어남 (예: size=0, before=-1) → 400 INVALID_INPUT */
public class InvalidQueryParameterException extends RuntimeException {
    public InvalidQueryParameterException(String message) {
        super(message);
    }
}
