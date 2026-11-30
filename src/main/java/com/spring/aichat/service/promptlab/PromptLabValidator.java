package com.spring.aichat.service.promptlab;

import com.spring.aichat.service.promptlab.PromptLabCatalog.BlockDef;
import com.spring.aichat.service.promptlab.PromptLabCatalog.ModeDef;
import com.spring.aichat.service.promptlab.PromptLabConfig.*;

import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * [프롬프트 실험실 1a · stage1 spec §2·§3 · docs/67 §2-5-1] 정적 검증 — 저장 게이트의 1단계이자, 기동·교체 시 라이브 설정을
 * 다시 검사하는 기준(오류가 있으면 그 모드는 코드 경로로 강등). 순수 함수.
 *
 * <p><b>오류</b>(저장 불가): 모르는 모드·블록·그룹·축·칸·변수, 잠금 블록 변경(같은 그룹 안 순서만 허용), SLOT 본문 변경,
 * 시크릿 칸 Claude, Gemini가 아닌 모델에 google_circuit, 자유 출력 계약(reasoning 키)에 Claude 사고 끔, 사고 끔 + 높은 effort,
 * 값 범위, 상속 순환, 추가 블록 id 규칙, 빈 그룹.
 * <p><b>경고</b>(저장 가능, 화면에 표시): 템플릿 앞뒤 개행 변경(예: v1.stat_system 끝 빈 줄 — 0c 보고서), 그룹 첫 블록이 바뀌어
 * 앞 구분자가 버려짐, 빈 구분자 블록의 앞 이웃이 바뀜(본문이 붙을 수 있음 — V1·극장), 캐시 그룹에 턴마다 바뀌는 블록/조건,
 * 오프닝 없이 재회 문단만 남음, 절대 안 들어가는 조건, CR 문자, 렌더되지 않는 {@code {{…}}} 표기, 빈 본문.
 */
public final class PromptLabValidator {

    private PromptLabValidator() {}

    public static final String ERROR = "ERROR";
    public static final String WARN = "WARN";

    public static final Set<String> CLAUDE_THINKING = Set.of("adaptive", "disabled");
    /** Claude effort — 현행 코드가 쓰는 low|medium|high와 max. [확인필요] 그 밖의 값은 1c 게이트 핑으로 실측 후 추가. */
    public static final Set<String> CLAUDE_EFFORT = Set.of("low", "medium", "high", "max");
    public static final Set<String> JSON_MODES = Set.of("object", "none");
    /** OpenRouter reasoning.effort. [확인필요] 모델별 지원 범위는 1c 핑으로 확인. */
    public static final Set<String> REASONING_EFFORTS = Set.of("none", "minimal", "low", "medium", "high");
    public static final String ROUTING_GOOGLE_CIRCUIT = "google_circuit";
    public static final String ROUTING_OPENROUTER_AUTO = "openrouter_auto";
    public static final Set<String> ROUTINGS = Set.of(ROUTING_GOOGLE_CIRCUIT, ROUTING_OPENROUTER_AUTO);
    /** 현행 코드의 OpenRouter 단계는 모든 칸이 서킷 라우팅이다(코드 기본값 미상일 때의 가정). */
    public static final String CODE_DEFAULT_ROUTING = ROUTING_GOOGLE_CIRCUIT;
    public static final Set<String> CACHE_POLICIES = Set.of("legacy", "always", "never");

    static final int MAX_TEXT = 50_000;
    static final int MAX_TOTAL_TEXT = 300_000;
    static final int MAX_ADDED = 50;
    static final int MAX_SEP = 100;
    static final Pattern ADDED_ID = Pattern.compile("^x\\.[A-Za-z0-9_-]{1,60}$");
    /** 렌더러({@code CharacterPromptAssembler.renderTemplate})와 같은 변수 문법. */
    static final Pattern VARIABLE = Pattern.compile("\\{\\{([a-z_]+)\\}\\}");
    /** 렌더러가 치환하지 않는 비슷한 표기({@code {{ char }}}, {@code {{Char}}} …). */
    private static final Pattern LOOSE_PLACEHOLDER = Pattern.compile("\\{\\{[^{}]{0,40}\\}\\}");

    public record Issue(String severity, String code, String target, String message) {}

    public record Result(List<Issue> errors, List<Issue> warnings) {
        public Result {
            errors = List.copyOf(errors);
            warnings = List.copyOf(warnings);
        }

        public boolean ok() {
            return errors.isEmpty();
        }

        public String summary() {
            return errors.stream().map(i -> i.code() + "@" + i.target()).toList().toString();
        }
    }

    /** 원문 JSON 검증 — 해석 실패도 오류 1건으로 돌려준다. */
    public static Result validateJson(String mode, String json, Map<String, EffectiveSlot> codeDefaults) {
        PromptLabConfig cfg;
        try {
            cfg = PromptLabJson.parse(json);
        } catch (IllegalArgumentException e) {
            return new Result(List.of(new Issue(ERROR, "CONFIG_PARSE", "config", e.getMessage())), List.of());
        }
        return validate(mode, cfg, codeDefaults);
    }

