package com.spring.aichat.service.prompt.fragment;

import com.spring.aichat.domain.heroine.ChatRoomHeroine;
import com.spring.aichat.service.prompt.CharacterPromptAssembler;
import com.spring.aichat.service.prompt.StoryDirectorPromptAssemblerV2;
import com.spring.aichat.service.prompt.TheaterPromptAssembler;
import com.spring.aichat.service.promptlab.PromptLabCatalog;
import com.spring.aichat.service.promptlab.PromptLabCatalog.BlockDef;
import com.spring.aichat.service.promptlab.PromptLabCatalog.ModeDef;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.provider.Arguments;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * [프롬프트 실험실 1a] 카탈로그(블록 id·종류·그룹·구분자·순서) = 조립기 {@code fragments()} 출력 — 0c 골든 매트릭스 전 케이스에서.
 * 조건 축: 조립기 {@code axes()}가 내는 축 ⊆ 카탈로그 축, 매트릭스가 모든 축을 참·거짓 양쪽으로 지나가고, 값이 입력과 일치.
 */
class PromptLabCatalogTest {

    @Test
    void freeCatalogMatchesFragmentsAndAxesAcrossGoldenMatrix() {
        ModeDef def = PromptLabCatalog.mode(PromptLabCatalog.FREE);
        Map<String, int[]> seen = new TreeMap<>();
        int n = 0;
        for (Arguments args : CharacterPromptFragmentGoldenTest.contexts().toList()) {
            var ctx = (CharacterPromptFragmentGoldenTest.Ctx) args.get()[0];
            CharacterPromptFragmentGoldenTest.Fixture fx =
                ReflectionTestUtils.invokeMethod(CharacterPromptFragmentGoldenTest.class, "fixture", ctx);
            assertNotNull(fx);
            List<PromptFragment> frags = fx.current().fragments(fx.character(), fx.room(), fx.user(), ctx.memory(), ctx.secret());
            assertCatalog(def, frags, ctx.toString());

            Set<String> axes = fx.current().axes(fx.character(), fx.room(), fx.user(), ctx.memory(), ctx.secret());
            assertTrue(def.axes().containsAll(axes), "axes ⊆ catalog: " + axes);
            assertEquals(ctx.secret(), axes.contains("secret"));
            assertEquals(ctx.tts(), axes.contains("tts"));
            assertEquals(fx.room().isEventActive(), axes.contains("event"));
            assertEquals(fx.room().hasActiveDirectorConstraint(), axes.contains("director"));
            assertEquals(frags.stream().anyMatch(f -> f.id().equals("v1.persona_lens") && f.present()), axes.contains("lens"));
            assertEquals(frags.stream().anyMatch(f -> f.id().equals("v1.difficulty") && f.present()), axes.contains("difficulty"));
            for (String a : def.axes()) seen.computeIfAbsent(a, k -> new int[2])[axes.contains(a) ? 0 : 1]++;
            n++;
        }
        assertEquals(120, n);
        assertBothSides(def, seen);
    }

    @Test
    void storyCatalogMatchesFragmentsAndAxesAcrossGoldenMatrix() {
        ModeDef def = PromptLabCatalog.mode(PromptLabCatalog.STORY);
        Map<String, int[]> seen = new TreeMap<>();
        int n = 0;
        for (Arguments args : StoryPromptFragmentGoldenTest.contexts().toList()) {
            var ctx = (StoryPromptFragmentGoldenTest.Ctx) args.get()[0];
            StoryPromptFragmentGoldenTest.Fixture fx =
                ReflectionTestUtils.invokeMethod(StoryPromptFragmentGoldenTest.class, "fixture", ctx);
            assertNotNull(fx);
            List<PromptFragment> frags = fx.current().fragments(fx.room(), fx.user(), ctx.speakerId(), ctx.worldMemory(),
                ctx.secret(), ctx.opening(), ctx.threads());
            assertCatalog(def, frags, ctx.toString());

            Set<String> axes = fx.current().axes(fx.room(), fx.user(), ctx.speakerId(), ctx.worldMemory(),
                ctx.secret(), ctx.opening(), ctx.threads());
            assertTrue(def.axes().containsAll(axes), "axes ⊆ catalog: " + axes);
            assertEquals(ctx.secret(), axes.contains("secret"));
            assertEquals(ctx.tts(), axes.contains("tts"));
            assertEquals(ctx.opening(), axes.contains("opening"));
            assertEquals(fx.heroines().stream().anyMatch(ChatRoomHeroine::isCarriedOver), axes.contains("carry"));
            for (String a : def.axes()) seen.computeIfAbsent(a, k -> new int[2])[axes.contains(a) ? 0 : 1]++;
            n++;
        }
        assertEquals(108, n);
        assertBothSides(def, seen);
    }

