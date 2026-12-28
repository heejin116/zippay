package com.zippay.outbox.service;

import com.zippay.outbox.domain.OutboxEvent;
import com.zippay.outbox.domain.OutboxEventType;
import com.zippay.outbox.repository.OutboxEventRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/** 이벤트를 outbox에 저장한다. 밖으로 보내는 일은 하지 않는다 (Kafka 연결은 확장 단계). */
@Service
public class OutboxService {

    // Spring이 관리하는 JsonMapper를 쓰지 않는다: API 응답 설정을 바꿨을 때 이벤트 형식까지 같이 바뀌면 받는 쪽이 깨진다
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final OutboxEventRepository outboxEventRepository;

    public OutboxService(OutboxEventRepository outboxEventRepository) {
        this.outboxEventRepository = outboxEventRepository;
    }

    /**
     * MANDATORY: 이미 열린 트랜잭션에 참여하고, 없으면 예외를 던진다.
     * 기본값(REQUIRED)이면 트랜잭션 밖에서 불러도 새 트랜잭션을 열어 조용히 성공한다
     * → "돈은 커밋됐는데 이벤트는 저장 실패"가 가능해진다. 그런 호출을 처음 실행할 때 바로 드러나게 한다.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void record(Long transactionId, OutboxEventType eventType, Object payload) {
        outboxEventRepository.save(OutboxEvent.create(transactionId, eventType, JSON.writeValueAsString(payload)));
    }
}
