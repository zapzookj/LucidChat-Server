package com.spring.aichat.service.promptlab;

import com.spring.aichat.domain.character.Character;
import com.spring.aichat.domain.chat.ChatRoom;
import com.spring.aichat.domain.enums.ChatMode;
import com.spring.aichat.service.prompt.CharacterPromptAssembler;
import com.spring.aichat.service.prompt.StoryDirectorPromptAssemblerV2;
import com.spring.aichat.service.prompt.fragment.PromptFragment;
import com.spring.aichat.service.prompt.fragment.PromptFragments;
import com.spring.aichat.service.promptlab.PromptLabCatalog.BlockDef;
import com.spring.aichat.service.promptlab.PromptLabConfig.AddedBlock;
import com.spring.aichat.service.promptlab.PromptLabConfig.BlockOverride;
import org.junit.jupiter.api.Test;

import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** [프롬프트 실험실 1a] 오버라이드 적용기 — 끄기·그룹 이동·구분자·TEXT 변수·추가 블록·조건·순서·거부·턴 단위 폴백. */
class PromptLabAssemblerTest {

    private static final Map<String, String> VARS = Map.of("char", "로제타 $1 {{ooc}}", "ooc", "OOC \\ 예시");

    /** 카탈로그 순서 그대로, 본문 = "<id>" (TEXT는 렌더된 것처럼). absent에 든 id는 빈 본문(코드 조건 거짓). */
    private static List<PromptFragment> synthetic(String mode, Set<String> absent) {
        List<PromptFragment> out = new ArrayList<>();
        for (BlockDef b : PromptLabCatalog.mode(mode).blocks())
            out.add(new PromptFragment(b.id(), b.kind(), b.group(), b.sep(), absent.contains(b.id()) ? "" : "<" + b.id() + ">"));
        return out;
    }

    private static String join(List<PromptFragment> f, String g) {
        return PromptFragments.join(f, g);
    }

    private static PromptLabConfig blocks(Object... idAndOverride) {
        Map<String, BlockOverride> m = new LinkedHashMap<>();
        for (int i = 0; i < idAndOverride.length; i += 2) m.put((String) idAndOverride[i], (BlockOverride) idAndOverride[i + 1]);
        return new PromptLabConfig(m, null, null, null);
    }

    private static BlockOverride ov(Boolean enabled, String group, Double order, String sep, String text, List<String> cond) {
        return new BlockOverride(enabled, group, order, sep, text, cond);
    }

    private static List<PromptFragment> apply(PromptLabConfig cfg, Set<String> axes, Set<String> absent) {
        return PromptLabAssembler.apply("FREE", synthetic("FREE", absent), axes, cfg, id -> VARS);
    }

    @Test
    void disableBlock() {
        var base = apply(PromptLabConfig.empty(), Set.of(), Set.of());
        var out = apply(blocks("v1.soul_rules", ov(false, null, null, null, null, null)), Set.of(), Set.of());
        assertTrue(join(base, "M1").contains("<v1.soul_rules>"));
        assertFalse(join(out, "M1").contains("<v1.soul_rules>"));
        assertTrue(join(out, "M1").contains("<v1.identity>\n<v1.behavior_guide>"), "다음 블록은 자기 sep으로 붙는다");
    }

    @Test
    void moveBlockToAnotherGroupWithOrder() {
        var out = apply(blocks("v1.user_state", ov(null, "M1", 2.5, null, null, null)), Set.of(), Set.of());
        // identity(1) → soul_rules(2) → user_state(2.5, sep "") → behavior_guide(3, sep "\n")
        assertTrue(join(out, "M1").contains("<v1.identity>\n<v1.soul_rules><v1.user_state>\n<v1.behavior_guide>"), join(out, "M1"));
        assertFalse(join(out, "D").contains("<v1.user_state>"));
    }

    @Test
    void changeSep() {
        var out = apply(blocks("v1.soul_rules", ov(null, null, null, "\n---\n", null, null)), Set.of(), Set.of());
        assertTrue(join(out, "M1").contains("<v1.identity>\n---\n<v1.soul_rules>"));
    }

    @Test
    void textOverrideRendersVariablesSinglePassOnlyWhenCodeConditionHolds() {
        var cfg = blocks("v1.soul_rules", ov(null, null, null, null, "Hi {{char}} / {{ooc}} / {{nope}} / 100% %s", null),
            "v1.secret_mode", ov(null, null, null, null, "SECRET {{char}}", null));
        var out = apply(cfg, Set.of(), Set.of("v1.secret_mode"));   // secret_mode의 코드 조건 거짓(빈 본문)
        String m1 = join(out, "M1");
        assertTrue(m1.contains("\nHi 로제타 $1 {{ooc}} / OOC \\ 예시 / {{nope}} / 100% %s"), m1);
        assertFalse(m1.contains("SECRET"), "코드 조건이 거짓이면 TEXT 오버라이드도 빠진다");
    }

