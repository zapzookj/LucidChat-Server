package com.spring.aichat.service.promptlab;

import com.spring.aichat.service.promptlab.PromptLabConfig.ClaudeStage;
import com.spring.aichat.service.promptlab.PromptLabConfig.EffectiveSlot;
import com.spring.aichat.service.promptlab.PromptLabConfig.OpenRouterStage;
import com.spring.aichat.service.promptlab.PromptLabConfig.SlotConfig;

import java.util.*;
import java.util.function.Function;

/**
 * [프롬프트 실험실 1a · stage1 spec §2 칸 상속] 토글 칸 실효값 계산 — 순수 함수(상태·부수효과 없음).
 *
 * <p>입력: 설정의 칸 오버라이드 {@code C(s)} + 운영 코드의 칸 기본값 {@code D(s)}(1b가 properties·서비스 상수로 만든다).
 *
 * <ol>
 *   <li><b>명시 상속</b>({@code inherit: P}): {@code E(s) = E(P) ⊕ C(s)} — 부모 칸 실효값 위에 그대로 덮어쓴다.</li>
 *   <li><b>기본 상속</b>(inherit 없음, 기본 부모 P가 있는 칸 — BOOST←NORMAL, SECRET←NORMAL, SECRET_BOOST←BOOST):
 *       필드마다 "코드가 이 칸을 부모와 다르게 두는 값"({@code D(s).f ≠ D(P).f})은 코드값을, 아니면 부모 실효값을 따른다.
 *       그다음 {@code C(s)}를 덮는다. → 설정이 하나도 없으면 {@code E(s) = D(s)}(바이트 동일), 일반 칸의 변경은
 *       코드가 같게 두던 필드만 자식에게 번진다(예: 일반 칸 온도 변경 → 시크릿 칸도 같이, 일반 칸 Claude 변경 → 부스트는 여전히 Claude 없음).</li>
 *   <li><b>루트 칸</b>(NORMAL, inherit 없음): {@code E = D(NORMAL) ⊕ C(NORMAL)}.</li>
 *   <li><b>시크릿 계열</b>(SECRET·SECRET_BOOST): 결과에서 Claude 단계를 <b>항상</b> 제거한다(명시 claude는 검증기가 거부).</li>
 * </ol>
 * 덮어쓰기 {@code ⊕}: {@code "claude": null}(명시) = Claude 단계 제거, claude 객체 = 필드 병합(부모에 없으면 그대로 추가),
 * openrouter 객체 = 필드 병합. 필드 null = 상속. 상속 순환은 {@link IllegalArgumentException}.
 */
public final class SlotResolver {

    private SlotResolver() {}

    /**
     * @param codeDefaults 칸별 코드 기본값. null이거나 칸이 빠져 있으면 {@link EffectiveSlot#UNKNOWN}(검증기 전용 — 코드값 미상).
     */
    public static Map<String, EffectiveSlot> resolve(String mode, Map<String, SlotConfig> slots,
                                                     Map<String, EffectiveSlot> codeDefaults) {
        PromptLabCatalog.ModeDef def = PromptLabCatalog.mode(mode);
        if (def == null) throw new IllegalArgumentException("unknown mode: " + mode);
        Map<String, SlotConfig> cfg = slots == null ? Map.of() : slots;
        Function<String, EffectiveSlot> d = s -> {
            EffectiveSlot v = codeDefaults == null ? null : codeDefaults.get(s);
            return v == null ? EffectiveSlot.UNKNOWN : v;
        };
        Map<String, EffectiveSlot> memo = new LinkedHashMap<>();
        for (String s : def.slots()) resolveOne(def, s, cfg, d, memo, new LinkedHashSet<>());
        Map<String, EffectiveSlot> out = new LinkedHashMap<>();
        for (String s : def.slots()) out.put(s, memo.get(s));
        return Collections.unmodifiableMap(out);
    }

    private static EffectiveSlot resolveOne(PromptLabCatalog.ModeDef def, String slot, Map<String, SlotConfig> cfg,
                                            Function<String, EffectiveSlot> d, Map<String, EffectiveSlot> memo,
                                            Set<String> visiting) {
        EffectiveSlot done = memo.get(slot);
        if (done != null) return done;
        if (!def.slots().contains(slot)) throw new IllegalArgumentException("unknown slot: " + slot);
        if (!visiting.add(slot)) throw new IllegalArgumentException("inherit cycle: " + String.join(" → ", visiting) + " → " + slot);

        SlotConfig c = cfg.get(slot);
        EffectiveSlot base;
        if (c != null && c.inherit() != null) {
            base = resolveOne(def, c.inherit(), cfg, d, memo, visiting);
        } else {
            String parent = def.defaultParents().get(slot);
            base = parent == null ? d.apply(slot)
                : inheritWithCodeDelta(resolveOne(def, parent, cfg, d, memo, visiting), d.apply(parent), d.apply(slot));
            if (parent != null && PromptLabCatalog.THEATER_BATCH.equals(def.mode()))
                base = withoutTheaterModel(base, d.apply(slot));
        }
        EffectiveSlot e = overlay(base, c);
        if (def.secretSlots().contains(slot)) e = new EffectiveSlot(null, e.openrouter(), e.characterModelOverride());
        visiting.remove(slot);
        memo.put(slot, e);
        return e;
    }

