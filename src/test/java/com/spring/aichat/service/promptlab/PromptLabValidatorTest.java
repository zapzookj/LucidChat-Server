package com.spring.aichat.service.promptlab;

import com.spring.aichat.service.promptlab.PromptLabCatalog.BlockDef;
import com.spring.aichat.service.promptlab.PromptLabConfig.*;
import org.junit.jupiter.api.Test;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/** [프롬프트 실험실 1a] 정적 검증 — 잠금·TEXT 전용·모르는 id/축/변수/칸·시크릿 Claude·google_circuit·편집 위험 경고. */
class PromptLabValidatorTest {

    private static PromptLabValidator.Result v(String mode, String json) {
        return PromptLabValidator.validateJson(mode, json, null);
    }

    private static Set<String> codes(List<PromptLabValidator.Issue> issues) {
        Set<String> s = new TreeSet<>();
        issues.forEach(i -> s.add(i.code() + "@" + i.target()));
        return s;
    }

    private static void assertError(PromptLabValidator.Result r, String code, String target) {
        assertTrue(codes(r.errors()).contains(code + "@" + target), "expected " + code + "@" + target + " in " + r.errors());
    }

    private static void assertWarn(PromptLabValidator.Result r, String code, String target) {
        assertTrue(codes(r.warnings()).contains(code + "@" + target), "expected " + code + "@" + target + " in " + r.warnings());
    }

    @Test
    void emptyConfigIsValidEverywhere() {
        for (String mode : PromptLabCatalog.modes()) {
            var r = v(mode, "{}");
            assertTrue(r.ok(), mode + " " + r.errors());
            assertTrue(r.warnings().isEmpty(), mode + " " + r.warnings());
        }
        assertError(v("NOPE", "{}"), "UNKNOWN_MODE", "config");
    }

    @Test
    void everyDefaultTemplateIsAcceptedVerbatimAsOverride() {
        // 기본 템플릿에 글자 그대로 있던 {{…}}(렌더러가 원래 두던 것)는 모르는 변수로 막지 않는다
        for (String mode : PromptLabCatalog.modes()) {
            var def = PromptLabCatalog.mode(mode);
            for (BlockDef b : def.blocks()) {
                if (!b.isText() || b.locked()) continue;
                var cfg = new PromptLabConfig(Map.of(b.id(), new BlockOverride(null, null, null, null,
                    def.templates().get(b.id()), null)), null, null, null);
                var r = PromptLabValidator.validate(mode, cfg, null);
                assertTrue(r.ok(), b.id() + " " + r.errors());
                assertTrue(r.warnings().isEmpty(), b.id() + " " + r.warnings());
            }
        }
    }

    @Test
    void lockedBlocksAllowOnlyOrderWithinGroup() {
        assertTrue(v("FREE", "{\"blocks\":{\"v1.output_format\":{\"order\":30.5}}}").ok());
        assertTrue(v("FREE", "{\"blocks\":{\"v1.output_format\":{\"enabled\":true,\"group\":\"O\",\"sep\":\"\"}}}").ok(), "기본값과 같은 값은 허용");
        for (String body : List.of("{\"enabled\":false}", "{\"group\":\"M1\"}", "{\"conditions\":[\"secret\"]}",
            "{\"sep\":\"\\n\\n\"}", "{\"text\":\"x\"}")) {
            assertError(v("FREE", "{\"blocks\":{\"v1.tts\":" + body + "}}"), "LOCKED_BLOCK", "block:v1.tts");
        }
        assertError(v("STORY", "{\"blocks\":{\"v2.role\":{\"enabled\":false}}}"), "LOCKED_BLOCK", "block:v2.role");
        assertError(v("THEATER_BATCH", "{\"blocks\":{\"th.branch_point\":{\"enabled\":false}}}"), "LOCKED_BLOCK", "block:th.branch_point");
        for (String id : List.of("v1.identity", "v1.memory", "v1.output_format", "v1.expr_catalog"))
            assertError(v("FREE", "{\"blocks\":{\"" + id + "\":{\"enabled\":false}}}"), "LOCKED_BLOCK", "block:" + id);
    }