    @Test
    void addedBlocksRenderAndPlace() {
        var cfg = new PromptLabConfig(null, List.of(
            new AddedBlock("x.tail", null, "O", null, null, "꼬리 {{char}}", null),
            new AddedBlock("x.head", true, "M1", -1.0, "\n\n", "머리", List.of()),
            new AddedBlock("x.off", false, "D", null, null, "꺼짐", null)), null, null);
        var out = apply(cfg, Set.of(), Set.of());
        assertTrue(join(out, "O").endsWith("<v1.tts>\n\n꼬리 로제타 $1 {{ooc}}"), "기본 sep \\n\\n, 맨 뒤");
        assertTrue(join(out, "M1").startsWith("머리<v1.expr_catalog>"), "그룹 첫 블록이면 sep 버려짐, 다음 블록은 자기 sep(\"\")");
        assertFalse(join(out, "D").contains("꺼짐"));
    }

    @Test
    void conditionsAreAndWithNegation() {
        var cfg = blocks("v1.soul_rules", ov(null, null, null, null, null, List.of("secret", "!tts")));
        assertTrue(join(apply(cfg, Set.of("secret"), Set.of()), "M1").contains("<v1.soul_rules>"));
        assertFalse(join(apply(cfg, Set.of("secret", "tts"), Set.of()), "M1").contains("<v1.soul_rules>"));
        assertFalse(join(apply(cfg, Set.of(), Set.of()), "M1").contains("<v1.soul_rules>"));
        var added = new PromptLabConfig(null, List.of(new AddedBlock("x.a", null, "D", null, "", "A", List.of("!secret"))), null, null);
        assertTrue(join(apply(added, Set.of(), Set.of()), "D").endsWith("A"));
        assertFalse(join(apply(added, Set.of("secret"), Set.of()), "D").contains("A"));
    }

    @Test
    void orderChangesAndTiesKeepDefaultOrder() {
        var first = apply(blocks("v1.history_guide", ov(null, null, -1.0, null, null, null)), Set.of(), Set.of());
        assertTrue(join(first, "M1").startsWith("<v1.history_guide><v1.expr_catalog>"), "첫 블록이 되면 sep \\n이 버려진다");
        // order 3.0 = behavior_guide의 기본 인덱스와 같음 → 기본 순서(seq)로 behavior_guide 뒤
        var tie = apply(blocks("v1.history_guide", ov(null, null, 3.0, null, null, null)), Set.of(), Set.of());
        assertTrue(join(tie, "M1").contains("<v1.behavior_guide>\n<v1.history_guide>\n\n<v1.narration_rules>"), join(tie, "M1"));
    }

    @Test
    void rejectsNonEditableTextAndUnknownBlocks() {
        assertThrows(IllegalStateException.class,
            () -> apply(blocks("v1.identity", ov(null, null, null, null, "x", null)), Set.of(), Set.of()), "SLOT 본문");
        assertThrows(IllegalStateException.class,
            () -> apply(blocks("v1.tts", ov(null, null, null, null, "x", null)), Set.of(), Set.of()), "잠금 TEXT 본문");
        assertThrows(IllegalStateException.class,
            () -> apply(blocks("v1.nope", ov(false, null, null, null, null, null)), Set.of(), Set.of()), "모르는 블록");
        List<PromptFragment> shorter = new ArrayList<>(synthetic("FREE", Set.of()));
        shorter.remove(0);
        assertThrows(IllegalStateException.class,
            () -> PromptLabAssembler.apply("FREE", shorter, Set.of(), PromptLabConfig.empty(), id -> VARS), "카탈로그 불일치");
    }

    // ━━━━━━━━━━ 서비스 진입점: 폴백 ━━━━━━━━━━

    private static PromptLabRuntime.LiveSnapshot live(String mode, PromptLabConfig cfg) {
        return new PromptLabRuntime.LiveSnapshot(mode, 3, "SAVE", cfg, "a", "r", null, List.of());
    }

