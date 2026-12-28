package com.zippay.outbox.domain;

import jakarta.persistence.*;

import java.time.Instant;
import java.util.Objects;

/** 밖으로 보낼 이벤트 1건. 저장은 OutboxService.record()로만 한다. */
@Entity
@Table(name = "outbox_events")
public class OutboxEvent {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "transaction_id", nullable = false, updatable = false)
    private Long transactionId;

    @Enumerated(EnumType.STRING)
    @Column(name = "event_type", nullable = false, length = 30, updatable = false)
    private OutboxEventType eventType;

    @Column(nullable = false, updatable = false)
    private String payload;

    @Column(name = "created_at", insertable = false, updatable = false)
    private Instant createdAt;

    // NULL = 아직 안 보냄. 전송 기능(Kafka)을 만들 때 갱신 메서드를 추가한다
    @Column(name = "published_at", insertable = false, updatable = false)
    private Instant publishedAt;

    protected OutboxEvent() {}

    public static OutboxEvent create(Long transactionId, OutboxEventType eventType, String payload) {
        OutboxEvent event = new OutboxEvent();
        event.transactionId = Objects.requireNonNull(transactionId, "transactionId");
        event.eventType = Objects.requireNonNull(eventType, "eventType");
        event.payload = Objects.requireNonNull(payload, "payload");
        return event;
    }

    public Long getId() { return id; }
    public Long getTransactionId() { return transactionId; }
    public OutboxEventType getEventType() { return eventType; }
    public String getPayload() { return payload; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getPublishedAt() { return publishedAt; }
}
