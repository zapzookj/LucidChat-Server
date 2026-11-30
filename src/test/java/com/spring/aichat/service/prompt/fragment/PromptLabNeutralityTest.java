package com.spring.aichat.service.prompt.fragment;

import com.spring.aichat.domain.enums.ChatMode;
import com.spring.aichat.service.prompt.CharacterPromptAssembler;
import com.spring.aichat.service.prompt.StoryDirectorPromptAssemblerV2;
import com.spring.aichat.service.prompt.TheaterPromptAssembler;
import com.spring.aichat.service.promptlab.*;
import com.spring.aichat.service.promptlab.PromptLabCatalog.BlockDef;
import com.spring.aichat.service.promptlab.PromptLabCatalog.ModeDef;
import com.spring.aichat.service.promptlab.PromptLabConfig.BlockOverride;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.provider.Arguments;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * [프롬프트 실험실 1a · stage1 spec §0] "설정이 없거나 중립이면 지금 코드 경로와 바이트 동일" — 0c 골든 매트릭스 전 케이스(자유 120·스토리 108·극장 96).
 *
 * <ol>
 *   <li>라이브 스냅샷 없음(킬 스위치·버전 없음·해제·강등 모두 {@code snapshot()==null}) → 적용기는 codePath의 결과 객체를 그대로 돌려주고
 *       조립기를 따로 부르지 않는다(섀도 대조 포함 지금 경로 그대로).</li>
 *   <li>빈 설정(오버라이드 0개) → 적용기 출력 = 코드 경로 = 동결 오라클(바이트).</li>
 *   <li>"항등 설정"(모든 블록에 기본값과 같은 enabled·group·sep·order + TEXT 블록은 기본 템플릿 본문을 다시 넣음) → 역시 바이트 동일.
 *       TEXT 본문 교체 경로(변수 재치환)가 기본 렌더와 같은 결과를 낸다는 증거. 이 설정은 검증기 오류·경고 0건이어야 한다.</li>
 * </ol>
 */
class PromptLabNeutralityTest {

    private static PromptLabRuntime.LiveSnapshot live(String mode, PromptLabConfig cfg) {
        return new PromptLabRuntime.LiveSnapshot(mode, 7, "SAVE", cfg, "tester", "neutrality", null, List.of());
    }

    /** 모든 블록을 기본값 그대로 명시하는 설정(잠금 블록은 본문 없이). */
    static PromptLabConfig identityConfig(String mode) {
        ModeDef def = PromptLabCatalog.mode(mode);
        Map<String, BlockOverride> blocks = new LinkedHashMap<>();
        for (int i = 0; i < def.blocks().size(); i++) {
            BlockDef b = def.blocks().get(i);
            String text = b.isText() && !b.locked() ? def.templates().get(b.id()) : null;
            blocks.put(b.id(), new BlockOverride(true, b.group(), (double) i, b.sep(), text, List.of()));
        }
        return new PromptLabConfig(blocks, null, null, null);
    }

    @Test
    void identityConfigsValidateCleanly() {
        for (String mode : PromptLabCatalog.modes()) {
            PromptLabConfig cfg = identityConfig(mode);
            PromptLabValidator.Result r = PromptLabValidator.validate(mode, cfg, null);
            assertEquals(List.of(), r.errors(), mode);
            assertEquals(List.of(), r.warnings(), mode);
            // JSON 왕복도 같은 설정
            assertEquals(cfg, PromptLabJson.parse(PromptLabJson.write(cfg)), mode);
        }
    }