    @Test
    void textOverridesOnlyOnTextBlocksAndKnownIdsGroupsAxes() {
        assertError(v("FREE", "{\"blocks\":{\"v1.behavior_guide\":{\"text\":\"x\"}}}"), "TEXT_ON_SLOT", "block:v1.behavior_guide");
        assertError(v("FREE", "{\"blocks\":{\"v1.nope\":{\"enabled\":false}}}"), "UNKNOWN_BLOCK", "block:v1.nope");
        assertError(v("FREE", "{\"blocks\":{\"v2.role\":{\"order\":1}}}"), "UNKNOWN_BLOCK", "block:v2.role");
        assertError(v("FREE", "{\"blocks\":{\"v1.soul_rules\":{\"group\":\"M2\"}}}"), "UNKNOWN_GROUP", "block:v1.soul_rules");
        assertError(v("STORY", "{\"blocks\":{\"v2.persona\":{\"conditions\":[\"event\"]}}}"), "UNKNOWN_AXIS", "block:v2.persona");
        assertError(v("THEATER_BATCH", "{\"blocks\":{\"th.pacing\":{\"conditions\":[\"secret\"]}}}"), "UNKNOWN_AXIS", "block:th.pacing");
        assertTrue(v("FREE", "{\"blocks\":{\"v1.soul_rules\":{\"conditions\":[\"!tts\",\"secret\",\"lens\",\"difficulty\"]}}}").ok());
        assertTrue(v("STORY", "{\"blocks\":{\"v2.persona\":{\"conditions\":[\"carry\",\"!opening\"]}}}").ok());
        assertWarn(v("FREE", "{\"blocks\":{\"v1.soul_rules\":{\"conditions\":[\"tts\",\"!tts\"]}}}"), "NEVER_PRESENT", "block:v1.soul_rules");
    }

    @Test
    void unknownVariablesAreErrors() {
        assertError(v("FREE", "{\"blocks\":{\"v1.soul_rules\":{\"text\":\"{{char}} {{user}}\"}}}"), "UNKNOWN_VARIABLE", "block:v1.soul_rules");
        assertTrue(v("STORY", "{\"blocks\":{\"v2.principles\":{\"text\":\"{{user}} / {{persona}}\"}}}").ok());
        assertError(v("STORY", "{\"blocks\":{\"v2.principles\":{\"text\":\"{{char}}\"}}}"), "UNKNOWN_VARIABLE", "block:v2.principles");
        assertError(v("FREE", "{\"added\":[{\"id\":\"x.1\",\"group\":\"D\",\"text\":\"{{persona}}\"}]}"), "UNKNOWN_VARIABLE", "added:x.1");
        assertWarn(v("FREE", "{\"blocks\":{\"v1.soul_rules\":{\"text\":\"{{ char }} {{Char}}\\n\"}}}"), "UNRENDERED_PLACEHOLDER", "block:v1.soul_rules");
    }

    @Test
    void editingHazardsWarn() {
        var def = PromptLabCatalog.mode("FREE");
        String stat = def.templates().get("v1.stat_system");
        assertTrue(stat.endsWith("\n\n"), "0c: 스탯 템플릿은 끝 빈 줄을 품는다");
        String trimmed = PromptLabJson.write(Map.of("blocks", Map.of("v1.stat_system", Map.of("text", stat.stripTrailing()))));
        assertWarn(v("FREE", trimmed), "TRAILING_NEWLINE_CHANGED", "block:v1.stat_system");

        // 그룹 첫 블록이 바뀜 → 앞 구분자 버려짐 + 빈 구분자 블록이 새 이웃에 붙음
        var moved = v("FREE", "{\"blocks\":{\"v1.soul_rules\":{\"order\":-1}}}");
        assertTrue(moved.ok());
        assertWarn(moved, "SEP_DROPPED_AS_FIRST", "block:v1.soul_rules");
        assertWarn(moved, "GLUED_EMPTY_SEP", "block:v1.expr_catalog");

        // 극장: 전부 sep "" — 블록을 끄면 다음 블록이 새 이웃에 붙는다
        assertWarn(v("THEATER_BATCH", "{\"blocks\":{\"th.inner_narration\":{\"enabled\":false}}}"), "GLUED_EMPTY_SEP", "block:th.scene_composition");
        // V2: sep "\n\n"이라 끄기는 경고 없음
        var story = v("STORY", "{\"blocks\":{\"v2.offscreen\":{\"enabled\":false}}}");
        assertTrue(story.ok() && story.warnings().isEmpty(), story.warnings().toString());

        assertWarn(v("FREE", "{\"blocks\":{\"v1.user_state\":{\"group\":\"M1\"}}}"), "CACHE_BUSTING_BLOCK", "block:v1.user_state");
        assertWarn(v("FREE", "{\"blocks\":{\"v1.soul_rules\":{\"conditions\":[\"event\"]}}}"), "CACHE_BUSTING_CONDITION", "block:v1.soul_rules");
        assertWarn(v("STORY", "{\"blocks\":{\"v2.opening\":{\"enabled\":false}}}"), "DEPENDENT_BLOCK", "block:v2.opening_reunion");
        assertWarn(v("FREE", "{\"blocks\":{\"v1.soul_rules\":{\"text\":\"a\\r\\nb\\n\"}}}"), "CR_IN_TEXT", "block:v1.soul_rules");
        assertWarn(v("FREE", "{\"blocks\":{\"v1.soul_rules\":{\"text\":\"\"}}}"), "EMPTY_TEXT", "block:v1.soul_rules");
    }

