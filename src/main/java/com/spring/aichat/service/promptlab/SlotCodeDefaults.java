package com.spring.aichat.service.promptlab;

import com.spring.aichat.config.ClaudeConsoleProperties;
import com.spring.aichat.external.ClaudeChatStreamClient;
import com.spring.aichat.external.ClaudeChatStreamClient.ClaudeCall;
import com.spring.aichat.service.payment.BoostModeResolver;
import com.spring.aichat.service.promptlab.PromptLabConfig.ClaudeStage;
import com.spring.aichat.service.promptlab.PromptLabConfig.EffectiveSlot;
import com.spring.aichat.service.promptlab.PromptLabConfig.OpenRouterStage;
import org.springframework.stereotype.Component;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static com.spring.aichat.service.promptlab.PromptLabCatalog.*;

/**
 * [프롬프트 실험실 1b · stage1 spec §2·§5] 토글 칸의 <b>운영 코드 기본값</b> {@code D(s)} — 설정이 없을 때 지금 코드가 쓰는 값 그대로.
 *
 * <table>
 *   <tr><th>칸</th><th>Claude 단계</th><th>OpenRouter 단계</th></tr>
 *   <tr><td>NORMAL</td><td>claude-console.model · 사고=null(모델명 규칙: Haiku만 disabled) · effort · maxTokens=모드값</td>
 *       <td>openai.model</td></tr>
 *   <tr><td>BOOST</td><td>claude-console.boost-model(공란이면 <b>없음</b>) · boost-effort</td><td>openai.pro-model</td></tr>
 *   <tr><td>SECRET</td><td>없음</td><td>openai.model</td></tr>
 *   <tr><td>SECRET_BOOST</td><td>없음</td><td>openai.pro-model</td></tr>
 * </table>
 * OpenRouter 공통: temperature 0.8 · frequency 0.3 · presence 0.15 · json_object · reasoning 없음 · google_circuit(AI Studio→Vertex 서킷).
 * maxTokens: FREE 6144 / STORY 8192 (Claude는 여기에 사고 여유분 +4096 — {@link ClaudeChatStreamClient}가 붙인다).
 * <p>[3단계] 극장 배치(THEATER_BATCH) NORMAL·BOOST: Claude 없음 · OpenRouter {@code completeJson} — model = null(= TheaterModelResolver 결과,
 * 캐릭터 llm_model_name 우선) · temperature 0.9 · maxTokens 4000 · json_object · 패널티·reasoning·routing 없음 ·
 * characterModelOverride = false. 잘림 재시도(상한 16384)는 클라이언트 규칙 그대로.
 *
 * <p>properties는 불변 레코드라 기동 시 한 번 계산한다.
 */
@Component
public class SlotCodeDefaults {

    public static final int FREE_MAX_TOKENS = 6144;
    public static final int STORY_MAX_TOKENS = 8192;
    public static final double TEMPERATURE = 0.8;
    public static final double FREQUENCY_PENALTY = 0.3;
    public static final double PRESENCE_PENALTY = 0.15;
    public static final String JSON_OBJECT = "object";
    public static final String JSON_NONE = "none";

    private final ClaudeConsoleProperties claudeProps;
    private final Map<String, Map<String, EffectiveSlot>> byMode;
    /** [1단계 수리 · 중-4] 시크릿 칸 OpenRouter 모델 허용 목록(검증기·런타임 공용). */
    private final SecretModelPolicy secretPolicy;