    /**
     * [3단계 · 리드 결정 중-1] 극장 배치 기본 상속(BOOST ← NORMAL)은 모델 선택(characterModelOverride·openrouter.model)을 물려받지 않는다 —
     * 부스트는 유료 기능이라 NORMAL 실험 모델이 부스트 유저에게 조용히 번지면 종전 경로(캐릭터 모델, 없으면 pro)가 강등된다.
     * 그 두 값은 자식 칸 코드값(모델 null = 리졸버, 우선 해제 false)으로 되돌린다. temperature·maxTokens는 그대로 상속한다.
     * 명시 {@code inherit: "NORMAL"}은 관리자가 고른 것이라 이 규칙을 타지 않는다(부모 실효값 전부).
     */
    static EffectiveSlot withoutTheaterModel(EffectiveSlot inherited, EffectiveSlot childCode) {
        OpenRouterStage o = inherited.openrouter();
        OpenRouterStage or = new OpenRouterStage(childCode.openrouter().model(), o.temperature(), o.frequencyPenalty(),
            o.presencePenalty(), o.maxTokens(), o.jsonMode(), o.reasoningEffort(), o.routing());
        return new EffectiveSlot(inherited.claude(), or, childCode.characterModelOverride());
    }

    /** 기본 상속: 코드가 자식을 부모와 다르게 두는 필드는 코드값, 같게 두는 필드는 부모 실효값. */
    static EffectiveSlot inheritWithCodeDelta(EffectiveSlot parentEffective, EffectiveSlot parentCode, EffectiveSlot childCode) {
        ClaudeStage claude;
        boolean parentHas = parentCode.claude() != null;
        boolean childHas = childCode.claude() != null;
        if (parentHas != childHas) claude = childCode.claude();          // 코드가 Claude 단계 유무를 다르게 둔다 → 코드값
        else if (!childHas) claude = parentEffective.claude();          // 둘 다 없음 → 부모가 설정으로 추가했으면 따라감
        else if (parentEffective.claude() == null) claude = null;       // 부모 설정이 Claude를 뺐다 → 따라감
        else {
            ClaudeStage pe = parentEffective.claude(), pc = parentCode.claude(), cc = childCode.claude();
            claude = new ClaudeStage(
                pick(pe.model(), pc.model(), cc.model()),
                pick(pe.thinking(), pc.thinking(), cc.thinking()),
                pick(pe.effort(), pc.effort(), cc.effort()),
                pick(pe.maxTokens(), pc.maxTokens(), cc.maxTokens()));
        }
        OpenRouterStage pe = parentEffective.openrouter(), pc = parentCode.openrouter(), cc = childCode.openrouter();
        OpenRouterStage or = new OpenRouterStage(
            pick(pe.model(), pc.model(), cc.model()),
            pick(pe.temperature(), pc.temperature(), cc.temperature()),
            pick(pe.frequencyPenalty(), pc.frequencyPenalty(), cc.frequencyPenalty()),
            pick(pe.presencePenalty(), pc.presencePenalty(), cc.presencePenalty()),
            pick(pe.maxTokens(), pc.maxTokens(), cc.maxTokens()),
            pick(pe.jsonMode(), pc.jsonMode(), cc.jsonMode()),
            pick(pe.reasoningEffort(), pc.reasoningEffort(), cc.reasoningEffort()),
            pick(pe.routing(), pc.routing(), cc.routing()));
        // [3단계] 극장 배치 캐릭터 모델 우선 해제 — 다른 필드와 같은 규칙(코드가 같게 두면 부모 실효값을 따른다)
        Boolean cmo = pick(parentEffective.characterModelOverride(), parentCode.characterModelOverride(),
            childCode.characterModelOverride());
        return new EffectiveSlot(claude, or, cmo);
    }

    private static <T> T pick(T parentEffective, T parentCode, T childCode) {
        return Objects.equals(parentCode, childCode) ? parentEffective : childCode;
    }

    /** 칸 설정 덮어쓰기 — null 필드는 base 유지. */
    static EffectiveSlot overlay(EffectiveSlot base, SlotConfig c) {
        if (c == null) return base;
        ClaudeStage claude = base.claude();
        if (c.claudeSet()) {
            ClaudeStage o = c.claude();
            if (o == null) claude = null;
            else if (claude == null) claude = o;
            else claude = new ClaudeStage(
                or(o.model(), claude.model()), or(o.thinking(), claude.thinking()),
                or(o.effort(), claude.effort()), or(o.maxTokens(), claude.maxTokens()));
        }
        OpenRouterStage b = base.openrouter();
        OpenRouterStage o = c.openrouter();
        OpenRouterStage or = o == null ? b : new OpenRouterStage(
            or(o.model(), b.model()), or(o.temperature(), b.temperature()),
            or(o.frequencyPenalty(), b.frequencyPenalty()), or(o.presencePenalty(), b.presencePenalty()),
            or(o.maxTokens(), b.maxTokens()), or(o.jsonMode(), b.jsonMode()),
            or(o.reasoningEffort(), b.reasoningEffort()), or(o.routing(), b.routing()));
        return new EffectiveSlot(claude, or, or(c.characterModelOverride(), base.characterModelOverride()));
    }

    private static <T> T or(T override, T base) {
        return override != null ? override : base;
    }
}