    /** 시크릿 허용 목록 = 기본값(google/). 운영 경로는 {@link #validate(String, PromptLabConfig, Map, SecretModelPolicy)}로 설정값을 넘긴다. */
    public static Result validate(String mode, PromptLabConfig cfg, Map<String, EffectiveSlot> codeDefaults) {
        return validate(mode, cfg, codeDefaults, SecretModelPolicy.DEFAULT);
    }

    /** 채팅 칸(자유·스토리) maxTokens 하한 — 멀티씬 JSON이 잘리면 매 턴 파싱 실패다(통합 리뷰 상-1). */
    static final int CHAT_MIN_MAX_TOKENS = 2048;
    /** 그 밖 하한(현재 해당 모드 없음 — 극장 배치도 멀티씬 JSON이라 2048, 리뷰 하-2). */
    static final int OTHER_MIN_MAX_TOKENS = 256;

    static int minMaxTokens(ModeDef def) {
        return PromptLabCatalog.FREE.equals(def.mode()) || PromptLabCatalog.STORY.equals(def.mode())
            || PromptLabCatalog.THEATER_BATCH.equals(def.mode()) ? CHAT_MIN_MAX_TOKENS : OTHER_MIN_MAX_TOKENS;
    }

    /**
     * @param codeDefaults 칸별 코드 기본값(1b 제공). null이면 코드값이 필요한 검사(상속받은 모델의 google_circuit 등)는 건너뛴다.
     * @param secretPolicy 시크릿 칸 OpenRouter 모델 허용 목록(null = 기본값)
     */
    public static Result validate(String mode, PromptLabConfig cfg, Map<String, EffectiveSlot> codeDefaults,
                                  SecretModelPolicy secretPolicy) {
        SecretModelPolicy policy = secretPolicy == null ? SecretModelPolicy.DEFAULT : secretPolicy;
        Ctx c = new Ctx();
        ModeDef def = PromptLabCatalog.mode(mode);
        if (def == null) {
            c.err("UNKNOWN_MODE", "config", "모르는 모드: " + mode + " (허용: " + PromptLabCatalog.modes() + ")");
            return c.result();
        }
        if (cfg == null) {
            c.err("CONFIG_NULL", "config", "설정이 비어 있다");
            return c.result();
        }
        int[] totalText = {0};
        validateBlocks(def, cfg, c, totalText);
        validateAdded(def, cfg, c, totalText);
        if (totalText[0] > MAX_TOTAL_TEXT)
            c.err("TEXT_TOO_LONG", "config", "본문 합계 " + totalText[0] + "자 > " + MAX_TOTAL_TEXT);
        if (c.errors.isEmpty()) layoutWarnings(def, cfg, c);
        validateSlots(def, cfg, codeDefaults, policy, c);
        validateCachePolicy(def, cfg, c);
        return c.result();
    }

    // ━━━━━━━━━━ 블록 ━━━━━━━━━━

