package com.spring.aichat.domain.chat.helper;

import org.springframework.data.mongodb.repository.MongoRepository;

import java.util.List;
import java.util.Optional;

public interface HelperMessageRepository extends MongoRepository<HelperMessageDocument, String> {

    /** 현재 세션 판정 — 가장 최근 문서(MARKER 포함)의 sessionId. */
    Optional<HelperMessageDocument> findFirstByUserIdOrderByCreatedAtDesc(Long userId);

    List<HelperMessageDocument> findTop60ByUserIdAndSessionIdOrderByCreatedAtDesc(Long userId, String sessionId);
}
