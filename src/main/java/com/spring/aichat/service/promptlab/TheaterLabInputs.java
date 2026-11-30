package com.spring.aichat.service.promptlab;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.spring.aichat.domain.character.Character;
import com.spring.aichat.domain.character.CharacterRepository;
import com.spring.aichat.domain.chat.ChatRoom;
import com.spring.aichat.domain.chat.ChatRoomRepository;
import com.spring.aichat.domain.enums.ChatMode;
import com.spring.aichat.domain.enums.WorldId;
import com.spring.aichat.domain.theater.TheaterHeroineAffection;
import com.spring.aichat.domain.theater.TheaterSceneLog;
import com.spring.aichat.domain.theater.TheaterState;
import com.spring.aichat.domain.theater.TheaterStateRepository;
import com.spring.aichat.domain.user.User;
import com.spring.aichat.domain.world.WorldRef;
import com.spring.aichat.dto.theater.AvatarProfile;
import com.spring.aichat.exception.BusinessException;
import com.spring.aichat.exception.ErrorCode;
import com.spring.aichat.security.PromptInjectionGuard;
import com.spring.aichat.service.prompt.TheaterPromptAssembler;
import com.spring.aichat.service.prompt.fragment.PromptFragment;
import com.spring.aichat.service.prompt.legacy.LegacyTheaterPromptAssembler;
import com.spring.aichat.service.story.WorldView;
import com.spring.aichat.service.story.WorldViewService;
import com.spring.aichat.service.theater.TheaterBatchGenerator;
import com.spring.aichat.service.theater.TheaterDirectorEngine;
import com.spring.aichat.service.theater.TheaterModelResolver;
import jakarta.persistence.EntityManager;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import java.util.*;
import java.util.function.UnaryOperator;

/**
 * [프롬프트 실험실 3단계] 극장 배치 미리보기·시험·게이트 입력 — <b>읽기 전용</b>(호출자는 읽기 전용 트랜잭션 안에서 부른다).
 *
 * <ul>
 *   <li><b>실제 방</b>: 극장 상태가 있는 방을 {@link TheaterBatchGenerator#collectLabInput}으로 — 1회용 값은 peek만, 화자는 시드 고정.</li>
 *   <li><b>내장 표본</b>(극장 방이 드물다 — 로컬 0건·운영 사용량 ~0): DB의 공식 시드 캐릭터·월드로 메모리 안에서만 만든 가상 세션.
 *       결정적(같은 DB면 같은 바이트)이고 엔티티를 저장하지 않는다(새 객체는 영속성 컨텍스트에 붙지 않는다). 히로인 1·2·3명,
 *       첫 배치 vs 최근 씬·요약, 분기 레벨 주입 vs 없음, 감독 명령 vs 없음, Act 1 vs Act 4를 덮는다.</li>
 * </ul>
 */
@Component
public class TheaterLabInputs {

    /** 게이트 dry-run 실제 방 수 상한(최근 갱신순). */
    public static final int SAMPLE_ROOMS = 15;
    static final String SAMPLE_PREFIX = "s_";
    static final String SAMPLE_USERNAME = "prompt-lab-sample";
    static final String MASK_AVATAR = "⟦주인공⟧";
    static final String MASK_PERSONA = "⟦페르소나⟧";
    static final String MASK_NICKNAME = "⟦닉네임⟧";

    /** 화면용 표본 목록 한 줄. */
    public record SampleInfo(String id, String label) {}

    /**
     * 내장 표본 정의 — 막(1~4)·챕터·챕터 진행 씬/목표·누적 씬, 그리고 이번 배치에 실리는 것.
     */
    record SampleDef(String id, String label, int heroines, int act, int chapter, int scenesInChapter, int chapterTarget,
                     long totalScenes, boolean summary, boolean recent, String branchLevel, boolean branchContext,
                     boolean command) {}