    @Test
    void addedBlockRules() {
        assertTrue(v("FREE", "{\"added\":[{\"id\":\"x.1700000000\",\"group\":\"D\",\"order\":12.5,\"sep\":\"\\n\\n\",\"text\":\"추가 {{char}}\",\"conditions\":[]}]}").ok());
        assertError(v("FREE", "{\"added\":[{\"id\":\"v1.soul_rules\",\"group\":\"D\",\"text\":\"a\"}]}"), "ADDED_ID", "added:v1.soul_rules");
        assertError(v("FREE", "{\"added\":[{\"id\":\"x.a\",\"group\":\"D\",\"text\":\"a\"},{\"id\":\"x.a\",\"group\":\"D\",\"text\":\"b\"}]}"), "ADDED_ID", "added:x.a");
        assertError(v("FREE", "{\"added\":[{\"id\":\"x.a\",\"text\":\"a\"}]}"), "UNKNOWN_GROUP", "added:x.a");
        assertError(v("FREE", "{\"added\":[{\"id\":\"x.a\",\"group\":\"D\",\"text\":\"  \"}]}"), "ADDED_TEXT", "added:x.a");
    }

    /** 시크릿 두 칸에 google 모델을 명시(일반 칸의 anthropic/* 모델이 시크릿으로 번지지 않게). */
    static final String SECRET_GOOGLE = "\"SECRET\":{\"openrouter\":{\"model\":\"google/gemini-3-flash-preview\"}},"
        + "\"SECRET_BOOST\":{\"openrouter\":{\"model\":\"google/gemini-3.1-pro-preview\"}}";

