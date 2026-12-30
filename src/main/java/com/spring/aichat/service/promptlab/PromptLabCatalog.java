package com.spring.aichat.service.promptlab;

import com.spring.aichat.service.prompt.CharacterPromptAssembler;
import com.spring.aichat.service.prompt.StoryDirectorPromptAssemblerV2;
import com.spring.aichat.service.prompt.TheaterPromptAssembler;
import com.spring.aichat.service.prompt.fragment.PromptFragment;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;

/**
 * [프롬프트 실험실 1a · stage1 spec §0·§2·§3] 모드별 정적 정의 — 블록 목록(조립기 {@code fragments()}와 같은 id·종류·그룹·구분자·순서),
 * 잠금 블록, 조건 축, TEXT 변수, 토글 칸·기본 상속, 메시지 그룹.
 *
 * <p>블록 목록은 조립기 출력의 사본이다 — {@code PromptLabCatalogTest}가 골든 매트릭스 전 케이스에서
 * {@code fragments()}와 같음을 강제한다(조립기에 블록을 추가·이동하면 이 표도 함께 고쳐야 테스트가 통과한다).
 *
 * <p><b>잠금</b>: 파서·게임 계약을 품은 블록(출력 형식·허용 장소/복장·ID 계약·표현 카탈로그·TTS 계약·이벤트/신호 계약·안전 규칙)과
 * 0c가 경고한 "끄면 안 되는 그룹 첫 블록". 잠금 블록은 켜기·그룹·조건·구분자·본문을 바꿀 수 없고 같은 그룹 안 순서만 바꿀 수 있다.
 */
public final class PromptLabCatalog {

    private PromptLabCatalog() {}

    // ── 모드 키 ──
    public static final String FREE = "FREE";
    public static final String STORY = "STORY";
    /** 극장 배치 생성 — [3단계] 런타임 연결(TheaterBatchGenerator → {@link TheaterBatchLab}). 칸은 NORMAL·BOOST, OpenRouter 전용. */
    public static final String THEATER_BATCH = "THEATER_BATCH";

    // ── 극장 배치 조립기 밖 블록 [3단계] ──
    /** 최근 씬 기억(TheaterBatchGenerator가 D 뒤에 "\n\n"으로 붙이던 것) — SLOT, 그룹 D, sep "\n\n". */
    public static final String TH_RECENT_SCENES = "th.recent_scenes";
    /** user 트리거 — TEXT, 그룹 U(유저 메시지). 끌 수 없고 비울 수 없다. */
    public static final String TH_TRIGGER = "th.trigger";
    /** 극장 배치 유저 메시지 그룹. */
    public static final String GROUP_THEATER_USER = "U";

    // ── 토글 칸 ──
    public static final String NORMAL = "NORMAL";
    public static final String BOOST = "BOOST";
    public static final String SECRET = "SECRET";
    public static final String SECRET_BOOST = "SECRET_BOOST";

    // ── 조건 축 ──
    public static final String AXIS_SECRET = "secret";
    public static final String AXIS_TTS = "tts";
    public static final String AXIS_EVENT = "event";
    public static final String AXIS_DIRECTOR = "director";
    public static final String AXIS_LENS = "lens";
    public static final String AXIS_DIFFICULTY = "difficulty";
    public static final String AXIS_OPENING = "opening";
    public static final String AXIS_CARRY = "carry";

    public record BlockDef(String id, String kind, String group, String sep, boolean locked) {
        public boolean isText() { return PromptFragment.TEXT.equals(kind); }
    }