    static final List<SampleDef> SAMPLES = List.of(
        new SampleDef("s_act1_first_1h", "Act 1 첫 배치 · 히로인 1명 · 최근 씬·요약 없음 · 분기 없음 · 감독 명령 없음",
            1, 1, 1, 0, 24, 0, false, false, null, false, false),
        new SampleDef("s_act1_mid_3h_minor_cmd", "Act 1 중반 · 히로인 3명 · 최근 씬·요약 있음 · MINOR 분기 · 감독 명령",
            3, 1, 2, 12, 26, 40, true, true, "MINOR", false, true),
        new SampleDef("s_act2_2h_major_choice", "Act 2 · 히로인 2명 · 직전 분기 선택 반영 · MAJOR 분기",
            2, 2, 3, 10, 30, 210, true, true, "MAJOR", true, false),
        new SampleDef("s_act4_3h_climax_cmd", "Act 4 마지막 챕터 · 히로인 3명(메인 확정) · CLIMAX 분기 · 분기 선택 · 감독 명령",
            3, 4, 4, 26, 30, 700, true, true, "CLIMAX", true, true),
        new SampleDef("s_act4_2h_none", "Act 4 · 히로인 2명 · 챕터 마지막 배치(분기 없음) · 감독 명령 없음",
            2, 4, 2, 24, 30, 650, true, false, null, false, false));

    /** 게이트 실제 시험의 기본 표본(가장 많은 블록이 켜진 것). */
    static final String RICH_SAMPLE = "s_act1_mid_3h_minor_cmd";

    /**
     * 수집된 입력 1벌.
     *
     * @param key 화면·기록 키 — "room:{id}" 또는 "sample:{id}"
     */
    public record Input(String key, Long roomId, String sampleId, String label, TheaterBatchGenerator.LabInput lab) {
        public boolean synthetic() {
            return sampleId != null;
        }
    }

    /** 게이트 입력 수집 결과 — 실제 방이 하나도 안 모이면 내장 표본으로 채운다. */
    public record Collected(List<Input> inputs, List<String> errors, boolean synthetic) {}

    private final TheaterStateRepository states;
    private final ChatRoomRepository rooms;
    private final CharacterRepository characters;
    private final WorldViewService worlds;
    private final TheaterDirectorEngine director;
    private final TheaterModelResolver resolver;
    private final ObjectProvider<TheaterBatchGenerator> generator;
    private final TheaterPromptAssembler assembler;
    private final LegacyTheaterPromptAssembler legacy;
    private final PromptInjectionGuard guard;
    private final EntityManager em;
    private final ObjectMapper mapper;

    @SuppressWarnings("java:S107")
    public TheaterLabInputs(TheaterStateRepository states, ChatRoomRepository rooms, CharacterRepository characters,
                            WorldViewService worlds, TheaterDirectorEngine director, TheaterModelResolver resolver,
                            ObjectProvider<TheaterBatchGenerator> generator, TheaterPromptAssembler assembler,
                            LegacyTheaterPromptAssembler legacy, PromptInjectionGuard guard, EntityManager em,
                            ObjectMapper mapper) {
        this.states = states;
        this.rooms = rooms;
        this.characters = characters;
        this.worlds = worlds;
        this.director = director;
        this.resolver = resolver;
        this.generator = generator;
        this.assembler = assembler;
        this.legacy = legacy;
        this.guard = guard;
        this.em = em;
        this.mapper = mapper;
    }

    public static List<SampleInfo> samples() {
        return SAMPLES.stream().map(s -> new SampleInfo(s.id(), s.label())).toList();
    }

    // ━━━━━━━━━━ 실제 방 ━━━━━━━━━━

    /** 극장 상태가 있는 방 id(최근 갱신순). */
    public List<Long> recentRoomIds(int limit) {
        return em.createQuery("select s.room.id from TheaterState s order by s.updatedAt desc nulls last, s.id desc", Long.class)
            .setMaxResults(limit)
            .getResultList();
    }

