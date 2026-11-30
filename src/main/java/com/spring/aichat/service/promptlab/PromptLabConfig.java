package com.spring.aichat.service.promptlab;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonValue;
import com.fasterxml.jackson.databind.JsonNode;

import java.util.*;

/**
 * [프롬프트 실험실 1a · stage1 spec §2] 모드 설정 = 서버 기본 구성 대비 <b>오버라이드만</b>. 버전 행의 {@code config_json}.
 *
 * <pre>
 * blocks      id → 블록 오버라이드(필드 모두 선택, 없으면 기본값)
 * added       추가된 직접 쓰기 블록(id는 "x." 접두)
 * slots       토글 칸(NORMAL·BOOST·SECRET·SECRET_BOOST / 극장 NORMAL·BOOST) → 모델 체인 오버라이드
 *             (극장 칸만 characterModelOverride: true면 칸 모델이 캐릭터 llm_model_name보다 우선 — 기본 false = 현행)
 * cachePolicy FREE 전용 {"M1": legacy|always|never}
 * </pre>
 * 빈 설정({@code {}})은 오버라이드 0개 = 서버 기본 구성 그대로다(적용기가 중립 — 테스트로 고정).
 * JSON 해석은 {@link PromptLabJson}(모르는 필드 = 오류)으로만 한다.
 */