    /**
     * @param groups         메시지 그룹(순서대로)
     * @param cachedGroup    프롬프트 캐시 대상 그룹(없으면 null) — 턴마다 바뀌는 블록을 넣으면 경고
     * @param perTurnAxes    턴마다 값이 바뀌는 축 — 캐시 그룹 블록의 조건으로 쓰면 경고
     * @param variables      TEXT 오버라이드·추가 블록에서 쓸 수 있는 {@code {{변수}}}
     * @param defaultParents 칸 기본 상속(자식 → 부모), 루트 칸은 없음
     * @param secretSlots    Claude 단계가 금지되는 칸(상속 결과에서도 항상 제거)
     * @param claudeAllowed  칸에 Claude 단계를 둘 수 있는지(극장 배치는 OpenRouter 전용)
     * @param claudeReasoningContract 출력 계약에 {@code reasoning} 키가 있음 → Claude 사고 끔 금지
     * @param cachePolicyGroups cachePolicy를 둘 수 있는 그룹
     */
    public record ModeDef(String mode, List<String> groups, String cachedGroup, List<BlockDef> blocks,
                          Map<String, String> templates, Set<String> axes, Set<String> perTurnAxes,
                          Set<String> variables, List<String> slots, Map<String, String> defaultParents,
                          Set<String> secretSlots, boolean claudeAllowed, boolean claudeReasoningContract,
                          Set<String> cachePolicyGroups) {

        public BlockDef block(String id) {
            for (BlockDef b : blocks) if (b.id().equals(id)) return b;
            return null;
        }

        public int indexOf(String id) {
            for (int i = 0; i < blocks.size(); i++) if (blocks.get(i).id().equals(id)) return i;
            return -1;
        }
    }

    // ━━━━━━━━━━ 잠금 목록 (모드별 상수) ━━━━━━━━━━

    /**
     * 자유(V1): 표현 카탈로그(M1 첫 블록) · 정체성(M1 첫 sep 블록 앞 — 0c 경고) · 허용 장소/복장(scene_direction) ·
     * 이벤트/디렉터 계약(director_event) · 기억(D 첫 블록) · 출력 형식(O 첫 블록)·출력 가이드(이벤트 분기 계약) · TTS 계약.
     */
    public static final Set<String> FREE_LOCKED = Set.of(
        "v1.expr_catalog", "v1.identity", "v1.scene_direction", "v1.director_event",
        "v1.memory", "v1.output_format", "v1.output_guide", "v1.tts", "v1.minor_rule");

    /**
     * 스토리(V2): 역할(M1 첫 블록) · 월드(장소 키 = location_change 허용값) · 히로인(ID 계약·카탈로그) · 출력 형식 ·
     * 현재 장면(M2 첫 블록) · 엔딩/승급 신호 · 나침반(narrative_threads 연동) · TTS 계약 (0c 보고서 🔒).
     */
    public static final Set<String> STORY_LOCKED = Set.of(
        "v2.role", "v2.world", "v2.heroines", "v2.output_format", "v2.present_scene",
        "v2.ending_signal", "v2.promotion_signal", "v2.compass", "v2.tts", "v2.minor_rule");

    /**
     * 극장 배치: 역할·원칙·안전(S 유일 블록, Safety 포함) · 표현 카탈로그 · 화자 정체성(허용 Location/Outfit enum) ·
     * 분기점(branch_signal 계약) · 출력 형식(파싱 계약).
     */
    public static final Set<String> THEATER_LOCKED = Set.of(
        "th.role_rules", "th.expression_catalog", "th.speaker_identity", "th.branch_point", "th.output_format");

    // ━━━━━━━━━━ 블록 목록 (조립기 fragments() 순서 그대로) ━━━━━━━━━━

    private static final String T = PromptFragment.TEXT;
    private static final String S = PromptFragment.SLOT;

    private static final ModeDef FREE_DEF;
    private static final ModeDef STORY_DEF;
    private static final ModeDef THEATER_DEF;
    private static final Map<String, ModeDef> MODES;