    @Test
    void freeIsByteIdenticalWithoutLiveVersionEmptyConfigAndIdentityConfig() {
        PromptLabConfig identity = identityConfig("FREE");
        int n = 0, labPath = 0;
        for (Arguments args : CharacterPromptFragmentGoldenTest.contexts().toList()) {
            var ctx = (CharacterPromptFragmentGoldenTest.Ctx) args.get()[0];
            CharacterPromptFragmentGoldenTest.Fixture fx =
                ReflectionTestUtils.invokeMethod(CharacterPromptFragmentGoldenTest.class, "fixture", ctx);
            assertNotNull(fx);
            var oracle = fx.legacy().assembleSystemPrompt(fx.character(), fx.room(), fx.user(), ctx.memory(), ctx.secret());
            var code = fx.current().assembleSystemPrompt(fx.character(), fx.room(), fx.user(), ctx.memory(), ctx.secret());
            PromptLabAssembler lab = new PromptLabAssembler(fx.current(), null);

            // 1) 라이브 없음 → codePath 결과 객체 그대로, 1회만
            AtomicInteger calls = new AtomicInteger();
            var none = lab.free(null, fx.character(), fx.room(), fx.user(), ctx.memory(), ctx.secret(),
                () -> { calls.incrementAndGet(); return code; });
            assertSame(code, none.payload());
            assertNull(none.applied());
            assertNull(none.m1CachePolicy());
            assertEquals(1, calls.get());

            // 2) 빈 설정 · 3) 항등 설정 → 바이트 동일, 실험실 경로를 탔으면 codePath(섀도)는 안 부른다
            for (PromptLabConfig cfg : List.of(PromptLabConfig.empty(), identity)) {
                AtomicInteger codeCalls = new AtomicInteger();
                var r = lab.free(live("FREE", cfg), fx.character(), fx.room(), fx.user(), ctx.memory(), ctx.secret(),
                    () -> { codeCalls.incrementAndGet(); return code; });
                boolean theater = fx.room().getChatMode() == ChatMode.THEATER;
                assertEquals(theater ? 1 : 0, codeCalls.get(), "codePath calls " + ctx);
                assertEquals(theater, r.applied() == null, "극장 방만 코드 경로 " + ctx);
                assertEquals(oracle.staticRules(), r.payload().staticRules(), "M1 " + ctx);
                assertEquals(oracle.dynamicRules(), r.payload().dynamicRules(), "D " + ctx);
                assertEquals(oracle.outputFormat(), r.payload().outputFormat(), "O " + ctx);
                if (!theater) labPath++;
            }
            n++;
        }
        assertEquals(120, n);
        assertTrue(labPath > 200, "대부분 케이스가 실험실 경로를 지나야 한다: " + labPath);
    }

    @Test
    void storyIsByteIdenticalWithoutLiveVersionEmptyConfigAndIdentityConfig() {
        PromptLabConfig identity = identityConfig("STORY");
        int n = 0;
        for (Arguments args : StoryPromptFragmentGoldenTest.contexts().toList()) {
            var ctx = (StoryPromptFragmentGoldenTest.Ctx) args.get()[0];
            StoryPromptFragmentGoldenTest.Fixture fx =
                ReflectionTestUtils.invokeMethod(StoryPromptFragmentGoldenTest.class, "fixture", ctx);
            assertNotNull(fx);
            var oracle = fx.legacy().assemble(fx.room(), fx.user(), ctx.speakerId(), ctx.worldMemory(), ctx.secret(),
                ctx.opening(), ctx.threads());
            var code = fx.current().assemble(fx.room(), fx.user(), ctx.speakerId(), ctx.worldMemory(), ctx.secret(),
                ctx.opening(), ctx.threads());
            PromptLabAssembler lab = new PromptLabAssembler(null, fx.current());

            AtomicInteger calls = new AtomicInteger();
            var none = lab.story(null, fx.room(), fx.user(), ctx.speakerId(), ctx.worldMemory(), ctx.secret(),
                ctx.opening(), ctx.threads(), () -> { calls.incrementAndGet(); return code; });
            assertSame(code, none.payload());
            assertNull(none.applied());
            assertEquals(1, calls.get());

            for (PromptLabConfig cfg : List.of(PromptLabConfig.empty(), identity)) {
                AtomicInteger codeCalls = new AtomicInteger();
                var r = lab.story(live("STORY", cfg), fx.room(), fx.user(), ctx.speakerId(), ctx.worldMemory(),
                    ctx.secret(), ctx.opening(), ctx.threads(), () -> { codeCalls.incrementAndGet(); return code; });
                assertEquals(0, codeCalls.get(), "실험실 경로는 섀도(codePath)를 부르지 않는다 " + ctx);
                assertNotNull(r.applied());
                assertEquals(oracle.staticPart(), r.payload().staticPart(), "M1 " + ctx);
                assertEquals(oracle.dynamicPart(), r.payload().dynamicPart(), "M2 " + ctx);
            }
            n++;
        }
        assertEquals(108, n);
    }