    @Test
    void anyLabExceptionFallsBackToCodePathForThatTurn() {
        CharacterPromptAssembler v1 = mock(CharacterPromptAssembler.class);
        ChatRoom room = mock(ChatRoom.class);
        when(room.getChatMode()).thenReturn(ChatMode.SANDBOX);
        Character ch = mock(Character.class);
        when(v1.fragments(any(), any(), any(), any(), anyBoolean())).thenReturn(synthetic("FREE", Set.of()));
        when(v1.axes(any(), any(), any(), any(), anyBoolean())).thenReturn(Set.of());
        PromptLabAssembler lab = new PromptLabAssembler(v1, null);
        var code = new CharacterPromptAssembler.SystemPromptPayload("S", "D", "O");

        // 잠금 블록 본문(검증을 우회해 들어온 설정) → 적용기 예외 → 코드 경로
        AtomicInteger calls = new AtomicInteger();
        var bad = blocks("v1.identity", ov(null, null, null, null, "x", null));
        var r = lab.free(live("FREE", bad), ch, room, null, "", false, () -> { calls.incrementAndGet(); return code; });
        assertSame(code, r.payload());
        assertNull(r.applied());
        assertNull(r.m1CachePolicy(), "폴백 턴은 실험실 캐시 정책도 쓰지 않는다");
        assertEquals(1, calls.get());
        assertEquals(1, lab.failureCount("FREE"));

        // 조립기 자체 예외도 같다
        when(v1.fragments(any(), any(), any(), any(), anyBoolean())).thenThrow(new RuntimeException("boom"));
        var r2 = lab.free(live("FREE", PromptLabConfig.empty()), ch, room, null, "", false, () -> code);
        assertSame(code, r2.payload());
        assertEquals(2, lab.failureCount("FREE"));

        StoryDirectorPromptAssemblerV2 v2 = mock(StoryDirectorPromptAssemblerV2.class);
        when(v2.fragments(any(), any(), any(), any(), anyBoolean(), anyBoolean(), any())).thenThrow(new IllegalStateException("x"));
        var storyCode = new StoryDirectorPromptAssemblerV2.SystemPromptPayload("A", "B");
        var r3 = new PromptLabAssembler(null, v2).story(live("STORY", PromptLabConfig.empty()), room, null, 1L, "", false,
            false, List.of(), () -> storyCode);
        assertSame(storyCode, r3.payload());
        assertNull(r3.applied());
    }

    @Test
    void labPathSkipsCodePathAndCarriesCachePolicy() {
        CharacterPromptAssembler v1 = mock(CharacterPromptAssembler.class);
        ChatRoom room = mock(ChatRoom.class);
        when(room.getChatMode()).thenReturn(ChatMode.SANDBOX);
        when(v1.fragments(any(), any(), any(), any(), anyBoolean())).thenReturn(synthetic("FREE", Set.of()));
        when(v1.axes(any(), any(), any(), any(), anyBoolean())).thenReturn(Set.of("secret"));
        Character ch = mock(Character.class);
        when(ch.getName()).thenReturn("이름");
        when(room.getCharacter()).thenReturn(ch);
        PromptLabAssembler lab = new PromptLabAssembler(v1, null);
        var cfg = new PromptLabConfig(Map.of("v1.soul_rules", ov(null, null, null, null, "T {{char}}", List.of("secret"))),
            null, null, Map.of("M1", "always"));
        AtomicInteger calls = new AtomicInteger();
        var r = lab.free(live("FREE", cfg), ch, room, null, "", true, () -> { calls.incrementAndGet(); return null; });
        assertEquals(0, calls.get(), "실험실 경로를 탄 턴은 섀도(codePath)를 부르지 않는다");
        assertNotNull(r.applied());
        assertEquals("always", r.m1CachePolicy());
        assertTrue(r.payload().staticRules().contains("\nT 이름"), r.payload().staticRules());
    }

    @Test
    void theaterRoomsAlwaysUseCodePath() {
        CharacterPromptAssembler v1 = mock(CharacterPromptAssembler.class);
        ChatRoom room = mock(ChatRoom.class);
        when(room.getChatMode()).thenReturn(ChatMode.THEATER);
        var code = new CharacterPromptAssembler.SystemPromptPayload("S", "D", "O");
        var r = new PromptLabAssembler(v1, null).free(live("FREE", PromptLabConfig.empty()), null, room, null, "", false, () -> code);
        assertSame(code, r.payload());
        assertNull(r.applied());
        verifyNoInteractions(v1);
    }

    @Test
    void cachePolicy() {
        for (int n : new int[] {0, 1, 3, 4, 20, 21}) {
            boolean legacy = n == 3 || n % 20 == 0;
            assertEquals(legacy, PromptLabAssembler.cacheStaticSystem(null, n));
            assertEquals(legacy, PromptLabAssembler.cacheStaticSystem("legacy", n));
            assertTrue(PromptLabAssembler.cacheStaticSystem("always", n));
            assertFalse(PromptLabAssembler.cacheStaticSystem("never", n));
        }
    }
}