    static {
        List<BlockDef> v1 = new ArrayList<>();
        Object[][] v1Rows = {
            {"v1.expr_catalog", S, "M1", ""}, {"v1.identity", S, "M1", ""}, {"v1.soul_rules", T, "M1", "\n"},
            {"v1.behavior_guide", S, "M1", "\n"}, {"v1.narration_rules", T, "M1", "\n\n"}, {"v1.emotion_guide", T, "M1", "\n"},
            {"v1.stat_system", T, "M1", "\n\n"}, {"v1.stat_system_secret", T, "M1", ""}, {"v1.world", S, "M1", ""},
            {"v1.secret_mode", T, "M1", "\n"}, {"v1.minor_rule", T, "M1", "\n"}, {"v1.scene_direction", S, "M1", ""}, {"v1.illust_trigger", T, "M1", "\n"},
            {"v1.dynamic_location", S, "M1", ""}, {"v1.ugc_location_pool", S, "M1", ""}, {"v1.inner_thought", S, "M1", ""},
            {"v1.topic_concluded", T, "M1", ""}, {"v1.director_event", S, "M1", ""}, {"v1.npc_director", T, "M1", ""},
            {"v1.easter_egg", S, "M1", ""}, {"v1.illust_hint", T, "M1", "\n"}, {"v1.history_guide", T, "M1", "\n"},
            {"v1.memory", S, "D", ""}, {"v1.user_state", S, "D", ""}, {"v1.difficulty", S, "D", ""},
            {"v1.persona_lens", S, "D", ""}, {"v1.scene_state", S, "D", ""},
            {"v1.output_format", S, "O", ""}, {"v1.output_guide", S, "O", ""}, {"v1.scene_illust_auto", T, "O", "\n"},
            {"v1.tts", T, "O", "\n"}};
        for (Object[] r : v1Rows) v1.add(def(r, FREE_LOCKED));

        List<BlockDef> v2 = new ArrayList<>();
        String n2 = "\n\n";
        Object[][] v2Rows = {
            {"v2.role", T, "M1", n2}, {"v2.role_secret", T, "M1", n2}, {"v2.world", S, "M1", n2},
            {"v2.heroines", S, "M1", n2}, {"v2.persona", T, "M1", n2}, {"v2.persona_lens", S, "M1", ""},
            {"v2.principles", T, "M1", n2}, {"v2.principles_secret", T, "M1", n2}, {"v2.minor_rule", T, "M1", n2}, {"v2.output_format", S, "M1", n2},
            {"v2.present_scene", S, "M2", n2}, {"v2.speaker_marker", S, "M2", n2}, {"v2.others_present", S, "M2", n2},
            {"v2.offscreen", S, "M2", n2}, {"v2.memory", S, "M2", n2}, {"v2.ending_signal", S, "M2", n2},
            {"v2.promotion_signal", S, "M2", n2}, {"v2.notifications", S, "M2", n2}, {"v2.compass", S, "M2", n2},
            {"v2.opening", T, "M2", n2}, {"v2.opening_reunion", S, "M2", n2}, {"v2.tts", T, "M2", n2}};
        for (Object[] r : v2Rows) v2.add(def(r, STORY_LOCKED));

        List<BlockDef> th = new ArrayList<>();
        Object[][] thRows = {
            {"th.role_rules", T, "S", ""}, {"th.world", S, "D", ""}, {"th.protagonist", S, "D", ""},
            {"th.avatar_stats", S, "D", ""}, {"th.expression_catalog", S, "D", ""}, {"th.speaker_identity", S, "D", ""},
            {"th.inner_narration", T, "D", ""}, {"th.scene_composition", T, "D", ""}, {"th.branch_point", S, "D", ""},
            {"th.director_command", S, "D", ""}, {"th.all_heroines", S, "D", ""}, {"th.progress", S, "D", ""},
            {"th.chapter_direction", S, "D", ""}, {"th.prev_summary", S, "D", ""}, {"th.branch_choice", S, "D", ""},
            {"th.batch_instruction", T, "D", ""}, {"th.pacing", T, "D", ""}, {"th.secret", T, "D", ""},
            {TH_RECENT_SCENES, S, "D", "\n\n"}, {"th.output_format", T, "O", ""}, {TH_TRIGGER, T, GROUP_THEATER_USER, ""}};
        for (Object[] r : thRows) th.add(def(r, THEATER_LOCKED));
        Map<String, String> thTemplates = new LinkedHashMap<>(TheaterPromptAssembler.TEXT_TEMPLATES);
        thTemplates.put(TH_TRIGGER, com.spring.aichat.service.theater.TheaterBatchGenerator.BATCH_TRIGGER);

        Map<String, String> fourSlotParents = new LinkedHashMap<>();
        fourSlotParents.put(BOOST, NORMAL);
        fourSlotParents.put(SECRET, NORMAL);
        fourSlotParents.put(SECRET_BOOST, BOOST);
        List<String> fourSlots = List.of(NORMAL, BOOST, SECRET, SECRET_BOOST);

        FREE_DEF = new ModeDef(FREE, List.of("M1", "D", "O"), "M1", List.copyOf(v1),
            CharacterPromptAssembler.TEXT_TEMPLATES,
            orderedSet(AXIS_SECRET, AXIS_TTS, AXIS_EVENT, AXIS_DIRECTOR, AXIS_LENS, AXIS_DIFFICULTY),
            orderedSet(AXIS_EVENT, AXIS_DIRECTOR),
            orderedSet("char", "ooc"),
            fourSlots, Collections.unmodifiableMap(fourSlotParents), orderedSet(SECRET, SECRET_BOOST),
            true, true, orderedSet("M1"));
        STORY_DEF = new ModeDef(STORY, List.of("M1", "M2"), "M1", List.copyOf(v2),
            StoryDirectorPromptAssemblerV2.TEXT_TEMPLATES,
            orderedSet(AXIS_SECRET, AXIS_TTS, AXIS_OPENING, AXIS_CARRY),
            orderedSet(AXIS_OPENING),
            orderedSet("user", "persona"),
            fourSlots, Collections.unmodifiableMap(fourSlotParents), orderedSet(SECRET, SECRET_BOOST),
            true, false, Set.of());
        // [3단계] system = S + "\n\n" + D + "\n\n" + O (TheaterBatchGenerator 원문 이음), user = U. 최근 씬 기억은 D의 마지막 SLOT.
        THEATER_DEF = new ModeDef(THEATER_BATCH, List.of("S", "D", "O", GROUP_THEATER_USER), null, List.copyOf(th),
            Collections.unmodifiableMap(thTemplates),
            Set.of(), Set.of(),
            orderedSet("avatar", "char", "composition_size", "batch_size", "speaker_slug", "heroine_slugs"),
            List.of(NORMAL, BOOST), Map.of(BOOST, NORMAL), Set.of(), false, false, Set.of());

        Map<String, ModeDef> m = new LinkedHashMap<>();
        m.put(FREE, FREE_DEF);
        m.put(STORY, STORY_DEF);
        m.put(THEATER_BATCH, THEATER_DEF);
        MODES = Collections.unmodifiableMap(m);
    }