    @Test
    void slotRules() {
        assertError(v("FREE", "{\"slots\":{\"SECRET\":{\"claude\":{\"model\":\"claude-sonnet-5-5\"}}}}"), "SECRET_SLOT_CLAUDE", "slot:SECRET");
        assertError(v("STORY", "{\"slots\":{\"SECRET_BOOST\":{\"inherit\":\"NORMAL\",\"claude\":{\"effort\":\"low\"}}}}"), "SECRET_SLOT_CLAUDE", "slot:SECRET_BOOST");
        assertTrue(v("FREE", "{\"slots\":{\"SECRET\":{\"claude\":null,\"openrouter\":{\"temperature\":0.7}}}}").ok());
        assertError(v("THEATER_BATCH", "{\"slots\":{\"SECRET\":{\"openrouter\":{\"temperature\":0.7}}}}"), "UNKNOWN_SLOT", "slot:SECRET");

        // google_circuit은 google/* 모델만 — 라우팅을 안 정하면 코드 기본(서킷)이라 역시 오류
        assertError(v("FREE", "{\"slots\":{\"NORMAL\":{\"openrouter\":{\"model\":\"anthropic/claude-sonnet-4.5\"}}}}"), "GOOGLE_CIRCUIT_NON_GOOGLE", "slot:NORMAL");
        // 코드 기본값 미상: 기본 상속 칸(부스트)은 코드가 다른 모델을 둘 수 있으니 상속 모델로 오거부하지 않는다(리뷰 중-3)
        assertTrue(v("FREE", "{\"slots\":{\"NORMAL\":{\"openrouter\":{\"model\":\"anthropic/claude-sonnet-4.5\",\"routing\":\"openrouter_auto\"}},"
            + SECRET_GOOGLE + ",\"BOOST\":{\"openrouter\":{\"routing\":\"google_circuit\"}}}}").ok());
        // 명시 상속 사슬이 루트에 닿으면 확실 → 검사
        assertError(v("FREE", "{\"slots\":{\"NORMAL\":{\"openrouter\":{\"model\":\"anthropic/claude-sonnet-4.5\",\"routing\":\"openrouter_auto\"}},"
            + "\"BOOST\":{\"inherit\":\"NORMAL\",\"openrouter\":{\"routing\":\"google_circuit\"}}}}"), "GOOGLE_CIRCUIT_NON_GOOGLE", "slot:BOOST");
        // Claude 단계를 새로 두는 칸은 model 필수, 극장은 Claude 자체 불가(리뷰 중-1·중-2)
        assertError(v("FREE", "{\"slots\":{\"BOOST\":{\"claude\":{\"thinking\":\"adaptive\"}}}}"), "CLAUDE_MODEL_REQUIRED", "slot:BOOST");
        assertTrue(v("FREE", "{\"slots\":{\"NORMAL\":{\"claude\":{\"effort\":\"medium\"}}}}").ok(), "루트 칸 부분 변경은 허용");
        assertTrue(v("FREE", "{\"slots\":{\"BOOST\":{\"claude\":{\"model\":\"claude-opus-5\"}}}}").ok());
        assertError(v("THEATER_BATCH", "{\"slots\":{\"BOOST\":{\"claude\":{\"model\":\"claude-opus-5\"}}}}"), "CLAUDE_NOT_SUPPORTED", "slot:BOOST");
        assertError(PromptLabValidator.validateJson("FREE", "{\"slots\":{\"BOOST\":{\"claude\":{\"thinking\":\"adaptive\"}}}}",
            SlotResolverTest.codeDefaults()), "CLAUDE_MODEL_REQUIRED", "slot:BOOST");
        // [1b] 시크릿 칸에 anthropic/* 모델이 (기본 상속으로) 번지면 오류 — 시크릿 칸 모델을 따로 적으면 통과
        assertError(v("FREE", "{\"slots\":{\"NORMAL\":{\"openrouter\":{\"model\":\"anthropic/claude-sonnet-4.5\",\"routing\":\"openrouter_auto\"}}}}"),
            PromptLabValidator.SECRET_SLOT_MODEL, "slot:SECRET");
        assertError(PromptLabValidator.validateJson("FREE", "{\"slots\":{\"NORMAL\":{\"openrouter\":{\"model\":\"anthropic/claude-sonnet-4.5\",\"routing\":\"openrouter_auto\"}}}}",
            SlotResolverTest.codeDefaults()), PromptLabValidator.SECRET_SLOT_MODEL, "slot:SECRET");
        assertError(v("STORY", "{\"slots\":{\"SECRET_BOOST\":{\"openrouter\":{\"model\":\"Anthropic/claude-x\",\"routing\":\"openrouter_auto\"}}}}"),
            PromptLabValidator.SECRET_SLOT_MODEL, "slot:SECRET_BOOST");
        assertTrue(v("FREE", "{\"slots\":{\"NORMAL\":{\"openrouter\":{\"model\":\"anthropic/claude-sonnet-4.5\",\"routing\":\"openrouter_auto\"}},"
            + SECRET_GOOGLE + "}}").ok());
        assertTrue(v("FREE", "{\"slots\":{\"BOOST\":{\"openrouter\":{\"model\":\"google/gemini-3.1-pro-preview\",\"routing\":\"google_circuit\"}}}}").ok());

        // 자유 출력 계약(reasoning 첫 키) + Claude 사고 끔 = 오류, 스토리는 사고 끔 자체는 허용하되 높은 effort는 오류
        assertError(v("FREE", "{\"slots\":{\"NORMAL\":{\"claude\":{\"model\":\"claude-sonnet-5-5\",\"thinking\":\"disabled\"}}}}"), "CLAUDE_THINKING_OFF", "slot:NORMAL");
        assertTrue(v("STORY", "{\"slots\":{\"NORMAL\":{\"claude\":{\"model\":\"claude-sonnet-5-5\",\"thinking\":\"disabled\",\"effort\":\"low\"}}}}").ok());
        assertError(v("STORY", "{\"slots\":{\"NORMAL\":{\"claude\":{\"model\":\"claude-sonnet-5-5\",\"thinking\":\"disabled\",\"effort\":\"high\"}}}}"), "THINKING_OFF_HIGH_EFFORT", "slot:NORMAL");

        assertError(v("FREE", "{\"slots\":{\"NORMAL\":{\"inherit\":\"BOOST\"},\"BOOST\":{\"inherit\":\"NORMAL\"}}}"), "INHERIT_CYCLE", "slots");
        assertError(v("FREE", "{\"slots\":{\"BOOST\":{\"inherit\":\"BOOST\"}}}"), "INHERIT_CYCLE", "slots");
        assertError(v("FREE", "{\"slots\":{\"BOOST\":{\"inherit\":\"TURBO\"}}}"), "UNKNOWN_SLOT", "slot:BOOST");

        var bad = v("FREE", "{\"slots\":{\"NORMAL\":{\"claude\":{\"model\":\"anthropic/claude\",\"effort\":\"huge\",\"maxTokens\":10},"
            + "\"openrouter\":{\"model\":\"gemini\",\"temperature\":3.0,\"frequencyPenalty\":-3,\"maxTokens\":100,\"jsonMode\":\"xml\",\"reasoningEffort\":\"ultra\",\"routing\":\"x\"}}}}");
        assertTrue(bad.errors().size() >= 9, bad.errors().toString());
    }