    private static void validateBlocks(ModeDef def, PromptLabConfig cfg, Ctx c, int[] totalText) {
        for (Map.Entry<String, BlockOverride> e : cfg.blocks().entrySet()) {
            String id = e.getKey();
            String target = "block:" + id;
            BlockDef b = def.block(id);
            if (b == null) {
                c.err("UNKNOWN_BLOCK", target, "이 모드에 없는 블록 id");
                continue;
            }
            BlockOverride ov = e.getValue();
            if (ov == null) {
                c.err("NULL_OVERRIDE", target, "오버라이드가 null — 바꿀 게 없으면 키를 빼라");
                continue;
            }
            if (b.locked()) {
                if (Boolean.FALSE.equals(ov.enabled())) c.err("LOCKED_BLOCK", target, "잠금 블록은 끌 수 없다");
                if (ov.group() != null && !ov.group().equals(b.group()))
                    c.err("LOCKED_BLOCK", target, "잠금 블록은 메시지 그룹을 옮길 수 없다(같은 그룹 안 순서만 가능)");
                if (ov.conditions() != null && !ov.conditions().isEmpty())
                    c.err("LOCKED_BLOCK", target, "잠금 블록에는 조건을 걸 수 없다");
                if (ov.sep() != null && !ov.sep().equals(b.sep()))
                    c.err("LOCKED_BLOCK", target, "잠금 블록의 앞 구분자는 바꿀 수 없다");
                if (ov.text() != null) c.err("LOCKED_BLOCK", target, "잠금 블록의 본문은 바꿀 수 없다");
            }
            if (ov.text() != null && !b.isText())
                c.err("TEXT_ON_SLOT", target, "자동 채움(SLOT) 블록은 본문을 바꿀 수 없다 — 직접 쓰기(TEXT) 블록만");
            if (ov.group() != null && !def.groups().contains(ov.group()))
                c.err("UNKNOWN_GROUP", target, "모르는 메시지 그룹: " + ov.group() + " (허용: " + def.groups() + ")");
            checkOrder(ov.order(), target, c);
            checkSep(ov.sep(), target, c);
            checkConditions(def, ov.conditions(), target, c);
            if (ov.text() != null && b.isText() && !b.locked()) {
                totalText[0] += ov.text().length();
                checkText(def, ov.text(), def.templates().get(id), target, c);
            }
            String group = ov.group() != null ? ov.group() : b.group();
            if (def.cachedGroup() != null && def.cachedGroup().equals(group) && !b.group().equals(group) && !b.isText())
                c.warn("CACHE_BUSTING_BLOCK", target, "자동 채움 블록을 캐시 대상 메시지(" + group + ")로 옮겼다 — 턴마다 본문이 바뀌면 Claude 캐시가 매 턴 깨진다");
            checkCacheConditions(def, group, ov.conditions(), target, c);
        }
        if (PromptLabCatalog.THEATER_BATCH.equals(def.mode())) {
            // [3단계] user 트리거는 유저 메시지 전부다 — 끄거나 다른 메시지로 옮기거나 비우면 빈 user 메시지가 나간다
            BlockOverride trig = cfg.blocks().get(PromptLabCatalog.TH_TRIGGER);
            String target = "block:" + PromptLabCatalog.TH_TRIGGER;
            if (trig != null && Boolean.FALSE.equals(trig.enabled()))
                c.err("THEATER_TRIGGER_REQUIRED", target, "극장 배치 user 트리거는 끌 수 없다(본문은 바꿀 수 있다)");
            if (trig != null && trig.group() != null && !PromptLabCatalog.GROUP_THEATER_USER.equals(trig.group()))
                c.err("THEATER_TRIGGER_REQUIRED", target, "극장 배치 user 트리거는 유저 메시지(U) 밖으로 옮길 수 없다");
            if (trig != null && trig.conditions() != null && !trig.conditions().isEmpty())
                c.err("THEATER_TRIGGER_REQUIRED", target, "극장 배치 user 트리거에는 조건을 걸 수 없다");
            if (trig != null && trig.text() != null && trig.text().isBlank())
                c.err("THEATER_TRIGGER_REQUIRED", target, "극장 배치 user 트리거 본문이 비었다");
        }
        if (PromptLabCatalog.STORY.equals(def.mode())) {
            BlockOverride opening = cfg.blocks().get("v2.opening");
            BlockOverride reunion = cfg.blocks().get("v2.opening_reunion");
            boolean openingOff = opening != null && Boolean.FALSE.equals(opening.enabled());
            boolean reunionOff = reunion != null && Boolean.FALSE.equals(reunion.enabled());
            if (openingOff && !reunionOff)
                c.warn("DEPENDENT_BLOCK", "block:v2.opening_reunion", "오프닝 지시(v2.opening)를 껐는데 재회 문단만 남는다 — 함께 끄는 것을 권장");
        }
    }

    // ━━━━━━━━━━ 추가 블록 ━━━━━━━━━━

    private static void validateAdded(ModeDef def, PromptLabConfig cfg, Ctx c, int[] totalText) {
        if (cfg.added().size() > MAX_ADDED) c.err("TOO_MANY_ADDED", "config", "추가 블록은 " + MAX_ADDED + "개까지");
        Set<String> seen = new HashSet<>();
        int i = 0;
        for (AddedBlock a : cfg.added()) {
            String target = "added:" + (a == null || a.id() == null ? "#" + i : a.id());
            i++;
            if (a == null) {
                c.err("NULL_ADDED", target, "추가 블록이 null");
                continue;
            }
            if (a.id() == null || !ADDED_ID.matcher(a.id()).matches())
                c.err("ADDED_ID", target, "추가 블록 id는 'x.' + 영숫자·_·- 1~60자");
            else if (def.block(a.id()) != null) c.err("ADDED_ID", target, "기본 블록 id와 겹친다");
            else if (!seen.add(a.id())) c.err("ADDED_ID", target, "추가 블록 id 중복");
            if (a.group() == null || !def.groups().contains(a.group()))
                c.err("UNKNOWN_GROUP", target, "추가 블록의 메시지 그룹이 없거나 모른다: " + a.group() + " (허용: " + def.groups() + ")");
            checkOrder(a.order(), target, c);
            checkSep(a.sep(), target, c);
            checkConditions(def, a.conditions(), target, c);
            if (a.text() == null || a.text().isBlank()) {
                c.err("ADDED_TEXT", target, "추가 블록 본문이 비었다");
            } else {
                totalText[0] += a.text().length();
                checkText(def, a.text(), null, target, c);
            }
            if (a.group() != null) checkCacheConditions(def, a.group(), a.conditions(), target, c);
        }
    }

    // ━━━━━━━━━━ 공통 필드 검사 ━━━━━━━━━━

    private static void checkOrder(Double order, String target, Ctx c) {
        if (order != null && (order.isNaN() || order.isInfinite() || Math.abs(order) > 1_000_000))
            c.err("INVALID_ORDER", target, "order는 ±1,000,000 안의 유한한 수");
    }