    private static BlockDef def(Object[] r, Set<String> locked) {
        String id = (String) r[0];
        return new BlockDef(id, (String) r[1], (String) r[2], (String) r[3], locked.contains(id));
    }

    private static Set<String> orderedSet(String... values) {
        return Collections.unmodifiableSet(new LinkedHashSet<>(Arrays.asList(values)));
    }

    /** 모드 정의. 모르는 모드면 null. */
    public static ModeDef mode(String mode) {
        return mode == null ? null : MODES.get(mode);
    }

    public static Set<String> modes() {
        return MODES.keySet();
    }

    /**
     * 블록별 기반 해시(종류·그룹·구분자·기본 템플릿) — 저장 시 버전 행에 남기고, 이후 배포로 기본값이 바뀐 블록을 찾는다.
     * SLOT은 본문이 방마다 달라 정의(종류·그룹·구분자)만 해시한다.
     */
    public static Map<String, String> baseHashes(String mode) {
        ModeDef def = mode(mode);
        if (def == null) throw new IllegalArgumentException("unknown mode: " + mode);
        Map<String, String> out = new LinkedHashMap<>();
        for (BlockDef b : def.blocks()) {
            String template = b.isText() ? def.templates().get(b.id()) : "";
            out.put(b.id(), sha(b.kind() + "\u0000" + b.group() + "\u0000" + b.sep() + "\u0000" + template));
        }
        return out;
    }

    static String sha(String s) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(d).substring(0, 16);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