    @Test
    void slotChecksUseCodeDefaultsWhenGiven() {
        // 코드 기본값을 알면 상속받은 모델까지 검사한다: 일반 칸 라우팅만 openrouter_auto로 바꿔도 모델은 google → 통과
        Map<String, EffectiveSlot> d = SlotResolverTest.codeDefaults();
        assertTrue(PromptLabValidator.validateJson("FREE", "{\"slots\":{\"NORMAL\":{\"openrouter\":{\"routing\":\"openrouter_auto\"}}}}", d).ok());
        // 코드값이 anthropic인 칸을 서킷으로 바꾸면 오류
        Map<String, EffectiveSlot> d2 = new LinkedHashMap<>(d);
        d2.put("BOOST", new EffectiveSlot(null, new OpenRouterStage("anthropic/claude-opus", 0.8, 0.3, 0.15, 6144, "object", null, "openrouter_auto")));
        assertError(PromptLabValidator.validateJson("FREE", "{\"slots\":{\"BOOST\":{\"openrouter\":{\"routing\":\"google_circuit\"}}}}", d2),
            "GOOGLE_CIRCUIT_NON_GOOGLE", "slot:BOOST");
    }

    @Test
    void cachePolicyRules() {
        assertTrue(v("FREE", "{\"cachePolicy\":{\"M1\":\"always\"}}").ok());
        assertError(v("FREE", "{\"cachePolicy\":{\"M1\":\"sometimes\"}}"), "INVALID_VALUE", "cachePolicy:M1");
        assertError(v("FREE", "{\"cachePolicy\":{\"D\":\"always\"}}"), "UNKNOWN_CACHE_GROUP", "cachePolicy:D");
        assertError(v("STORY", "{\"cachePolicy\":{\"M1\":\"never\"}}"), "UNKNOWN_CACHE_GROUP", "cachePolicy:M1");
    }

    @Test
    void strictJson() {
        assertError(v("FREE", "{\"slots\":{\"NORMAL\":{\"openrouter\":{\"temprature\":0.8}}}}"), "CONFIG_PARSE", "config");
        assertError(v("FREE", "{\"slots\":{\"NORMAL\":{\"openrouter\":{\"temperature\":\"0.8\"}}}}"), "CONFIG_PARSE", "config");
        assertError(v("FREE", "{\"blockz\":{}}"), "CONFIG_PARSE", "config");
        assertError(v("FREE", "{\"slots\":{\"NORMAL\":{\"mystery\":1}}}"), "CONFIG_PARSE", "config");
        assertError(v("FREE", "{\"blocks\":{\"v1.soul_rules\":{\"enabled\":false},\"v1.soul_rules\":{\"enabled\":true}}}"), "CONFIG_PARSE", "config");
        assertError(v("FREE", "not json"), "CONFIG_PARSE", "config");
        assertError(v("FREE", "{\"blocks\":{\"v1.soul_rules\":null}}"), "NULL_OVERRIDE", "block:v1.soul_rules");

        // "claude": null(명시) ↔ 키 없음(상속)은 왕복해도 구분된다
        PromptLabConfig cfg = PromptLabJson.parse("{\"slots\":{\"BOOST\":{\"inherit\":\"NORMAL\",\"claude\":null,\"openrouter\":{\"model\":\"google/gemini-3.1-pro-preview\"}},\"SECRET\":{\"openrouter\":{\"temperature\":0.5}}}}");
        assertTrue(cfg.slots().get("BOOST").claudeSet());
        assertNull(cfg.slots().get("BOOST").claude());
        assertFalse(cfg.slots().get("SECRET").claudeSet());
        String json = PromptLabJson.write(cfg);
        assertTrue(json.contains("\"claude\":null"), json);
        assertEquals(cfg, PromptLabJson.parse(json));
    }
    // ━━━━━━━━━━ [1단계 수리] 시크릿 모델 허용 목록 · maxTokens 하한 ━━━━━━━━━━