    private static void checkSep(String sep, String target, Ctx c) {
        if (sep == null) return;
        if (sep.length() > MAX_SEP) c.err("INVALID_SEP", target, "구분자는 " + MAX_SEP + "자까지");
        else if (!sep.isBlank()) c.warn("NON_WHITESPACE_SEP", target, "구분자에 공백·개행 아닌 문자가 있다 — 본문은 text로 쓰는 것을 권장");
    }

    private static void checkConditions(ModeDef def, List<String> conditions, String target, Ctx c) {
        if (conditions == null) return;
        Set<String> pos = new HashSet<>(), neg = new HashSet<>();
        for (String cond : conditions) {
            if (cond == null || cond.isBlank()) {
                c.err("UNKNOWN_AXIS", target, "빈 조건");
                continue;
            }
            boolean negate = cond.startsWith("!");
            String axis = negate ? cond.substring(1) : cond;
            if (!def.axes().contains(axis)) {
                c.err("UNKNOWN_AXIS", target, "모르는 조건 축: " + cond + " (허용: " + (def.axes().isEmpty() ? "없음" : def.axes()) + ", 부정은 '!' 접두)");
                continue;
            }
            (negate ? neg : pos).add(axis);
        }
        for (String axis : pos) {
            if (neg.contains(axis)) c.warn("NEVER_PRESENT", target, "'" + axis + "'와 '!" + axis + "'를 함께 걸어 이 블록은 절대 들어가지 않는다");
        }
    }

    private static void checkCacheConditions(ModeDef def, String group, List<String> conditions, String target, Ctx c) {
        if (conditions == null || def.cachedGroup() == null || !def.cachedGroup().equals(group)) return;
        for (String cond : conditions) {
            if (cond == null) continue;
            String axis = cond.startsWith("!") ? cond.substring(1) : cond;
            if (def.perTurnAxes().contains(axis))
                c.warn("CACHE_BUSTING_CONDITION", target, "캐시 대상 메시지(" + group + ")의 블록에 턴마다 바뀌는 축 '" + axis + "' 조건 — 바뀌는 턴마다 Claude 캐시가 깨진다");
        }
    }

    /**
     * TEXT 본문 검사. 허용 변수 = 모드 변수 + (오버라이드면) 기본 템플릿에 이미 글자 그대로 있던 {@code {{…}}}(렌더러가 원래도 그대로 두던 것).
     */
    private static void checkText(ModeDef def, String text, String defaultTemplate, String target, Ctx c) {
        if (text.length() > MAX_TEXT) c.err("TEXT_TOO_LONG", target, "본문 " + text.length() + "자 > " + MAX_TEXT);
        if (text.isEmpty()) c.warn("EMPTY_TEXT", target, "본문이 빈 문자열이면 블록이 빠진다 — 끄려면 enabled:false를 쓰는 것을 권장");
        if (text.indexOf('\r') >= 0) c.warn("CR_IN_TEXT", target, "본문에 CR(\\r) 문자가 있다 — 기본 템플릿은 LF만 쓴다");
        Set<String> literal = new HashSet<>();
        if (defaultTemplate != null) {
            Matcher dm = VARIABLE.matcher(defaultTemplate);
            while (dm.find()) if (!def.variables().contains(dm.group(1))) literal.add(dm.group(1));
        }
        Set<String> unknown = new LinkedHashSet<>();
        Matcher m = VARIABLE.matcher(text);
        while (m.find()) {
            String key = m.group(1);
            if (!def.variables().contains(key) && !literal.contains(key)) unknown.add("{{" + key + "}}");
        }
        if (!unknown.isEmpty())
            c.err("UNKNOWN_VARIABLE", target, "모르는 변수 " + unknown + " (이 모드에서 쓸 수 있는 변수: " + vars(def) + ")");
        Matcher loose = LOOSE_PLACEHOLDER.matcher(text);
        Set<String> unrendered = new LinkedHashSet<>();
        while (loose.find()) {
            String token = loose.group();
            if (!VARIABLE.matcher(token).matches() && (defaultTemplate == null || !defaultTemplate.contains(token)))
                unrendered.add(token);
        }
        if (!unrendered.isEmpty())
            c.warn("UNRENDERED_PLACEHOLDER", target, unrendered + "는 변수로 치환되지 않고 글자 그대로 나간다(변수는 소문자 {{name}})");
        if (defaultTemplate != null) {
            int dl = leadingNewlines(defaultTemplate), dt = trailingNewlines(defaultTemplate);
            int nl = leadingNewlines(text), nt = trailingNewlines(text);
            if (dt != nt)
                c.warn("TRAILING_NEWLINE_CHANGED", target, "기본 템플릿은 끝 개행 " + dt + "개, 수정본은 " + nt
                    + "개 — 이 블록의 끝 개행이 다음 블록과의 이음을 맡는다(다음 블록과 붙거나 빈 줄이 늘어난다)");
            if (dl != nl)
                c.warn("LEADING_NEWLINE_CHANGED", target, "기본 템플릿은 앞 개행 " + dl + "개, 수정본은 " + nl + "개");
        }
    }

    private static String vars(ModeDef def) {
        return def.variables().stream().map(v -> "{{" + v + "}}").toList().toString();
    }

