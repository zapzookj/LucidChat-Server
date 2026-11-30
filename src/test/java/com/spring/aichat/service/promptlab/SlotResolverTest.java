package com.spring.aichat.service.promptlab;

import com.spring.aichat.service.promptlab.PromptLabConfig.*;
import org.junit.jupiter.api.Test;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/** [프롬프트 실험실 1a] 칸 상속 해석기 — 설정 없음 = 코드값, 기본 상속의 코드 차이 보존, 명시 상속, 시크릿 Claude 제거, 순환. */
class SlotResolverTest {

    static final ClaudeStage SONNET = new ClaudeStage("claude-sonnet-5-5", "adaptive", "low", 6144);
    static final OpenRouterStage FLASH = new OpenRouterStage("google/gemini-3-flash", 0.8, 0.3, 0.15, 6144, "object", null, "google_circuit");
    static final OpenRouterStage PRO = new OpenRouterStage("google/gemini-3.1-pro-preview", 0.8, 0.3, 0.15, 6144, "object", null, "google_circuit");

    /** 현행 자유 모드 모양: 일반 = Sonnet → Flash, 부스트 = Pro 직행, 시크릿 = 일반의 OpenRouter 단계, 시크릿+부스트 = 부스트. */
    static Map<String, EffectiveSlot> codeDefaults() {
        Map<String, EffectiveSlot> d = new LinkedHashMap<>();
        d.put("NORMAL", new EffectiveSlot(SONNET, FLASH));
        d.put("BOOST", new EffectiveSlot(null, PRO));
        d.put("SECRET", new EffectiveSlot(null, FLASH));
        d.put("SECRET_BOOST", new EffectiveSlot(null, PRO));
        return d;
    }

    private static Map<String, EffectiveSlot> resolve(String json) {
        return SlotResolver.resolve("FREE", PromptLabJson.parse(json).slots(), codeDefaults());
    }

    @Test
    void noConfigEqualsCodeDefaults() {
        assertEquals(codeDefaults(), SlotResolver.resolve("FREE", Map.of(), codeDefaults()));
        assertEquals(codeDefaults(), resolve("{}"));
    }

    @Test
    void normalChangesPropagateOnlyWhereCodeKeepsSlotsEqual() {
        var e = resolve("{\"slots\":{\"NORMAL\":{\"openrouter\":{\"temperature\":0.5,\"model\":\"google/gemini-x\"},\"claude\":{\"model\":\"claude-opus-5\"}}}}");
        for (String s : List.of("NORMAL", "BOOST", "SECRET", "SECRET_BOOST"))
            assertEquals(0.5, e.get(s).openrouter().temperature(), s + " 온도는 모든 칸이 같았으니 번진다");
        assertEquals("google/gemini-x", e.get("NORMAL").openrouter().model());
        assertEquals("google/gemini-x", e.get("SECRET").openrouter().model(), "시크릿 = 일반의 OpenRouter 단계");
        assertEquals(PRO.model(), e.get("BOOST").openrouter().model(), "부스트는 코드가 다른 모델을 둔다");
        assertEquals(PRO.model(), e.get("SECRET_BOOST").openrouter().model());
        assertEquals("claude-opus-5", e.get("NORMAL").claude().model());
        assertEquals("adaptive", e.get("NORMAL").claude().thinking(), "claude 필드 병합");
        assertNull(e.get("BOOST").claude(), "코드상 부스트는 Claude 없음 — 일반 칸 Claude 변경이 번지지 않는다");
        assertNull(e.get("SECRET").claude());
        assertNull(e.get("SECRET_BOOST").claude());
    }

    @Test
    void explicitInheritIsLiteralParentEffectiveValue() {
        // 명세 예시: 부스트 = 일반 상속 + Claude 제거 + Pro 모델 → 현행 부스트와 같다
        var spec = resolve("{\"slots\":{\"BOOST\":{\"inherit\":\"NORMAL\",\"claude\":null,\"openrouter\":{\"model\":\"google/gemini-3.1-pro-preview\"}}}}");
        assertEquals(codeDefaults().get("BOOST"), spec.get("BOOST"));
        // 명시 상속은 부모 실효값 그대로 — Claude 단계도 따라온다
        var literal = resolve("{\"slots\":{\"BOOST\":{\"inherit\":\"NORMAL\",\"openrouter\":{\"temperature\":0.9}}}}");
        assertEquals(SONNET, literal.get("BOOST").claude());
        assertEquals(FLASH.model(), literal.get("BOOST").openrouter().model());
        assertEquals(0.9, literal.get("BOOST").openrouter().temperature());
        assertNull(literal.get("SECRET_BOOST").claude(), "시크릿+부스트는 상속 결과에서도 Claude 제거");
    }

    @Test
    void secretSlotsAlwaysDropClaude() {
        var e = resolve("{\"slots\":{\"SECRET\":{\"inherit\":\"NORMAL\"},\"BOOST\":{\"claude\":{\"model\":\"claude-opus-5\",\"thinking\":\"adaptive\",\"effort\":\"high\",\"maxTokens\":8192}}}}");
        assertNull(e.get("SECRET").claude());
        assertEquals(FLASH, e.get("SECRET").openrouter());
        assertEquals("claude-opus-5", e.get("BOOST").claude().model(), "부스트에 Claude 추가");
        assertNull(e.get("SECRET_BOOST").claude(), "부스트를 상속해도 시크릿+부스트는 Claude 없음");
    }

    @Test
    void claudeNullRemovesStageAndChildrenFollow() {
        var e = resolve("{\"slots\":{\"NORMAL\":{\"claude\":null}}}");
        assertNull(e.get("NORMAL").claude());
        assertEquals(codeDefaults().get("BOOST"), e.get("BOOST"));
    }

    @Test
    void cyclesAndUnknownSlotsThrow() {
        assertThrows(IllegalArgumentException.class, () -> resolve("{\"slots\":{\"NORMAL\":{\"inherit\":\"SECRET\"}}}"));
        assertThrows(IllegalArgumentException.class, () -> resolve("{\"slots\":{\"BOOST\":{\"inherit\":\"TURBO\"}}}"));
        assertThrows(IllegalArgumentException.class, () -> SlotResolver.resolve("NOPE", Map.of(), null));
    }

    @Test
    void unknownCodeDefaultsResolveConfigOnly() {
        var e = SlotResolver.resolve("THEATER_BATCH", PromptLabJson.parse("{\"slots\":{\"NORMAL\":{\"openrouter\":{\"temperature\":0.9}}}}").slots(), null);
        assertEquals(List.of("NORMAL", "BOOST"), new ArrayList<>(e.keySet()));
        assertEquals(0.9, e.get("BOOST").openrouter().temperature());
        assertNull(e.get("BOOST").openrouter().model(), "코드값 미상 = null(1b가 코드 기본값으로 채운다)");
    }
}