@JsonInclude(JsonInclude.Include.NON_EMPTY)
public record PromptLabConfig(
    Map<String, BlockOverride> blocks,
    List<AddedBlock> added,
    Map<String, SlotConfig> slots,
    Map<String, String> cachePolicy
) {

    public PromptLabConfig {
        blocks = blocks == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(blocks));
        added = added == null ? List.of() : List.copyOf(added);
        slots = slots == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(slots));
        cachePolicy = cachePolicy == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(cachePolicy));
    }

    public static PromptLabConfig empty() {
        return new PromptLabConfig(null, null, null, null);
    }

    /** FREE 고정 system(M1) 캐시 정책 — 설정에 없으면 null(= 현행 legacy 규칙). */
    public String m1CachePolicy() {
        return cachePolicy.get("M1");
    }

    /**
     * 블록 오버라이드. {@code order}는 정렬 키(실수, 기본값 = 기본 목록 인덱스, 같으면 기본 순서),
     * {@code text}는 TEXT 블록 전용 템플릿(조립기 TEXT_TEMPLATES와 같은 {@code {{변수}}} 문법),
     * {@code conditions}는 축 AND("!" 접두 = 부정) — 코드 조건 <b>위에 추가로</b> 걸린다.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record BlockOverride(Boolean enabled, String group, Double order, String sep, String text,
                                List<String> conditions) {
        public BlockOverride {
            conditions = conditions == null ? null : List.copyOf(conditions);
        }
    }

    /** 추가 직접 쓰기 블록. sep 생략 시 "\n\n", order 생략 시 맨 뒤, enabled 생략 시 켜짐. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record AddedBlock(String id, Boolean enabled, String group, Double order, String sep, String text,
                             List<String> conditions) {
        public AddedBlock {
            conditions = conditions == null ? null : List.copyOf(conditions);
        }
    }

    /** Claude 단계 오버라이드. null 필드 = 상속(부모 칸 또는 코드 기본값). */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record ClaudeStage(String model, String thinking, String effort, Integer maxTokens) {}

    /** OpenRouter 단계 오버라이드. null 필드 = 상속. routing: google_circuit | openrouter_auto. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record OpenRouterStage(String model, Double temperature, Double frequencyPenalty, Double presencePenalty,
                                  Integer maxTokens, String jsonMode, String reasoningEffort, String routing) {}

    /**
     * 토글 칸 1개. {@code "claude": null}(명시)은 "Claude 단계 없음", 키가 없으면 상속이라 둘을 구분해야 한다 —
     * 그래서 레코드가 아니라 JsonNode 위임 생성자 + {@link JsonValue}로 직렬화한다.
     */
    public static final class SlotConfig {
        public static final String CHARACTER_MODEL_OVERRIDE = "characterModelOverride";
        private static final Set<String> FIELDS = Set.of("inherit", "claude", "openrouter", CHARACTER_MODEL_OVERRIDE);

        private final String inherit;
        private final boolean claudeSet;
        private final ClaudeStage claude;
        private final OpenRouterStage openrouter;
        /** [3단계] 극장 배치 전용 — true면 칸 openrouter.model이 캐릭터 llm_model_name보다 우선. null = 상속. */
        private final Boolean characterModelOverride;

        public SlotConfig(String inherit, boolean claudeSet, ClaudeStage claude, OpenRouterStage openrouter) {
            this(inherit, claudeSet, claude, openrouter, null);
        }

        public SlotConfig(String inherit, boolean claudeSet, ClaudeStage claude, OpenRouterStage openrouter,
                          Boolean characterModelOverride) {
            this.inherit = inherit;
            this.claudeSet = claudeSet || claude != null;
            this.claude = claude;
            this.openrouter = openrouter;
            this.characterModelOverride = characterModelOverride;
        }

        @JsonCreator(mode = JsonCreator.Mode.DELEGATING)
        static SlotConfig fromJson(JsonNode node) {
            if (node == null || node.isNull()) return null;
            if (!node.isObject()) throw new IllegalArgumentException("slot must be an object");
            node.fieldNames().forEachRemaining(f -> {
                if (!FIELDS.contains(f)) throw new IllegalArgumentException("unknown slot field: " + f);
            });
            JsonNode inheritNode = node.get("inherit");
            String inherit = inheritNode == null || inheritNode.isNull() ? null : inheritNode.asText();
            if (inheritNode != null && !inheritNode.isNull() && !inheritNode.isTextual())
                throw new IllegalArgumentException("inherit must be a string");
            boolean claudeSet = node.has("claude");
            ClaudeStage claude = PromptLabJson.convert(node.get("claude"), ClaudeStage.class);
            OpenRouterStage openrouter = PromptLabJson.convert(node.get("openrouter"), OpenRouterStage.class);
            JsonNode cmo = node.get(CHARACTER_MODEL_OVERRIDE);
            if (cmo != null && !cmo.isNull() && !cmo.isBoolean())
                throw new IllegalArgumentException(CHARACTER_MODEL_OVERRIDE + " must be a boolean");
            Boolean override = cmo == null || cmo.isNull() ? null : cmo.booleanValue();
            return new SlotConfig(inherit, claudeSet, claude, openrouter, override);
        }

        @JsonValue
        Map<String, Object> toJson() {
            Map<String, Object> m = new LinkedHashMap<>();
            if (inherit != null) m.put("inherit", inherit);
            if (claudeSet) m.put("claude", claude);
            if (openrouter != null) m.put("openrouter", openrouter);
            if (characterModelOverride != null) m.put(CHARACTER_MODEL_OVERRIDE, characterModelOverride);
            return m;
        }

        public String inherit() { return inherit; }
        /** 설정에 claude 키가 있는지(값이 null이어도 true = "Claude 단계 없음"). */
        public boolean claudeSet() { return claudeSet; }
        public ClaudeStage claude() { return claude; }
        public OpenRouterStage openrouter() { return openrouter; }
        /** [3단계] 극장 배치 캐릭터 모델 우선 해제(null = 상속). */
        public Boolean characterModelOverride() { return characterModelOverride; }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof SlotConfig s)) return false;
            return claudeSet == s.claudeSet && Objects.equals(inherit, s.inherit)
                && Objects.equals(claude, s.claude) && Objects.equals(openrouter, s.openrouter)
                && Objects.equals(characterModelOverride, s.characterModelOverride);
        }

        @Override
        public int hashCode() {
            return Objects.hash(inherit, claudeSet, claude, openrouter, characterModelOverride);
        }

        @Override
        public String toString() {
            return "SlotConfig" + toJson();
        }
    }

    /**
     * 칸의 실효값 — {@code claude == null}이면 Claude 단계 없음. 필드 null = 코드 기본값(1b가 채운다).
     * {@code characterModelOverride}: [3단계] 극장 배치 칸만 의미가 있다(true = 칸 모델이 캐릭터 모델보다 우선, 그 밖 = 현행 리졸버).
     * 자유·스토리는 항상 null.
     */
    public record EffectiveSlot(ClaudeStage claude, OpenRouterStage openrouter, Boolean characterModelOverride) {
        public static final EffectiveSlot UNKNOWN = new EffectiveSlot(null,
            new OpenRouterStage(null, null, null, null, null, null, null, null));

        public EffectiveSlot {
            if (openrouter == null) openrouter = new OpenRouterStage(null, null, null, null, null, null, null, null);
        }

        public EffectiveSlot(ClaudeStage claude, OpenRouterStage openrouter) {
            this(claude, openrouter, null);
        }

        /** 극장 배치: 칸 모델이 실제 요청 모델인지(우선 해제가 켜져 있고 모델이 적혀 있음). */
        public boolean labModelWins() {
            return Boolean.TRUE.equals(characterModelOverride) && openrouter.model() != null && !openrouter.model().isBlank();
        }
    }
}