    /** 실제 방 → 입력. 극장 방이 아니거나 극장 상태가 없으면 400, 방이 없으면 404. */
    public Input room(Long roomId, Long speakerId) {
        if (roomId == null) throw new BusinessException(ErrorCode.BAD_REQUEST, "roomId 필요");
        ChatRoom room = rooms.findById(roomId).orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND, "방 없음: " + roomId));
        if (room.getChatMode() != ChatMode.THEATER)
            throw new BusinessException(ErrorCode.BAD_REQUEST, "극장 방이 아니다(" + room.getChatMode() + "): " + roomId
                + " — 자유·스토리 방은 FREE·STORY 모드로 미리보기한다");
        TheaterState state = states.findByRoom_Id(roomId)
            .orElseThrow(() -> new BusinessException(ErrorCode.BAD_REQUEST, "극장 상태가 없는 방이다: " + roomId));
        TheaterBatchGenerator.LabInput lab;
        try {
            lab = generator.getObject().collectLabInput(room, state, speakerId);
        } catch (IllegalArgumentException e) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, e.getMessage());
        }
        return new Input("room:" + roomId, roomId, null, "방 " + roomId, lab);
    }

    /** 게이트 입력 — 최근 극장 방(최대 {@value #SAMPLE_ROOMS}), 하나도 안 모이면 내장 표본 전부. */
    public Collected gateInputs(int limit) {
        List<Input> out = new ArrayList<>();
        List<String> errors = new ArrayList<>();
        for (Long id : recentRoomIds(limit)) {
            try {
                out.add(room(id, null));
            } catch (RuntimeException | StackOverflowError e) {
                errors.add("room:" + id + " " + e.getClass().getSimpleName() + ": " + e.getMessage());
            }
        }
        if (!out.isEmpty()) return new Collected(out, errors, false);
        for (SampleDef d : SAMPLES) {
            try {
                out.add(sample(d.id()));
            } catch (RuntimeException | StackOverflowError e) {
                errors.add("sample:" + d.id() + " " + e.getClass().getSimpleName() + ": " + e.getMessage());
            }
        }
        return new Collected(out, errors, true);
    }

    /** 게이트 실제 시험 입력 — 실제 방이 있으면 첫 방, 없으면 {@value #RICH_SAMPLE}. */
    public Input liveTestInput(Collected c) {
        if (c == null || c.inputs().isEmpty()) return null;
        if (!c.synthetic()) return c.inputs().get(0);
        return c.inputs().stream().filter(i -> RICH_SAMPLE.equals(i.sampleId())).findFirst().orElse(c.inputs().get(0));
    }

    // ━━━━━━━━━━ 내장 표본 ━━━━━━━━━━

    /** 내장 표본 → 입력. 모르는 id는 400. 공식 극장 히로인 시드가 없으면 400. */
    public Input sample(String sampleId) {
        SampleDef d = SAMPLES.stream().filter(s -> s.id().equals(sampleId)).findFirst()
            .orElseThrow(() -> new BusinessException(ErrorCode.BAD_REQUEST, "모르는 sampleId: " + sampleId
                + " (허용: " + SAMPLES.stream().map(SampleDef::id).toList() + ")"));
        Seed seed = seed(d.heroines());
        User user = User.local(SAMPLE_USERNAME, null, "샘플유저", null);
        List<Character> cast = seed.cast().subList(0, Math.min(d.heroines(), seed.cast().size()));
        ChatRoom room = new ChatRoom(user, cast.get(0), ChatMode.THEATER);

        String profile;
        try {
            profile = mapper.writeValueAsString(new AvatarProfile("레오", "MALE", "TWENTIES", "AVERAGE",
                "검은 머리에 둥근 안경, 늘 가방끈을 만지작거린다", "장학생 신입", List.of("관찰력", "느긋함", "의리"),
                "FIRST_MEETING", "작은 마을에서 장학금으로 올라와 아직 모든 게 낯설다."));
        } catch (Exception e) {
            profile = null;
        }
        TheaterState state = TheaterState.create(room, seed.world(), "레오", profile,
            "말수는 적지만 남의 이야기를 끝까지 들어 주는 편이다.", new TheaterState.AvatarStatDistribution(12, 9, 6, 10, 8));
        shape(state, d);

        List<TheaterHeroineAffection> affections = new ArrayList<>();
        for (int n = 0; n < cast.size(); n++) {
            TheaterHeroineAffection a = TheaterHeroineAffection.create(room, cast.get(n));
            a.applyDelta(Math.max(0, (int) Math.min(90, d.totalScenes() / 12)) - n * 7);
            a.recordAppearance((int) Math.min(Integer.MAX_VALUE, d.totalScenes() / Math.max(1, cast.size())));
            if (d.act() == 4 && n == 0) a.confirmAsMain();
            affections.add(a);
        }
        Character speaker = cast.get(0);
        if (d.scenesInChapter() > 0) state.setCurrentHeroine(speaker.getId());

        WorldView world = worlds.resolve(WorldRef.ofOfficial(seed.world()));
        String summary = d.summary() ? speaker.getName() + "와 주인공은 시험 준비를 핑계로 매일 같은 자리에서 마주친다. "
            + "어제는 처음으로 서로의 고향 이야기를 나눴다." : null;
        String branchCtx = d.branchContext() ? "유저가 '곁에 남는다' 선택함 (" + (d.branchLevel() == null ? "MINOR" : d.branchLevel())
            + ", 다정함). " + speaker.getName() + "의 이야기를 끝까지 들어 주기로 한다." : null;
        String command = d.command() ? "갑자기 소나기가 쏟아진다" : null;
        String recent = d.recent() ? TheaterBatchGenerator.renderRecentScenes(recentLogs(d, speaker)) : null;
        int target = Math.max(5, Math.min(8, d.chapterTarget() - d.scenesInChapter()));

        TheaterPromptAssembler.AssemblyContext ctx = new TheaterPromptAssembler.AssemblyContext(room, state, world, speaker,
            affections, summary, director.generateChapterPlanHint(state, speaker), branchCtx, target, false,
            d.branchLevel(), command);
        TheaterBatchGenerator.LabInput lab = new TheaterBatchGenerator.LabInput(room, state, speaker,
            d.act() == 4 ? "main_heroine" : cast.size() == 1 ? "single_heroine" : "sample_first", ctx, recent, target,
            d.branchLevel(), branchCtx != null, director.isLastChapterOfAct(state), command != null, branchCtx != null, null);
        return new Input("sample:" + d.id(), null, d.id(), d.label(), lab);
    }

    /** 표본에 쓸 공식 월드·히로인 — 극장 출연 가능한 공식 캐릭터가 가장 많은 월드(동률이면 enum 순서), id 오름차순. */
    record Seed(WorldId world, List<Character> cast) {}

    Seed seed(int need) {
        Seed best = null;
        for (WorldId w : WorldId.values()) {
            List<Character> cs = new ArrayList<>(characters.findByWorldIdAndTheaterAvailableTrueAndHiddenFalse(w));
            cs.removeIf(c -> c.getId() == null || c.getSlug() == null);
            cs.sort(Comparator.comparing(Character::getId));
            if (best == null || cs.size() > best.cast().size()) best = new Seed(w, cs);
            if (cs.size() >= 3) break;
        }
        if (best == null || best.cast().isEmpty())
            throw new BusinessException(ErrorCode.BAD_REQUEST, "내장 표본을 만들 공식 극장 히로인 시드가 없다(characters.theater_available)");
        if (best.cast().size() < need)
            throw new BusinessException(ErrorCode.BAD_REQUEST, "내장 표본에 히로인 " + need + "명이 필요한데 공식 극장 히로인이 "
                + best.cast().size() + "명뿐이다(" + best.world() + ")");
        return best;
    }

    /** 막·챕터·진행 씬·누적 씬을 공개 변경자만으로 맞춘다(초기화 전 누적분을 먼저 넣으면 리셋이 챕터 씬만 0으로 돌린다). */
    static void shape(TheaterState s, SampleDef d) {
        long carry = d.totalScenes() - d.scenesInChapter();
        int resets = (d.act() - 1) + (d.chapter() - 1);
        if (carry > 0 && resets > 0) s.addScenes((int) carry);
        for (int a = 1; a < d.act(); a++) s.advanceToNextAct();
        for (int c = 1; c < d.chapter(); c++) s.completeChapter();
        s.assignChapterTargetScenes(d.chapterTarget());
        if (d.scenesInChapter() > 0) s.addScenes(d.scenesInChapter());
        for (int b = 0; b < d.scenesInChapter() / 6; b++) s.advanceBatch();
    }

    /** 최근 씬 기억용 가상 로그(최신순 — 리포지토리 결과 형태). 대사·나레이션은 중립 문장. */
    static List<TheaterSceneLog> recentLogs(SampleDef d, Character speaker) {
        List<TheaterSceneLog> out = new ArrayList<>();
        int n = Math.min(12, Math.max(1, d.scenesInChapter()));
        for (int k = n - 1; k >= 0; k--) {
            boolean heroine = k % 2 == 0;
            out.add(TheaterSceneLog.builder()
                .chapterNumber(d.chapter())
                .sceneSeqInChapter(d.scenesInChapter() - n + k)
                .narration("창밖으로 저녁 햇살이 기울고, 도서관 안쪽 자리에는 둘만 남았다. 장면 " + (k + 1) + ".")
                .dialogue(heroine ? "오늘은 조금 더 있다 가도 돼?" : "응, 나도 마침 할 게 남았어.")
                .speakerName(heroine ? speaker.getName() : "레오")
                .build());
        }
        return out;
    }

    // ━━━━━━━━━━ 렌더 ━━━━━━━━━━

    /** 그 칸(부스트 여부)이었다면의 코드 모델 — 리졸버(캐릭터 llm_model_name 우선) 결과. */
    public String codeModel(Input in, boolean boost) {
        TheaterBatchGenerator.LabInput l = in.lab();
        return resolver.resolveBatchModel(boost, l.speaker(), l.state(), l.justBranched(), l.isLastChapter());
    }

    /** 운영 코드 경로 메시지(조각 경로 조립기 + 생성기 이음 — 섀도 대조 없이). */
    public TheaterLabPrompt.Messages code(Input in) {
        var p = assembler.assembleBatchPrompt(in.lab().ctx());
        return TheaterLabPrompt.codePath(p.staticRules(), p.dynamicRules(), p.outputFormat(), in.lab().recentScenes());
    }

    /** 동결 오라클 메시지(0b LegacyTheaterPromptAssembler + 생성기 이음) — 게이트 빈 설정 대조용. */
    public TheaterLabPrompt.Messages oracle(Input in) {
        if (legacy == null) throw new IllegalStateException("동결 오라클(LegacyTheaterPromptAssembler) 없음");
        var c = in.lab().ctx();
        var p = legacy.assembleBatchPrompt(new LegacyTheaterPromptAssembler.AssemblyContext(c.room(), c.state(), c.world(),
            c.speakerHeroine(), c.allAffections(), c.rollingSummary(), c.chapterPlanHint(), c.branchContext(),
            c.targetSceneCount(), c.effectiveSecretMode(), c.injectedBranchLevel(), c.activeDirectorCommand()));
        return TheaterLabPrompt.codePath(p.staticRules(), p.dynamicRules(), p.outputFormat(), in.lab().recentScenes());
    }

    /** 기본 조각(조립기 + 최근 씬 + 트리거) — 서버 기본 구성. */
    public List<PromptFragment> defaults(Input in) {
        return TheaterLabPrompt.defaults(assembler.fragments(in.lab().ctx()), in.lab().recentScenes());
    }

    /** 설정 적용 조각. 예외는 그대로 던진다. */
    public List<PromptFragment> apply(Input in, PromptLabConfig cfg) {
        return TheaterLabPrompt.apply(assembler, in.lab().ctx(), in.lab().recentScenes(), cfg);
    }

    /**
     * 실제 방의 유저 정보 가림 — 아바타 이름·페르소나(원문·살균본)·유저 닉네임(정확 일치, 긴 값부터). 2자 미만은 가리지 않는다.
     * 내장 표본은 가상 데이터라 그대로.
     */
    public UnaryOperator<String> masker(Input in) {
        if (in.synthetic()) return UnaryOperator.identity();
        TheaterState st = in.lab().state();
        User user = in.lab().room().getUser();
        Map<String, String> repl = new LinkedHashMap<>();
        List<String> personas = new ArrayList<>();
        if (st.getAvatarPersonaText() != null) {
            personas.add(st.getAvatarPersonaText());
            try {
                personas.add(guard.sanitizePersona(st.getAvatarPersonaText()));
            } catch (RuntimeException ignored) { }
        }
        for (String p : personas) if (p != null && p.strip().length() >= 2) repl.putIfAbsent(p.strip(), MASK_PERSONA);
        if (st.getAvatarName() != null && st.getAvatarName().strip().length() >= 2) repl.putIfAbsent(st.getAvatarName().strip(), MASK_AVATAR);
        if (user != null && user.getNickname() != null && user.getNickname().strip().length() >= 2)
            repl.putIfAbsent(user.getNickname().strip(), MASK_NICKNAME);
        List<Map.Entry<String, String>> ordered = new ArrayList<>(repl.entrySet());
        ordered.sort((a, b) -> Integer.compare(b.getKey().length(), a.getKey().length()));
        return s -> {
            if (s == null || s.isEmpty()) return s;
            String out = s;
            for (Map.Entry<String, String> e : ordered) out = out.replace(e.getKey(), e.getValue());
            return out;
        };
    }
}