    static int trailingNewlines(String s) {
        int n = 0;
        for (int i = s.length() - 1; i >= 0 && s.charAt(i) == '\n'; i--) n++;
        return n;
    }

    static int leadingNewlines(String s) {
        int n = 0;
        while (n < s.length() && s.charAt(n) == '\n') n++;
        return n;
    }

    // ━━━━━━━━━━ 배치(순서·그룹) 위험 ━━━━━━━━━━

    /** 정적 배치(코드 조건은 모두 참으로 가정)를 기본 배치와 비교해 구분자 위험을 경고한다. */
    private static void layoutWarnings(ModeDef def, PromptLabConfig cfg, Ctx c) {
        List<PromptLabAssembler.Placed> placed = PromptLabAssembler.layout(def, cfg);
        for (String group : def.groups()) {
            List<BlockDef> defaults = def.blocks().stream().filter(b -> b.group().equals(group)).toList();
            List<PromptLabAssembler.Placed> now = placed.stream().filter(p -> p.group().equals(group)).toList();
            if (now.isEmpty()) {
                c.err("EMPTY_GROUP", "group:" + group, "메시지 그룹 " + group + "에 켜진 블록이 없다(빈 system 메시지)");
                continue;
            }
            PromptLabAssembler.Placed first = now.get(0);
            if (!defaults.isEmpty() && !first.id().equals(defaults.get(0).id()) && !first.sep().isEmpty())
                c.warn("SEP_DROPPED_AS_FIRST", target(first), "이 블록이 " + group + " 그룹의 첫 블록이 되어 앞 구분자 "
                    + quote(first.sep()) + "가 버려진다");
            for (int k = 1; k < now.size(); k++) {
                PromptLabAssembler.Placed p = now.get(k);
                if (!p.sep().isEmpty()) continue;
                String before = now.get(k - 1).id();
                String defaultBefore = null;
                for (int j = 1; j < defaults.size(); j++)
                    if (defaults.get(j).id().equals(p.id())) defaultBefore = defaults.get(j - 1).id();
                if (!before.equals(defaultBefore))
                    c.warn("GLUED_EMPTY_SEP", target(p), "앞 구분자가 빈 블록의 앞 이웃이 " + before
                        + "(으)로 바뀌었다 — 앞 블록이 개행으로 끝나지 않으면 본문이 붙는다(필요하면 sep에 개행을 넣어라)");
            }
        }
    }

    private static String target(PromptLabAssembler.Placed p) {
        return (p.added() ? "added:" : "block:") + p.id();
    }

    private static String quote(String sep) {
        return "\"" + sep.replace("\n", "\\n") + "\"";
    }

    // ━━━━━━━━━━ 토글 칸 ━━━━━━━━━━

