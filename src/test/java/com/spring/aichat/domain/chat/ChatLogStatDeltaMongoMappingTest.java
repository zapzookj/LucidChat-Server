package com.spring.aichat.domain.chat;

import org.bson.Document;
import org.junit.jupiter.api.Test;
import org.springframework.data.mongodb.core.convert.MappingMongoConverter;
import org.springframework.data.mongodb.core.convert.MongoCustomConversions;
import org.springframework.data.mongodb.core.convert.NoOpDbRefResolver;
import org.springframework.data.mongodb.core.mapping.MongoMappingContext;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * [docs/70 M-15] 턴별 관계 변화가 MongoDB 문서로 쓰이고 다시 읽히는지 — DB 없이 변환기만으로 확인한다.
 * (레코드 + Map 조합이 변환기에서 깨지면 컴파일·단위 테스트가 다 통과한 채 저장만 실패한다.)
 */
class ChatLogStatDeltaMongoMappingTest {

    private static MappingMongoConverter converter() {
        // 운영 설정과 같이 날짜 등 기본 변환을 등록한다(없으면 LocalDateTime을 문서로 풀려다 실패한다).
        MongoCustomConversions conversions = new MongoCustomConversions(List.of());
        MongoMappingContext ctx = new MongoMappingContext();
        ctx.setSimpleTypeHolder(conversions.getSimpleTypeHolder());
        MappingMongoConverter c = new MappingMongoConverter(NoOpDbRefResolver.INSTANCE, ctx);
        c.setCustomConversions(conversions);
        c.afterPropertiesSet();
        return c;
    }

    @Test
    void 변화_기록이_문서로_쓰이고_그대로_읽힌다() {
        MappingMongoConverter c = converter();
        ChatLogDocument doc = ChatLogDocument.assistant(11L, "{}", "안녕", null);
        doc.attachStatDeltas(List.of(
            new TurnStatDelta(7L, "아이리", Map.of("affection", 4)),
            new TurnStatDelta(null, null, Map.of("trust", -1))));

        Document bson = new Document();
        c.write(doc, bson);

        List<?> stored = (List<?>) bson.get("statDeltas");
        assertEquals(2, stored.size());
        Document first = (Document) stored.get(0);
        assertEquals(7L, first.get("characterId"));
        assertEquals("아이리", first.get("characterName"));
        assertEquals(4, ((Document) first.get("changes")).get("affection"));

        ChatLogDocument back = c.read(ChatLogDocument.class, bson);
        assertEquals(doc.getStatDeltas(), back.getStatDeltas());
    }

    @Test
    void 칸이_없는_옛_문서는_null로_읽힌다() {
        MappingMongoConverter c = converter();
        Document old = new Document("roomId", 11L).append("role", "ASSISTANT").append("cleanContent", "안녕");

        ChatLogDocument back = c.read(ChatLogDocument.class, old);

        assertNull(back.getStatDeltas());
        assertEquals("안녕", back.getCleanContent());
    }

    @Test
    void 변화가_없으면_칸을_쓰지_않는다() {
        MappingMongoConverter c = converter();
        ChatLogDocument doc = ChatLogDocument.assistant(11L, "{}", "안녕", null);
        doc.attachStatDeltas(null);

        Document bson = new Document();
        c.write(doc, bson);

        assertFalse(bson.containsKey("statDeltas"));
    }
}