    /** 테스트용 — 시크릿 허용 목록은 기본값(google/). */
    public SlotCodeDefaults(ClaudeConsoleProperties claudeProps, BoostModeResolver boostModeResolver) {
        this(claudeProps, boostModeResolver, SecretModelPolicy.DEFAULT_PREFIXES);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public SlotCodeDefaults(ClaudeConsoleProperties claudeProps, BoostModeResolver boostModeResolver,
                            @org.springframework.beans.factory.annotation.Value(
                                "${prompt-lab.secret-allowed-model-prefixes:" + SecretModelPolicy.DEFAULT_PREFIXES + "}")
                            String secretModelPrefixes) {
        this.claudeProps = claudeProps;
        Map<String, Map<String, EffectiveSlot>> m = new LinkedHashMap<>();
        m.put(FREE, compute(FREE_MAX_TOKENS, claudeProps, boostModeResolver.resolveModel(false), boostModeResolver.resolveModel(true)));
        m.put(STORY, compute(STORY_MAX_TOKENS, claudeProps, boostModeResolver.resolveModel(false), boostModeResolver.resolveModel(true)));
        m.put(THEATER_BATCH, theater());
        this.byMode = Collections.unmodifiableMap(m);
        this.secretPolicy = SecretModelPolicy.parse(secretModelPrefixes);
    }

    /** 모드의 칸별 코드 기본값(자유·스토리 4칸, [3단계] 극장 배치 NORMAL·BOOST). 모르는 모드는 null. */
    public Map<String, EffectiveSlot> forMode(String mode) {
        return mode == null ? null : byMode.get(mode);
    }

    /** 시크릿 칸 OpenRouter 모델 허용 목록. */
    public SecretModelPolicy secretPolicy() {
        return secretPolicy;
    }

    /**
     * 칸 실효 체인이 코드 기본값과 다른지 — Claude 단계는 호출 파라미터({@link #claudeCall}, 사고 null = 모델명 규칙으로 정규화)로,
     * OpenRouter 단계는 값 그대로 비교한다.
     */
    public boolean chainDiffersFromCode(String mode, String slot, EffectiveSlot eff) {
        Map<String, EffectiveSlot> d = forMode(mode);
        EffectiveSlot code = d == null ? null : d.get(slot);
        if (code == null || eff == null) return eff != code;
        // [3단계] 극장 배치: 요청을 바꾸는 값만 — (칸 모델이 이기면 그 모델, temperature, maxTokens). 우선 해제가 꺼진 칸의 모델은 무시된다.
        if (THEATER_BATCH.equals(mode)) return !theaterRequestKey(eff).equals(theaterRequestKey(code));
        return !java.util.Objects.equals(claudeCall(mode, slot, eff), claudeCall(mode, slot, code))
            || !java.util.Objects.equals(eff.openrouter(), code.openrouter());
    }

    /**
     * 설정의 칸 실효 체인이 코드 기본값과 다른 칸(모드의 칸 순서). 해석 실패·코드값 미상이면 모든 칸(보수적).
     */
    public java.util.List<String> slotsDifferingFromCode(String mode, PromptLabConfig cfg) {
        PromptLabCatalog.ModeDef def = PromptLabCatalog.mode(mode);
        if (def == null) return java.util.List.of();
        Map<String, EffectiveSlot> d = forMode(mode);
        if (d == null) return def.slots();
        Map<String, EffectiveSlot> eff;
        try {
            eff = SlotResolver.resolve(mode, cfg == null ? Map.of() : cfg.slots(), d);
        } catch (RuntimeException e) {
            return def.slots();
        }
        java.util.List<String> out = new java.util.ArrayList<>();
        for (String slot : def.slots()) if (chainDiffersFromCode(mode, slot, eff.get(slot))) out.add(slot);
        return out;
    }

    /** 설정이 프롬프트(블록·추가 블록·캐시 정책)를 바꾸는지 — 바꾸면 모든 칸이 그 프롬프트를 쓴다. */
    public static boolean changesPrompt(PromptLabConfig cfg) {
        return cfg != null && (!cfg.blocks().isEmpty() || !cfg.added().isEmpty() || !cfg.cachePolicy().isEmpty());
    }

    /** 모드별 기본 maxTokens(V1 6144 / V2 8192). 모르는 모드는 FREE 값. */
    public static int defaultMaxTokens(String mode) {
        return STORY.equals(mode) ? STORY_MAX_TOKENS : FREE_MAX_TOKENS;
    }

    /** 칸 결정: (시크릿, 부스트) → NORMAL·BOOST·SECRET·SECRET_BOOST. */
    public static String slotOf(boolean secret, boolean boost) {
        if (secret) return boost ? SECRET_BOOST : SECRET;
        return boost ? BOOST : NORMAL;
    }

    /**
     * 칸 실효값의 Claude 단계 → 호출 파라미터. 칸에 Claude가 없거나 모델이 비었으면 null.
     * 비어 있는 필드(코드상 Claude가 없던 칸에 설정이 model만 적어 추가한 경우)는 지금 코드 규칙으로 채운다:
     * 사고 = 모델명 규칙, effort = 부스트 칸이면 boost-effort 아니면 effort, maxTokens = 모드 기본값.
     */
    public ClaudeCall claudeCall(String mode, String slot, EffectiveSlot eff) {
        ClaudeStage cl = eff == null ? null : eff.claude();
        if (cl == null || cl.model() == null || cl.model().isBlank()) return null;
        boolean boostSlot = BOOST.equals(slot) || SECRET_BOOST.equals(slot);
        String effort = cl.effort() != null ? cl.effort() : boostSlot ? claudeProps.boostEffort() : claudeProps.effort();
        int maxTokens = cl.maxTokens() != null ? cl.maxTokens() : defaultMaxTokens(mode);
        return new ClaudeCall(cl.model(), cl.thinking(), effort, maxTokens);
    }

    // ━━━━━━━━━━ [3단계] 극장 배치 ━━━━━━━━━━

    /** 극장 배치 코드값(TheaterBatchGenerator.invokeLlm의 리터럴 4000 / 0.9). */
    public static final int THEATER_MAX_TOKENS = com.spring.aichat.service.theater.TheaterBatchGenerator.BATCH_MAX_TOKENS;
    public static final double THEATER_TEMPERATURE = com.spring.aichat.service.theater.TheaterBatchGenerator.BATCH_TEMPERATURE;
    /** 극장 배치 maxTokens 상한 — OpenRouterClient 잘림 재시도 상한(16384)과 같다(그 위로 올리면 재시도 예산이 오히려 줄어든다). */
    public static final int THEATER_MAX_TOKENS_CAP = 16_384;

    static Map<String, EffectiveSlot> theater() {
        OpenRouterStage or = new OpenRouterStage(null, THEATER_TEMPERATURE, null, null, THEATER_MAX_TOKENS, JSON_OBJECT, null, null);
        Map<String, EffectiveSlot> m = new LinkedHashMap<>();
        m.put(NORMAL, new EffectiveSlot(null, or, false));
        m.put(BOOST, new EffectiveSlot(null, or, false));
        return Collections.unmodifiableMap(m);
    }

    /** 극장 배치 요청을 정하는 칸 값 — [칸 모델(이길 때만), temperature, maxTokens]. */
    static List<Object> theaterRequestKey(EffectiveSlot e) {
        return java.util.Arrays.asList(e.labModelWins() ? e.openrouter().model() : null, e.openrouter().temperature(),
            e.openrouter().maxTokens());
    }

    /**
     * 극장 배치 실제 요청값 — 모델 = 칸 모델이 이기면(characterModelOverride·model) 그것, 아니면 {@code codeModel}(리졸버 결과),
     * maxTokens·temperature = 칸 값(없으면 코드값).
     */
    public record TheaterParams(String model, int maxTokens, double temperature, boolean labModel) {}

    public static TheaterParams theaterParams(EffectiveSlot eff, String codeModel) {
        OpenRouterStage or = eff == null ? null : eff.openrouter();
        boolean labModel = eff != null && eff.labModelWins();
        return new TheaterParams(labModel ? or.model() : codeModel,
            or != null && or.maxTokens() != null ? or.maxTokens() : THEATER_MAX_TOKENS,
            or != null && or.temperature() != null ? or.temperature() : THEATER_TEMPERATURE, labModel);
    }

    static Map<String, EffectiveSlot> compute(int maxTokens, ClaudeConsoleProperties c, String model, String proModel) {
        ClaudeStage normalClaude = claude(c.model(), c.effort(), maxTokens);
        ClaudeStage boostClaude = claude(c.boostModel(), c.boostEffort(), maxTokens);
        Map<String, EffectiveSlot> m = new LinkedHashMap<>();
        m.put(NORMAL, new EffectiveSlot(normalClaude, openRouter(model, maxTokens)));
        m.put(BOOST, new EffectiveSlot(boostClaude, openRouter(proModel, maxTokens)));
        m.put(SECRET, new EffectiveSlot(null, openRouter(model, maxTokens)));
        m.put(SECRET_BOOST, new EffectiveSlot(null, openRouter(proModel, maxTokens)));
        return Collections.unmodifiableMap(m);
    }

    private static ClaudeStage claude(String model, String effort, int maxTokens) {
        if (model == null || model.isBlank()) return null;   // 공란 = 이 토글은 Claude를 건너뛴다
        // thinking은 null = "모델명 규칙"(Haiku만 disabled). 값을 박아 두면 설정이 모델만 Haiku로 바꿨을 때 부모의 adaptive를
        // 물려받아 규칙이 깨진다. ClaudeCall이 호출 시 규칙을 적용하므로 요청 바이트는 같다.
        return new ClaudeStage(model, null, effort, maxTokens);
    }

    private static OpenRouterStage openRouter(String model, int maxTokens) {
        return new OpenRouterStage(model, TEMPERATURE, FREQUENCY_PENALTY, PRESENCE_PENALTY, maxTokens, JSON_OBJECT, null,
            PromptLabValidator.ROUTING_GOOGLE_CIRCUIT);
    }
}