    private static void validateSlots(ModeDef def, PromptLabConfig cfg, Map<String, EffectiveSlot> codeDefaults,
                                      SecretModelPolicy policy, Ctx c) {
        boolean structural = true;
        for (Map.Entry<String, SlotConfig> e : cfg.slots().entrySet()) {
            String slot = e.getKey();
            String target = "slot:" + slot;
            if (!def.slots().contains(slot)) {
                c.err("UNKNOWN_SLOT", target, "이 모드에 없는 토글 칸 (허용: " + def.slots() + ")");
                structural = false;
                continue;
            }
            SlotConfig sc = e.getValue();
            if (sc == null) {
                c.err("NULL_SLOT", target, "칸 설정이 null — 바꿀 게 없으면 키를 빼라");
                structural = false;
                continue;
            }
            if (sc.inherit() != null && !def.slots().contains(sc.inherit())) {
                c.err("UNKNOWN_SLOT", target, "상속 대상 칸을 모른다: " + sc.inherit());
                structural = false;
            }
            if (def.secretSlots().contains(slot) && sc.claude() != null)
                c.err("SECRET_SLOT_CLAUDE", target, "시크릿 칸에는 Claude 단계를 둘 수 없다(성인 수위 텍스트는 Anthropic 경로 금지)");
            if (!def.claudeAllowed() && sc.claudeSet())
                c.err("CLAUDE_NOT_SUPPORTED", target, "이 모드는 Claude 단계를 지원하지 않는다(극장 배치는 OpenRouter completeJson 전용)");
            boolean theater = PromptLabCatalog.THEATER_BATCH.equals(def.mode());
            if (!theater && sc.characterModelOverride() != null)
                c.err("CHARACTER_MODEL_OVERRIDE_UNSUPPORTED", target, "characterModelOverride는 극장 배치(THEATER_BATCH) 칸 전용이다");
            if (sc.claude() != null) checkClaude(sc.claude(), target, minMaxTokens(def), c);
            if (sc.openrouter() != null) checkOpenRouter(sc.openrouter(), target, minMaxTokens(def),
                theater ? SlotCodeDefaults.THEATER_MAX_TOKENS_CAP : 65_536, c);
            if (theater && sc.openrouter() != null) checkTheaterOpenRouter(sc.openrouter(), target, c);
        }
        if (!structural) return;
        Map<String, EffectiveSlot> effective;
        try {
            effective = SlotResolver.resolve(def.mode(), cfg.slots(), codeDefaults);
        } catch (IllegalArgumentException ex) {
            c.err("INHERIT_CYCLE", "slots", ex.getMessage());
            return;
        }
        for (Map.Entry<String, EffectiveSlot> e : effective.entrySet()) {
            String slot = e.getKey();
            EffectiveSlot eff = e.getValue();
            SlotConfig own = cfg.slots().get(slot);
            String target = "slot:" + slot;
            if (PromptLabCatalog.THEATER_BATCH.equals(def.mode())) {
                // [3단계] 극장 배치는 completeJson 단일 단계 — 서킷 라우팅·reasoning 개념이 없다. 모델 우선순위만 경고한다.
                String m = eff.openrouter().model();
                boolean override = Boolean.TRUE.equals(eff.characterModelOverride());
                if (m != null && !override)
                    c.warn("THEATER_MODEL_IGNORED", target, "모델 " + m + "을 적었지만 characterModelOverride가 꺼져 있다 — 배치는 지금처럼 "
                        + "캐릭터 llm_model_name(TheaterModelResolver)으로 나간다. 칸 모델을 쓰려면 characterModelOverride: true");
                if (override && m == null)
                    c.warn("THEATER_OVERRIDE_NO_MODEL", target, "characterModelOverride가 켜졌지만 칸 모델이 없다 — 캐릭터 모델 그대로 나간다");
                // [리드 결정 중-1] BOOST는 NORMAL의 우선 해제·모델을 물려받지 않는다(SlotResolver.withoutTheaterModel) —
                //   NORMAL에 칸 모델이 이기는데 BOOST는 아니면, 부스트 유저는 그대로라는 것을 알린다.
                if (PromptLabCatalog.BOOST.equals(slot) && !eff.labModelWins()) {
                    EffectiveSlot normal = effective.get(PromptLabCatalog.NORMAL);
                    if (normal != null && normal.labModelWins())
                        c.warn(THEATER_BOOST_KEEPS_CODE_MODEL, target, BOOST_KEEPS_NOTE);
                }
                if (maxTokensOf(eff) != null && maxTokensOf(eff) < SlotCodeDefaults.THEATER_MAX_TOKENS)
                    c.warn("THEATER_MAX_TOKENS_LOW", target, "maxTokens " + maxTokensOf(eff) + " < 코드값 " + SlotCodeDefaults.THEATER_MAX_TOKENS
                        + " — 5~8씬 배치 JSON이 잘리면 배치마다 잘림 재시도(호출 2회)·코드 경로 폴백이 난다");
                continue;
            }
            String model;
            String routing = eff.openrouter().routing() != null ? eff.openrouter().routing() : CODE_DEFAULT_ROUTING;
            ClaudeStage cl;
            boolean orChanged, claudeChanged;
            if (codeDefaults != null) {
                EffectiveSlot code = codeDefaults.getOrDefault(slot, EffectiveSlot.UNKNOWN);
                orChanged = !Objects.equals(eff.openrouter(), code.openrouter());
                claudeChanged = !Objects.equals(eff.claude(), code.claude());
                model = eff.openrouter().model();
                cl = eff.claude();
                if (cl != null && cl.model() == null)
                    c.err("CLAUDE_MODEL_REQUIRED", target, "이 칸에는 코드상 Claude 단계가 없다 — Claude를 추가하려면 model을 적어라");
            } else {
                // 코드 기본값 미상: 기본 상속(코드 차이 미상)을 거친 값은 믿지 않는다 — 이 칸 자신의 값이나 루트까지 확실한 사슬의 값만 검사
                boolean certain = certainChain(def, cfg, slot);
                orChanged = claudeChanged = true;
                model = certain ? eff.openrouter().model()
                    : own != null && own.openrouter() != null ? own.openrouter().model() : null;
                cl = certain ? eff.claude() : own != null ? own.claude() : null;
                if (own != null && own.claude() != null && own.claude().model() == null && !certain)
                    c.err("CLAUDE_MODEL_REQUIRED", target, "기본 상속 칸에 Claude 단계를 둘 때는 model을 적어라(코드상 Claude가 없을 수 있다)");
            }
            if (orChanged && ROUTING_GOOGLE_CIRCUIT.equals(routing) && model != null && !model.startsWith("google/"))
                c.err("GOOGLE_CIRCUIT_NON_GOOGLE", target, "google_circuit 라우팅(AI Studio→Vertex)은 google/* 모델만 — "
                    + model + "에는 routing: openrouter_auto");
            // [1단계 수리 · 중-4] 시크릿 칸은 OpenRouter 모델 <b>허용 목록</b>(prompt-lab.secret-allowed-model-prefixes, 기본 google/)만.
            // 거부 목록(anthropic/)은 메타 라우터(openrouter/auto)로 우회된다. 코드 기본 단계(설정이 안 바꾼 단계)는 판정하지 않는다.
            // 코드값을 몰라도 상속 실효 모델로 검사한다(기본 상속 SECRET←NORMAL로 일반 칸 모델이 번지는 것을 막는다).
            String effModel = eff.openrouter().model();
            if (def.secretSlots().contains(slot) && effModel != null) {
                EffectiveSlot code = codeDefaults == null ? null : codeDefaults.get(slot);
                boolean codeStage = code != null && Objects.equals(eff.openrouter(), code.openrouter());
                if (!codeStage && !policy.allows(effModel))
                    c.err(SECRET_SLOT_MODEL, target, "시크릿 칸 OpenRouter 모델은 허용 목록 " + policy + "으로 시작해야 한다("
                        + effModel + ") — 일반 칸에서 상속됐다면 시크릿 칸에 openrouter.model을 따로 적어라"
                        + " (PROMPT_LAB_SECRET_MODEL_PREFIXES)");
            }
            if (def.secretSlots().contains(slot) && eff.claude() != null)
                c.err("SECRET_SLOT_CLAUDE", target, "시크릿 칸에는 Claude 단계를 둘 수 없다(상속 결과 포함)");
            String reasoning = eff.openrouter().reasoningEffort();
            if (orChanged && ROUTING_GOOGLE_CIRCUIT.equals(routing) && reasoning != null && !"none".equals(reasoning))
                c.warn("REASONING_TTFT", target, "google_circuit의 TTFT 2초는 본문 첫 토큰 기준이다 — reasoning을 켜면 사고 시간 때문에"
                    + " 매 턴 Vertex로 넘어갈 수 있다(실험실 단계라 전역 서킷에는 기록하지 않는다) [확인필요: 실측]");
            if (claudeChanged && cl != null && cl.model() != null && cl.thinking() == null)
                cl = new ClaudeStage(cl.model(), com.spring.aichat.external.ClaudeChatStreamClient.defaultThinking(cl.model()),
                    cl.effort(), cl.maxTokens());   // thinking 생략 = 모델명 규칙(런타임과 같은 판정)
            if (claudeChanged && cl != null && "disabled".equals(cl.thinking())) {
                if (def.claudeReasoningContract())
                    c.err("CLAUDE_THINKING_OFF", target, "이 모드의 출력 계약은 첫 키가 reasoning이라 Claude 사고를 끄면 거절된다(reasoning_extraction)");
                if (cl.effort() != null && Set.of("high", "max").contains(cl.effort()))
                    c.err("THINKING_OFF_HIGH_EFFORT", target, "사고를 끈 채 effort " + cl.effort() + " — 사고 끔에는 low·medium만");
            }
        }
    }

