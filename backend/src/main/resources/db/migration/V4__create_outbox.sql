-- Transactional Outbox: 다른 서비스에 알릴 이벤트를 돈의 이동과 같은 트랜잭션에 저장한다.
-- 원장(ledger_*)은 돈이 움직인 영구 기록이고, 이 테이블은 "밖으로 보낼 것"의 대기열이다.
-- 그래서 원장과 달리 append-only 트리거를 걸지 않는다: 보낸 뒤 published_at을 채우고, 오래된 행은 지울 수 있어야 한다.
CREATE TABLE outbox_events (
    -- 받는 쪽이 중복 수신을 거를 때 쓰는 이벤트 번호
    id              BIGINT        GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    transaction_id  BIGINT        NOT NULL,
    event_type      varchar(30)   NOT NULL,
    -- 보낼 JSON 원문. DB에서 내부를 조회하지 않고 그대로 전달만 하므로 jsonb가 아니라 text로 둔다 (형식만 CHECK로 확인)
    payload         text          NOT NULL,
    created_at      timestamptz   NOT NULL DEFAULT now(),
    -- NULL = 아직 안 보냄. id 순서로 "마지막으로 보낸 id 다음"을 찾지 않는 이유:
    -- id는 INSERT 때 정해지지만 커밋 순서는 다를 수 있어, 늦게 커밋된 작은 id를 영영 건너뛸 수 있다.
    published_at    timestamptz,

    CONSTRAINT fk_outbox_transaction   FOREIGN KEY (transaction_id) REFERENCES ledger_transactions (id),
    -- 거래 1건 = 이벤트 1건
    CONSTRAINT uk_outbox_transaction   UNIQUE (transaction_id),
    CONSTRAINT ck_outbox_event_type    CHECK (event_type IN ('CHARGE_COMPLETED', 'TRANSFER_COMPLETED')),
    CONSTRAINT ck_outbox_payload_json  CHECK (payload IS JSON OBJECT)
);