    @Test
    void secretSlot_modelAllowlist_closesMetaRouterHole() {
        Map<String, EffectiveSlot> d = SlotResolverTest.codeDefaults();
        // 메타 라우터는 접두 거부 목록(anthropic/)을 통과했다 — 허용 목록(google/)이면 오류(리뷰 중-4)
        assertError(PromptLabValidator.validateJson("FREE", "{\"slots\":{\"SECRET\":{\"openrouter\":{\"model\":\"openrouter/auto\",\"routing\":\"openrouter_auto\"}}}}", d),
            PromptLabValidator.SECRET_SLOT_MODEL, "slot:SECRET");
        assertError(PromptLabValidator.validateJson("STORY", "{\"slots\":{\"SECRET_BOOST\":{\"openrouter\":{\"model\":\"x-ai/grok-9\",\"routing\":\"openrouter_auto\"}}}}", d),
            PromptLabValidator.SECRET_SLOT_MODEL, "slot:SECRET_BOOST");
        // 허용 접두어(대소문자 무시)는 통과
        assertTrue(PromptLabValidator.validateJson("FREE", "{\"slots\":{\"SECRET\":{\"openrouter\":{\"model\":\"google/gemini-9\"}}}}", d).ok());
        assertTrue(SecretModelPolicy.DEFAULT.allows(" Google/Gemini-X "));
        // 설정이 시크릿 칸의 OpenRouter 단계를 안 바꾸면(코드 기본 단계) 판정하지 않는다 — 운영 .env 값은 믿는다
        Map<String, EffectiveSlot> nonGoogleCode = new LinkedHashMap<>(d);
        nonGoogleCode.put("SECRET", new EffectiveSlot(null, new OpenRouterStage("mistral/m-1", 0.8, 0.3, 0.15, 6144, "object", null, "openrouter_auto")));
        assertTrue(PromptLabValidator.validateJson("FREE", "{\"blocks\":{\"v1.soul_rules\":{\"enabled\":false}}}", nonGoogleCode).ok());
        // 설정값 허용 목록(PROMPT_LAB_SECRET_MODEL_PREFIXES) — 쉼표 구분, 다른 접두어 추가
        SecretModelPolicy custom = SecretModelPolicy.parse(" google/ , mistral/ ,");
        assertEquals(List.of("google/", "mistral/"), custom.prefixes());
        PromptLabConfig mistral = PromptLabJson.parse("{\"slots\":{\"SECRET\":{\"openrouter\":{\"model\":\"mistral/large\",\"routing\":\"openrouter_auto\"}}}}");
        assertTrue(PromptLabValidator.validate("FREE", mistral, d, custom).ok());
        assertFalse(PromptLabValidator.validate("FREE", mistral, d, SecretModelPolicy.DEFAULT).ok());
        // 빈 허용 목록 = 시크릿 칸 모델 변경 불가
        assertFalse(SecretModelPolicy.parse("").allows("google/gemini"));
        assertFalse(SecretModelPolicy.DEFAULT.allows(null));
        // 일반 칸은 허용 목록과 무관(시크릿 칸에 따로 적으면 통과)
        assertTrue(PromptLabValidator.validateJson("FREE", "{\"slots\":{\"NORMAL\":{\"openrouter\":{\"model\":\"openrouter/auto\",\"routing\":\"openrouter_auto\"}},"
            + SECRET_GOOGLE + "}}", d).ok());
    }

    @Test
    void chatSlots_maxTokensFloorIs2048_theaterKeeps256() {
        Map<String, EffectiveSlot> d = SlotResolverTest.codeDefaults();
        for (String mode : List.of("FREE", "STORY")) {
            assertError(PromptLabValidator.validateJson(mode, "{\"slots\":{\"NORMAL\":{\"openrouter\":{\"maxTokens\":1024}}}}", d),
                "INVALID_VALUE", "slot:NORMAL");
            assertError(PromptLabValidator.validateJson(mode, "{\"slots\":{\"NORMAL\":{\"claude\":{\"maxTokens\":2047}}}}", d),
                "INVALID_VALUE", "slot:NORMAL");
            assertTrue(PromptLabValidator.validateJson(mode, "{\"slots\":{\"NORMAL\":{\"openrouter\":{\"maxTokens\":2048},\"claude\":{\"maxTokens\":2048}}}}", d).ok());
        }
        // [3단계 · 리뷰 하-2] 극장 배치도 멀티씬 JSON — 하한 2048, 코드값 4000 미만은 경고
        assertError(v("THEATER_BATCH", "{\"slots\":{\"NORMAL\":{\"openrouter\":{\"maxTokens\":512}}}}"), "INVALID_VALUE", "slot:NORMAL");
        var low = v("THEATER_BATCH", "{\"slots\":{\"NORMAL\":{\"openrouter\":{\"maxTokens\":2048}}}}");
        assertTrue(low.ok());
        assertWarn(low, "THEATER_MAX_TOKENS_LOW", "slot:NORMAL");
    }