    /**
     * 코드 기본값 없이도 실효값이 확실한 칸 — 루트 칸(inherit 없음)이거나, 명시 inherit 사슬이 그런 칸에 닿는 칸.
     * 기본 상속(코드가 칸마다 다르게 둔 필드는 코드값)을 한 번이라도 거치면 코드값을 모르는 한 불확실하다.
     */
    private static boolean certainChain(ModeDef def, PromptLabConfig cfg, String slot) {
        Set<String> seen = new HashSet<>();
        String s = slot;
        while (s != null && seen.add(s)) {
            SlotConfig sc = cfg.slots().get(s);
            if (sc != null && sc.inherit() != null) { s = sc.inherit(); continue; }
            return def.defaultParents().get(s) == null;
        }
        return false;
    }

    /** 시크릿 칸 모델 허용 목록 위반 코드. */
    public static final String SECRET_SLOT_MODEL = "SECRET_SLOT_MODEL_NOT_ALLOWED";

    private static void checkClaude(ClaudeStage cl, String target, int minMax, Ctx c) {
        if (cl.model() != null) {
            if (cl.model().isBlank()) c.err("INVALID_MODEL", target, "Claude 모델이 비었다");
            else if (cl.model().contains("/")) c.err("INVALID_MODEL", target, "Claude 직결 모델 id에는 '/'가 없다(OpenRouter id를 넣었다?): " + cl.model());
            else if (!cl.model().startsWith("claude-")) c.warn("UNUSUAL_MODEL", target, "Claude 모델 id가 claude-로 시작하지 않는다: " + cl.model());
        }
        if (cl.thinking() != null && !CLAUDE_THINKING.contains(cl.thinking()))
            c.err("INVALID_VALUE", target, "claude.thinking은 " + CLAUDE_THINKING);
        if (cl.effort() != null && !CLAUDE_EFFORT.contains(cl.effort()))
            c.err("INVALID_VALUE", target, "claude.effort는 " + CLAUDE_EFFORT);
        if (cl.maxTokens() != null && (cl.maxTokens() < minMax || cl.maxTokens() > 64_000))
            c.err("INVALID_VALUE", target, "claude.maxTokens는 " + minMax + "~64000"
                + (minMax > OTHER_MIN_MAX_TOKENS ? " (채팅 멀티씬 JSON이 잘리면 매 턴 파싱 실패)" : ""));
    }