    /**
     * [3단계] 극장 배치 — 빈 설정·항등 설정의 실험실 메시지(system·user) = 동결 오라클 S·D·O + 생성기 이음
     * (D 뒤 "\n\n" + 최근 씬 기억(있을 때만), 그룹 사이 "\n\n", user = 트리거). 최근 씬 기억 4종(null·빈·공백·본문) × 골든 매트릭스 96.
     */
    @Test
    void theaterApplierIsNeutralForEmptyAndIdentityConfig() {
        PromptLabConfig identity = identityConfig("THEATER_BATCH");
        String recentText = "# 📚 Recent Scenes (주인공이 기억하는 최근 흐름)\n[Ch1 #3] 밤 \"q\" %s {{char}} $1\n";
        int n = 0;
        for (Arguments args : TheaterPromptFragmentGoldenTest.contexts().toList()) {
            var ctx = (TheaterPromptFragmentGoldenTest.Ctx) args.get()[0];
            TheaterPromptFragmentGoldenTest.Fixture fx =
                ReflectionTestUtils.invokeMethod(TheaterPromptFragmentGoldenTest.class, "fixture", ctx, null);
            assertNotNull(fx);
            var oracle = fx.legacy.assembleBatchPrompt(fx.legacyCtx);
            Map<String, String> vars = fx.current.templateVariables(fx.ctx);
            for (String recent : Arrays.asList(null, "", "   ", recentText)) {
                List<PromptFragment> defaults = com.spring.aichat.service.promptlab.TheaterLabPrompt.defaults(fx.current.fragments(fx.ctx), recent);
                String d = oracle.dynamicRules() + (recent != null && !recent.isBlank() ? "\n\n" + recent : "");
                String system = oracle.staticRules() + "\n\n" + d + "\n\n" + oracle.outputFormat();
                for (PromptLabConfig cfg : List.of(PromptLabConfig.empty(), identity)) {
                    List<PromptFragment> applied = PromptLabAssembler.apply("THEATER_BATCH", defaults, Set.of(), cfg, id -> vars);
                    assertEquals(oracle.staticRules(), PromptFragments.join(applied, TheaterPromptAssembler.GROUP_STATIC), "S " + ctx);
                    assertEquals(d, PromptFragments.join(applied, TheaterPromptAssembler.GROUP_DYNAMIC), "D " + ctx);
                    assertEquals(oracle.outputFormat(), PromptFragments.join(applied, TheaterPromptAssembler.GROUP_OUTPUT), "O " + ctx);
                    var m = com.spring.aichat.service.promptlab.TheaterLabPrompt.compose(applied);
                    assertEquals(system, m.system(), "system " + ctx + " recent=" + recent);
                    assertEquals("Generate the next batch now.", m.user());
                    assertEquals(com.spring.aichat.service.promptlab.TheaterLabPrompt.codePath(oracle.staticRules(),
                        oracle.dynamicRules(), oracle.outputFormat(), recent), m);
                }
            }
            n++;
        }
        assertEquals(96, n);
    }

    @Test
    void runtimeKillSwitchMeansNoSnapshotEvenWithLiveRow() {
        var repo = org.mockito.Mockito.mock(com.spring.aichat.domain.promptlab.PromptLabVersionRepository.class);
        PromptLabRuntime off = new PromptLabRuntime(repo, false);
        off.afterSingletonsInstantiated();
        off.publish("FREE", com.spring.aichat.domain.promptlab.PromptLabVersion.of("FREE", 1, "SAVE",
            PromptLabJson.write(PromptLabConfig.empty()), null, "a", "reason"));
        assertNull(off.snapshot("FREE"));
        assertNull(off.snapshot("STORY"));
        org.mockito.Mockito.verifyNoInteractions(repo);
        // 스냅샷이 null이면 서비스는 codePath 그대로(위 테스트 1과 같은 분기)
        assertFalse(off.isEnabled());
        assertSame(CharacterPromptAssembler.TEXT_TEMPLATES, PromptLabCatalog.mode("FREE").templates());
        assertSame(StoryDirectorPromptAssemblerV2.TEXT_TEMPLATES, PromptLabCatalog.mode("STORY").templates());
    }
}