    @Test
    void theaterBoostDoesNotInheritNormalModel_noticeOnlyWhenBoostUnset() {
        // [리드 결정 중-1] BOOST는 NORMAL의 우선 해제·모델을 상속하지 않는다 — NORMAL만 칸 모델이면 "부스트 유저는 그대로" 안내
        Map<String, EffectiveSlot> d = new SlotCodeDefaults(new com.spring.aichat.config.ClaudeConsoleProperties("", null, null, null,
            null, null, null, null), new com.spring.aichat.service.payment.BoostModeResolver(ModelChainRequestIdentityTest.props("http://x")))
            .forMode("THEATER_BATCH");
        var normalOnly = PromptLabValidator.validateJson("THEATER_BATCH",
            "{\"slots\":{\"NORMAL\":{\"characterModelOverride\":true,\"openrouter\":{\"model\":\"openai/x\"}}}}", d);
        assertTrue(normalOnly.ok());
        assertEquals(Set.of(PromptLabValidator.THEATER_BOOST_KEEPS_CODE_MODEL + "@slot:BOOST"), codes(normalOnly.warnings()));
        assertTrue(normalOnly.warnings().get(0).message().contains("부스트 유저는 캐릭터/pro 모델 유지"));
        var both = PromptLabValidator.validateJson("THEATER_BATCH",
            "{\"slots\":{\"NORMAL\":{\"characterModelOverride\":true,\"openrouter\":{\"model\":\"openai/x\"}},"
                + "\"BOOST\":{\"characterModelOverride\":true,\"openrouter\":{\"model\":\"openai/y\"}}}}", d);
        assertTrue(both.warnings().isEmpty(), both.warnings().toString());
        // 실효값: BOOST 모델·우선 해제는 코드값, temperature·maxTokens는 상속
        var eff = SlotResolver.resolve("THEATER_BATCH", PromptLabJson.parse("{\"slots\":{\"NORMAL\":{\"characterModelOverride\":true,"
            + "\"openrouter\":{\"model\":\"openai/x\",\"temperature\":0.6,\"maxTokens\":5000}}}}").slots(), d);
        assertFalse(eff.get("BOOST").labModelWins());
        assertNull(eff.get("BOOST").openrouter().model());
        assertEquals(Boolean.FALSE, eff.get("BOOST").characterModelOverride());
        assertEquals(0.6, eff.get("BOOST").openrouter().temperature());
        assertEquals(5000, eff.get("BOOST").openrouter().maxTokens());
        // 명시 inherit는 관리자가 고른 것 — 부모 실효값 전부(모델 포함)
        var explicit = SlotResolver.resolve("THEATER_BATCH", PromptLabJson.parse("{\"slots\":{\"NORMAL\":{\"characterModelOverride\":true,"
            + "\"openrouter\":{\"model\":\"openai/x\"}},\"BOOST\":{\"inherit\":\"NORMAL\"}}}").slots(), d);
        assertTrue(explicit.get("BOOST").labModelWins());
    }

    // ━━━━━━━━━━ [3단계] 극장 배치 칸·블록 ━━━━━━━━━━

