package com.spring.aichat.domain.chat;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** [docs/70 M-15] 턴별 관계 수치 변화 — 실제로 달라진 값만, 시크릿 축은 조회에서 뺀다. */
class TurnStatDeltaTest {

    private static int[] stats(int... v) { return v; }

    @Test
    void 달라진_항목만_KEYS_순서로_담는다() {
        TurnStatDelta d = TurnStatDelta.between(7L, "아이리",
            stats(10, 20, 0, 5, 30, 0, 0, 0),
            stats(12, 24, 0, 5, 29, 0, 3, 0));

        assertNotNull(d);
        assertEquals(7L, d.characterId());
        assertEquals("아이리", d.characterName());
        assertEquals(List.of("intimacy", "affection", "trust", "corruption"), new ArrayList<>(d.changes().keySet()));
        assertEquals(Map.of("intimacy", 2, "affection", 4, "trust", -1, "corruption", 3), d.changes());
    }

    @Test
    void 달라진_것이_없으면_null() {
        assertNull(TurnStatDelta.between(null, null, stats(1, 2, 3, 4, 5, 6, 7, 8), stats(1, 2, 3, 4, 5, 6, 7, 8)));
        assertNull(TurnStatDelta.between(null, null, null, stats(1, 2, 3, 4, 5, 6, 7, 8)));
    }

    @Test
    void 상한에_걸려_실제로는_안_오른_값은_남지_않는다() {
        // 모델이 +5를 요구했어도 적용 뒤 수치가 그대로면(상한) 변화가 아니다 — between은 적용 전후만 본다.
        assertNull(TurnStatDelta.between(null, null, stats(100, 0, 0, 0, 0, 0, 0, 0), stats(100, 0, 0, 0, 0, 0, 0, 0)));
    }

    @Test
    void 같은_인물이_두_번_들어오면_한_줄로_합친다() {
        List<TurnStatDelta> sink = new ArrayList<>();
        TurnStatDelta.addMerged(sink, new TurnStatDelta(7L, "아이리", Map.of("affection", 3, "trust", 1)));
        TurnStatDelta.addMerged(sink, new TurnStatDelta(8L, "연화", Map.of("affection", 1)));
        TurnStatDelta.addMerged(sink, new TurnStatDelta(7L, "아이리", Map.of("affection", 2, "trust", -1)));
        TurnStatDelta.addMerged(sink, null);

        assertEquals(2, sink.size());
        assertEquals(Map.of("affection", 5), sink.get(0).changes());
        assertEquals("연화", sink.get(1).characterName());

        // 합쳐서 전부 0이 되면 그 인물의 줄이 사라진다
        TurnStatDelta.addMerged(sink, new TurnStatDelta(8L, "연화", Map.of("affection", -1)));
        assertEquals(1, sink.size());
    }

    @Test
    void 조회용_사본은_시크릿_축을_뺀다() {
        TurnStatDelta mixed = TurnStatDelta.between(null, null,
            stats(0, 0, 0, 0, 0, 0, 0, 0), stats(0, 3, 0, 0, 0, 2, 1, 4));
        TurnStatDelta secretOnly = TurnStatDelta.between(1L, "연화",
            stats(0, 0, 0, 0, 0, 0, 0, 0), stats(0, 0, 0, 0, 0, 2, 0, 0));

        List<TurnStatDelta> visible = TurnStatDelta.withoutSecret(List.of(mixed, secretOnly));

        assertEquals(1, visible.size());
        assertEquals(Map.of("affection", 3), visible.get(0).changes());
        // 원본은 그대로다(저장된 값은 건드리지 않는다)
        assertEquals(4, mixed.changes().size());
    }

    @Test
    void 조회용_사본에_남는_것이_없으면_null() {
        TurnStatDelta secretOnly = TurnStatDelta.between(null, null,
            stats(0, 0, 0, 0, 0, 0, 0, 0), stats(0, 0, 0, 0, 0, 0, 0, 5));
        assertNull(TurnStatDelta.withoutSecret(List.of(secretOnly)));
        assertNull(TurnStatDelta.withoutSecret(null));
        assertNull(TurnStatDelta.withoutSecret(List.of()));
    }

    @Test
    void 로그에_붙일_때_빈_목록은_칸을_두지_않는다() {
        ChatLogDocument doc = ChatLogDocument.assistant(1L, "{}", "안녕", null);
        doc.attachStatDeltas(List.of());
        assertNull(doc.getStatDeltas());

        TurnStatDelta d = TurnStatDelta.between(null, null, stats(0, 0, 0, 0, 0, 0, 0, 0), stats(1, 0, 0, 0, 0, 0, 0, 0));
        doc.attachStatDeltas(List.of(d));
        assertEquals(1, doc.getStatDeltas().size());

        // 자유 채팅 기록을 스토리 방으로 옮겨도 변화 기록은 따라간다
        ChatLogDocument copied = ChatLogDocument.copyForCarryOver(doc, 2L);
        assertEquals(doc.getStatDeltas(), copied.getStatDeltas());
    }
}
