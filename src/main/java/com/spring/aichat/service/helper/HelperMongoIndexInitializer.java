package com.spring.aichat.service.helper;

import com.spring.aichat.domain.chat.helper.HelperMessageDocument;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.bson.Document;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.index.Index;
import org.springframework.data.mongodb.core.index.IndexInfo;
import org.springframework.data.mongodb.core.index.IndexOperations;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;

/**
 * helper_messages 인덱스 명시 생성 — docs/69 §4-2 ⚠.
 *
 * <p>운영은 {@code spring.data.mongodb.auto-index-creation: false}(application-prod.yml:20)라
 * 어노테이션 인덱스가 생기지 않는다. TTL이 없으면 대화 기록이 영구 보존되어 처리방침(30일, D-8)과 어긋난다.
 * 그래서 기동 시 직접 만들고, 실제로 존재하는지 다시 읽어 로그에 남긴다(같은 함정: EndingResultRepository 주석).
 *
 * <p>실패해도 부팅은 막지 않는다(도우미는 부가 기능) — 대신 ERROR 로그가 남는다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class HelperMongoIndexInitializer {

    static final String TTL_INDEX = "helper_ttl_createdAt";
    static final String USER_INDEX = "helper_user_session_createdAt";
    static final Duration RETENTION = Duration.ofDays(30);

    private final MongoTemplate mongoTemplate;

    @EventListener(ApplicationReadyEvent.class)
    public void ensureIndexes() {
        try {
            IndexOperations ops = mongoTemplate.indexOps(HelperMessageDocument.COLLECTION);
            ops.ensureIndex(new Index().on("createdAt", Sort.Direction.ASC).expire(RETENTION).named(TTL_INDEX));
            ops.ensureIndex(new Index().on("userId", Sort.Direction.ASC).on("sessionId", Sort.Direction.ASC)
                .on("createdAt", Sort.Direction.DESC).named(USER_INDEX));

            List<IndexInfo> infos = ops.getIndexInfo();
            IndexInfo ttl = infos.stream().filter(i -> TTL_INDEX.equals(i.getName())).findFirst().orElse(null);
            if (ttl != null && ttl.getExpireAfter().isPresent()) {
                log.info("🧭 [HELPER] TTL 인덱스 확인 | {}.{} expireAfter={}s", HelperMessageDocument.COLLECTION,
                    TTL_INDEX, ttl.getExpireAfter().get().toSeconds());
            } else {
                log.error("🧭 [HELPER] TTL 인덱스가 없다 — 대화 기록이 만료되지 않는다 | indexes={}",
                    infos.stream().map(IndexInfo::getName).toList());
            }
        } catch (Exception e) {
            log.error("🧭 [HELPER] 인덱스 생성 실패 — TTL 미적용 가능. 수동 확인 필요: db.{}.getIndexes()",
                HelperMessageDocument.COLLECTION, e);
        }
    }

    /** 테스트·진단용: 현재 인덱스 정의 원문. */
    List<Document> rawIndexes() {
        return mongoTemplate.getCollection(HelperMessageDocument.COLLECTION).listIndexes().into(new java.util.ArrayList<>());
    }
}
