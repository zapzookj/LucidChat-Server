package com.spring.aichat.service.prompt.fragment;

import com.spring.aichat.domain.chat.ChatRoom;
import com.spring.aichat.service.prompt.CharacterPromptAssembler;
import com.spring.aichat.service.prompt.StoryDirectorPromptAssemblerV2;
import com.spring.aichat.service.prompt.TheaterPromptAssembler;
import com.spring.aichat.service.prompt.legacy.LegacyCharacterPromptAssembler;
import com.spring.aichat.service.prompt.legacy.LegacyStoryDirectorPromptAssemblerV2;
import com.spring.aichat.service.prompt.legacy.LegacyTheaterPromptAssembler;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.*;

/** [프롬프트 실험실 0d] 섀도 비교기 — 불일치 시 오라클 대체, 불안정 판별, 조각 id, 상한, 끄기, 예외 흡수. */
class PromptShadowComparatorTest {

    private final LegacyCharacterPromptAssembler legacy = mock(LegacyCharacterPromptAssembler.class);
    private final CharacterPromptAssembler live = mock(CharacterPromptAssembler.class);
    private final ChatRoom room = mock(ChatRoom.class);

    private PromptShadowComparator comparator(boolean enabled, long max) {
        return new PromptShadowComparator(legacy, mock(LegacyStoryDirectorPromptAssemblerV2.class),
            mock(LegacyTheaterPromptAssembler.class), live, mock(StoryDirectorPromptAssemblerV2.class),
            mock(TheaterPromptAssembler.class), enabled, max);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> mode(Map<String, Object> snap, String m) {
        return (Map<String, Object>) snap.get(m);
    }

    private static CharacterPromptAssembler.SystemPromptPayload cur(String s, String d, String o) {
        return new CharacterPromptAssembler.SystemPromptPayload(s, d, o);
    }

    @Test
    void mismatchIsCountedAndOracleOutputIsUsed() {
        when(room.getId()).thenReturn(42L);
        when(legacy.assembleSystemPrompt(any(), any(), any(), any(), anyBoolean()))
            .thenReturn(new LegacyCharacterPromptAssembler.SystemPromptPayload("S", "D1", "O"));
        // 재렌더도 같은 결과 → 입력은 안정적 → 진짜 불일치
        when(live.assembleSystemPrompt(any(), any(), any(), any(), anyBoolean())).thenReturn(cur("S", "Dx", "O"));
        when(live.fragments(any(), any(), any(), any(), anyBoolean())).thenReturn(List.of(
            new PromptFragment("v1.a", PromptFragment.TEXT, "D", "", "D"),
            new PromptFragment("v1.b", PromptFragment.SLOT, "D", "", "x")));
        var cmp = comparator(true, 100);

        var used = cmp.compareFree(null, room, null, "m", false, cur("S", "Dx", "O"));

        assertEquals("D1", used.dynamicRules(), "불일치면 오라클 결과를 써야 한다");
        Map<String, Object> snap = cmp.snapshot();
        assertEquals(1L, mode(snap, "FREE").get("mismatched"));
        assertEquals(0L, mode(snap, "FREE").get("unstable"));
        Map<?, ?> rec = (Map<?, ?>) ((List<?>) snap.get("recent")).get(0);
        assertEquals("D", rec.get("part"));
        assertEquals("v1.b", rec.get("fragmentId"));
        assertEquals(1, rec.get("firstDiffAt"));
        assertFalse(rec.toString().contains("Dx"), "본문은 기록하지 않는다");
    }

    @Test
    void differingRerenderIsUnstable() {
        when(legacy.assembleSystemPrompt(any(), any(), any(), any(), anyBoolean()))
            .thenReturn(new LegacyCharacterPromptAssembler.SystemPromptPayload("S", "D1", "O"));
        when(live.assembleSystemPrompt(any(), any(), any(), any(), anyBoolean())).thenReturn(cur("S", "D2", "O"));
        var cmp = comparator(true, 100);
        cmp.compareFree(null, room, null, "m", false, cur("S", "Dx", "O"));
        assertEquals(1L, mode(cmp.snapshot(), "FREE").get("unstable"));
        assertEquals(0L, mode(cmp.snapshot(), "FREE").get("mismatched"));
    }

    @Test
    void matchKeepsCurrentAndStopsAtLimit() {
        when(legacy.assembleSystemPrompt(any(), any(), any(), any(), anyBoolean()))
            .thenReturn(new LegacyCharacterPromptAssembler.SystemPromptPayload("S", "D", "O"));
        var cmp = comparator(true, 2);
        var c = cur("S", "D", "O");
        for (int i = 0; i < 5; i++) assertSame(c, cmp.compareFree(null, room, null, "m", false, c));
        verify(legacy, times(2)).assembleSystemPrompt(any(), any(), any(), any(), anyBoolean());
        assertEquals(true, mode(cmp.snapshot(), "FREE").get("stoppedByLimit"));
    }

    @Test
    void oracleExceptionKeepsCurrent() {
        when(legacy.assembleSystemPrompt(any(), any(), any(), any(), anyBoolean())).thenThrow(new IllegalStateException("boom"));
        var cmp = comparator(true, 100);
        var c = cur("S", "D", "O");
        assertSame(c, cmp.compareFree(null, room, null, null, false, c));
        assertEquals(1L, mode(cmp.snapshot(), "FREE").get("errors"));
    }

    @Test
    void disabledDoesNothingAndCanBeToggled() {
        var cmp = comparator(false, 100);
        var c = cur("S", "D", "O");
        assertSame(c, cmp.compareFree(null, room, null, "m", false, c));
        verifyNoInteractions(legacy);
        when(legacy.assembleSystemPrompt(any(), any(), any(), any(), anyBoolean()))
            .thenReturn(new LegacyCharacterPromptAssembler.SystemPromptPayload("S", "D", "O"));
        cmp.setEnabled(true);
        cmp.compareFree(null, room, null, "m", false, c);
        assertEquals(1L, mode(cmp.snapshot(), "FREE").get("compared"));
    }

    @Test
    void fragmentAtSkipsEmptyAndCountsSeparators() {
        var frags = List.of(
            new PromptFragment("a", "text", "G", "", "ab"),
            new PromptFragment("b", "text", "G", "\n\n", ""),
            new PromptFragment("c", "text", "G", "\n\n", "cd"));
        // "ab" + "\n\n" + "cd" → offset 2,3 = c의 구분자, 4 = c 본문
        assertEquals("a", PromptShadowComparator.fragmentAt(frags, "G", 1));
        assertEquals("c", PromptShadowComparator.fragmentAt(frags, "G", 2));
        assertEquals("c", PromptShadowComparator.fragmentAt(frags, "G", 4));
    }
    /** [프롬프트 실험실 1단계 수리 · 리뷰 중-2] 기동 이후 누적은 끄고 켜도 0으로 돌아가지 않는다(게이트 경고 근거). */
    @Test
    void sinceBootCounters_surviveToggle() {
        when(legacy.assembleSystemPrompt(any(), any(), any(), any(), anyBoolean()))
            .thenReturn(new LegacyCharacterPromptAssembler.SystemPromptPayload("S", "D1", "O"));
        when(live.assembleSystemPrompt(any(), any(), any(), any(), anyBoolean())).thenReturn(cur("S", "Dx", "O"));
        var cmp = comparator(true, 100);
        cmp.compareFree(null, room, null, "m", false, cur("S", "Dx", "O"));
        cmp.compareFree(null, room, null, "m", false, cur("S", "D1", "O"));
        cmp.setEnabled(false);
        cmp.setEnabled(true);                                    // 창 집계는 0부터
        assertEquals(0L, mode(cmp.snapshot(), "FREE").get("compared"));
        assertEquals(2L, cmp.sinceBoot("FREE").get("compared"));
        assertEquals(1L, cmp.sinceBoot("FREE").get("mismatched"));
        assertEquals(0L, cmp.sinceBoot("STORY").get("compared"));
        assertEquals(2L, mode((Map<String, Object>) cmp.snapshot().get("sinceBoot"), "FREE").get("compared"));
    }
}