    /** [리드 결정 중-1] NORMAL 칸 모델이 BOOST로 번지지 않는다는 안내(WARN 목록에 싣는다 — 저장 대화상자에 보이도록). */
    public static final String THEATER_BOOST_KEEPS_CODE_MODEL = "THEATER_BOOST_KEEPS_CODE_MODEL";
    public static final String BOOST_KEEPS_NOTE = "부스트 유저는 캐릭터/pro 모델 유지 — NORMAL 칸 모델은 BOOST로 상속되지 않는다. "
        + "부스트에도 적용하려면 BOOST 칸에 characterModelOverride·openrouter.model을 직접 지정";

    private static Integer maxTokensOf(EffectiveSlot e) {
        return e == null ? null : e.openrouter().maxTokens();
    }

    /** [3단계] 극장 배치 칸이 바꿀 수 있는 값은 model·temperature·maxTokens뿐(요청은 completeJson 리터럴 형태 그대로). */
    private static void checkTheaterOpenRouter(OpenRouterStage or, String target, Ctx c) {
        List<String> bad = new ArrayList<>();
        if (or.frequencyPenalty() != null) bad.add("frequencyPenalty");
        if (or.presencePenalty() != null) bad.add("presencePenalty");
        if (or.jsonMode() != null) bad.add("jsonMode");
        if (or.reasoningEffort() != null) bad.add("reasoningEffort");
        if (or.routing() != null) bad.add("routing");
        if (!bad.isEmpty())
            c.err("THEATER_FIELD_UNSUPPORTED", target, "극장 배치 칸은 openrouter.model·temperature·maxTokens만 바꿀 수 있다(지원 안 함: "
                + bad + " — 배치는 json_object·서킷 없는 completeJson 한 단계)");
    }

    private static void checkOpenRouter(OpenRouterStage or, String target, int minMax, Ctx c) {
        checkOpenRouter(or, target, minMax, 65_536, c);
    }

    private static void checkOpenRouter(OpenRouterStage or, String target, int minMax, int maxMax, Ctx c) {
        if (or.model() != null && (or.model().isBlank() || !or.model().contains("/")))
            c.err("INVALID_MODEL", target, "OpenRouter 모델 id는 vendor/model 형식: " + or.model());
        if (or.temperature() != null && (or.temperature() < 0 || or.temperature() > 2))
            c.err("INVALID_VALUE", target, "openrouter.temperature는 0~2");
        if (or.frequencyPenalty() != null && (or.frequencyPenalty() < -2 || or.frequencyPenalty() > 2))
            c.err("INVALID_VALUE", target, "openrouter.frequencyPenalty는 -2~2");
        if (or.presencePenalty() != null && (or.presencePenalty() < -2 || or.presencePenalty() > 2))
            c.err("INVALID_VALUE", target, "openrouter.presencePenalty는 -2~2");
        if (or.maxTokens() != null && (or.maxTokens() < minMax || or.maxTokens() > maxMax))
            c.err("INVALID_VALUE", target, "openrouter.maxTokens는 " + minMax + "~" + maxMax
                + (minMax > OTHER_MIN_MAX_TOKENS ? " (채팅 멀티씬 JSON이 잘리면 매 턴 파싱 실패)" : ""));
        if (or.jsonMode() != null && !JSON_MODES.contains(or.jsonMode()))
            c.err("INVALID_VALUE", target, "openrouter.jsonMode는 " + JSON_MODES);
        if (or.reasoningEffort() != null && !REASONING_EFFORTS.contains(or.reasoningEffort()))
            c.err("INVALID_VALUE", target, "openrouter.reasoningEffort는 " + REASONING_EFFORTS);
        if (or.routing() != null && !ROUTINGS.contains(or.routing()))
            c.err("INVALID_VALUE", target, "openrouter.routing은 " + ROUTINGS);
    }

    // ━━━━━━━━━━ 캐시 정책 ━━━━━━━━━━

    private static void validateCachePolicy(ModeDef def, PromptLabConfig cfg, Ctx c) {
        for (Map.Entry<String, String> e : cfg.cachePolicy().entrySet()) {
            String target = "cachePolicy:" + e.getKey();
            if (!def.cachePolicyGroups().contains(e.getKey()))
                c.err("UNKNOWN_CACHE_GROUP", target, "캐시 정책은 " + (def.cachePolicyGroups().isEmpty() ? "이 모드에서 쓸 수 없다" : def.cachePolicyGroups() + "에만"));
            else if (e.getValue() == null || !CACHE_POLICIES.contains(e.getValue()))
                c.err("INVALID_VALUE", target, "캐시 정책은 " + CACHE_POLICIES);
        }
    }

    // ━━━━━━━━━━ 누적기 ━━━━━━━━━━

    private static final class Ctx {
        final List<Issue> errors = new ArrayList<>();
        final List<Issue> warnings = new ArrayList<>();

        void err(String code, String target, String message) {
            errors.add(new Issue(ERROR, code, target, message));
        }

        void warn(String code, String target, String message) {
            warnings.add(new Issue(WARN, code, target, message));
        }

        Result result() {
            return new Result(errors, warnings);
        }
    }
}