    @Test
    void theaterCatalogMatchesFragmentsAcrossGoldenMatrix() {
        ModeDef def = PromptLabCatalog.mode(PromptLabCatalog.THEATER_BATCH);
        int n = 0;
        for (Arguments args : TheaterPromptFragmentGoldenTest.contexts().toList()) {
            var ctx = (TheaterPromptFragmentGoldenTest.Ctx) args.get()[0];
            TheaterPromptFragmentGoldenTest.Fixture fx =
                ReflectionTestUtils.invokeMethod(TheaterPromptFragmentGoldenTest.class, "fixture", ctx, null);
            assertNotNull(fx);
            // [3단계] 카탈로그 = 조립기 19조각 + th.recent_scenes(최근 씬 기억, D 끝) + th.trigger(user) — 실험실이 펼친 기본 목록
            for (String recent : Arrays.asList(null, "# 📚 Recent Scenes\nx\n"))
                assertCatalog(def, com.spring.aichat.service.promptlab.TheaterLabPrompt.defaults(fx.current.fragments(fx.ctx), recent),
                    ctx.toString());
            n++;
        }
        assertEquals(96, n);
        assertTrue(def.axes().isEmpty(), "극장 배치에는 조건 축이 없다(상호 배타 변형은 자동 채움 블록 안에서)");
    }

    @Test
    void templatesAndLocksAreConsistent() {
        assertSame(CharacterPromptAssembler.TEXT_TEMPLATES, PromptLabCatalog.mode("FREE").templates());
        assertSame(StoryDirectorPromptAssemblerV2.TEXT_TEMPLATES, PromptLabCatalog.mode("STORY").templates());
        // [3단계] 극장 = 조립기 템플릿 + user 트리거(생성기 상수)
        Map<String, String> th = new LinkedHashMap<>(TheaterPromptAssembler.TEXT_TEMPLATES);
        th.put(PromptLabCatalog.TH_TRIGGER, com.spring.aichat.service.theater.TheaterBatchGenerator.BATCH_TRIGGER);
        assertEquals(th, PromptLabCatalog.mode("THEATER_BATCH").templates());
        for (String mode : PromptLabCatalog.modes()) {
            ModeDef def = PromptLabCatalog.mode(mode);
            Set<String> ids = new HashSet<>();
            for (BlockDef b : def.blocks()) ids.add(b.id());
            Set<String> locked = switch (mode) {
                case "FREE" -> PromptLabCatalog.FREE_LOCKED;
                case "STORY" -> PromptLabCatalog.STORY_LOCKED;
                default -> PromptLabCatalog.THEATER_LOCKED;
            };
            assertTrue(ids.containsAll(locked), "잠금 목록의 id는 모두 실제 블록: " + mode);
            // 그룹마다 첫 블록이 잠겨 있거나(끌 수 없음) 구분자가 비어 있다 — 첫 블록을 끄면 다음 블록의 sep이 버려지는 0c 위험
            for (String g : def.groups()) {
                BlockDef first = def.blocks().stream().filter(b -> b.group().equals(g)).findFirst().orElseThrow();
                assertTrue(first.locked() || first.sep().isEmpty(), mode + " 그룹 " + g + " 첫 블록 " + first.id());
                // [3단계] 극장 user 메시지(U)의 트리거는 본문 편집을 허용하는 대신 검증기가 끄기·이동·조건·빈 본문을 오류로 막는다
                if ("THEATER_BATCH".equals(mode) && PromptLabCatalog.GROUP_THEATER_USER.equals(g)) continue;
                assertTrue(def.blocks().stream().anyMatch(b -> b.group().equals(g) && b.locked()),
                    mode + " 그룹 " + g + "에 잠금 블록이 있어야 빈 메시지가 안 생긴다");
            }
            assertEquals(def.blocks().size(), PromptLabCatalog.baseHashes(mode).size());
        }
    }

    private static void assertCatalog(ModeDef def, List<PromptFragment> frags, String ctx) {
        assertEquals(def.blocks().size(), frags.size(), "block count " + ctx);
        for (int i = 0; i < frags.size(); i++) {
            BlockDef b = def.blocks().get(i);
            PromptFragment f = frags.get(i);
            assertEquals(b.id(), f.id(), "id@" + i);
            assertEquals(b.kind(), f.kind(), "kind " + b.id());
            assertEquals(b.group(), f.group(), "group " + b.id());
            assertEquals(b.sep(), f.sep(), "sep " + b.id());
            assertEquals(b.isText(), def.templates().containsKey(b.id()), "TEXT ⇔ template " + b.id());
        }
    }

    private static void assertBothSides(ModeDef def, Map<String, int[]> seen) {
        for (String a : def.axes()) {
            int[] c = seen.get(a);
            assertNotNull(c, a);
            assertTrue(c[0] > 0 && c[1] > 0, "축 " + a + "가 매트릭스에서 참·거짓 양쪽을 지나야 한다: " + Arrays.toString(c));
        }
    }
}