    @Test
    void theaterSlots_onlyModelTemperatureMaxTokens_capIs16384_noClaude() {
        Map<String, EffectiveSlot> d = new SlotCodeDefaults(new com.spring.aichat.config.ClaudeConsoleProperties("", null, null, null,
            null, null, null, null), new com.spring.aichat.service.payment.BoostModeResolver(ModelChainRequestIdentityTest.props("http://x")))
            .forMode("THEATER_BATCH");
        for (Map<String, EffectiveSlot> cd : Arrays.asList(null, d)) {
            String ok = "{\"slots\":{\"NORMAL\":{\"characterModelOverride\":true,\"openrouter\":{\"model\":\"openai/gpt-x\","
                + "\"temperature\":1.1,\"maxTokens\":16384}}}}";
            var r = PromptLabValidator.validateJson("THEATER_BATCH", ok, cd);
            assertTrue(r.ok(), r.errors().toString());
            // 모델이 이긴다 — NORMAL 경고 없음, BOOST는 "부스트 유저 그대로" 안내만(리드 결정 중-1)
            assertEquals(Set.of(PromptLabValidator.THEATER_BOOST_KEEPS_CODE_MODEL + "@slot:BOOST"), codes(r.warnings()), r.warnings().toString());
            assertError(PromptLabValidator.validateJson("THEATER_BATCH",
                "{\"slots\":{\"NORMAL\":{\"openrouter\":{\"maxTokens\":16385}}}}", cd), "INVALID_VALUE", "slot:NORMAL");
            for (String f : List.of("\"frequencyPenalty\":0.1", "\"presencePenalty\":0.1", "\"jsonMode\":\"object\"",
                "\"reasoningEffort\":\"low\"", "\"routing\":\"openrouter_auto\""))
                assertError(PromptLabValidator.validateJson("THEATER_BATCH", "{\"slots\":{\"BOOST\":{\"openrouter\":{" + f + "}}}}", cd),
                    "THEATER_FIELD_UNSUPPORTED", "slot:BOOST");
            assertError(PromptLabValidator.validateJson("THEATER_BATCH", "{\"slots\":{\"NORMAL\":{\"claude\":null}}}", cd),
                "CLAUDE_NOT_SUPPORTED", "slot:NORMAL");
            // google_circuit 규칙은 극장에 없다(서킷 미사용 경로) — 비 google 모델도 오류가 아니다
            assertTrue(PromptLabValidator.validateJson("THEATER_BATCH",
                "{\"slots\":{\"NORMAL\":{\"characterModelOverride\":true,\"openrouter\":{\"model\":\"anthropic/x\"}}}}", cd).ok());
            // 모델만 적고 우선 해제가 꺼져 있으면 경고(BOOST도 상속받아 경고) / 우선 해제만 켜고 모델이 없으면 경고
            var ignored = PromptLabValidator.validateJson("THEATER_BATCH", "{\"slots\":{\"NORMAL\":{\"openrouter\":{\"model\":\"openai/x\"}}}}", cd);
            assertTrue(ignored.ok());
            assertWarn(ignored, "THEATER_MODEL_IGNORED", "slot:NORMAL");
            assertWarn(PromptLabValidator.validateJson("THEATER_BATCH", "{\"slots\":{\"BOOST\":{\"characterModelOverride\":true}}}", cd),
                "THEATER_OVERRIDE_NO_MODEL", "slot:BOOST");
        }
        // 자유·스토리에는 우선 해제 옵션이 없다
        for (String mode : List.of("FREE", "STORY"))
            assertError(v(mode, "{\"slots\":{\"NORMAL\":{\"characterModelOverride\":true}}}"), "CHARACTER_MODEL_OVERRIDE_UNSUPPORTED", "slot:NORMAL");
        // 해석: 불리언만
        assertError(v("THEATER_BATCH", "{\"slots\":{\"NORMAL\":{\"characterModelOverride\":\"yes\"}}}"), "CONFIG_PARSE", "config");
    }

    @Test
    void theaterTrigger_cannotBeDisabledMovedConditionedOrBlank_textEditable() {
        assertError(v("THEATER_BATCH", "{\"blocks\":{\"th.trigger\":{\"enabled\":false}}}"), "THEATER_TRIGGER_REQUIRED", "block:th.trigger");
        assertError(v("THEATER_BATCH", "{\"blocks\":{\"th.trigger\":{\"group\":\"D\"}}}"), "THEATER_TRIGGER_REQUIRED", "block:th.trigger");
        assertError(v("THEATER_BATCH", "{\"blocks\":{\"th.trigger\":{\"text\":\"  \"}}}"), "THEATER_TRIGGER_REQUIRED", "block:th.trigger");
        assertTrue(v("THEATER_BATCH", "{\"blocks\":{\"th.trigger\":{\"text\":\"{{char}}의 다음 배치를 만들어라.\"}}}").ok());
        // 잠금: 출력 형식·분기점은 본문·끄기 불가, 최근 씬 기억(SLOT)은 끌 수 있다
        assertError(v("THEATER_BATCH", "{\"blocks\":{\"th.output_format\":{\"text\":\"x\"}}}"), "LOCKED_BLOCK", "block:th.output_format");
        assertError(v("THEATER_BATCH", "{\"blocks\":{\"th.branch_point\":{\"enabled\":false}}}"), "LOCKED_BLOCK", "block:th.branch_point");
        assertTrue(v("THEATER_BATCH", "{\"blocks\":{\"th.recent_scenes\":{\"enabled\":false}}}").ok());
        assertError(v("THEATER_BATCH", "{\"blocks\":{\"th.recent_scenes\":{\"text\":\"x\"}}}"), "TEXT_ON_SLOT", "block:th.recent_scenes");
        // 추가 블록은 유저 메시지(U)에도 붙일 수 있다
        assertTrue(v("THEATER_BATCH", "{\"added\":[{\"id\":\"x.u\",\"group\":\"U\",\"text\":\"추가 지시\"}]}").ok());
    }
}
