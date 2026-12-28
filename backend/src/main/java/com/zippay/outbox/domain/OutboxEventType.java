package com.zippay.outbox.domain;

/** 값 목록은 V4의 ck_outbox_event_type과 같이 바꾼다. */
public enum OutboxEventType {
    CHARGE_COMPLETED,
    TRANSFER_COMPLETED
}
