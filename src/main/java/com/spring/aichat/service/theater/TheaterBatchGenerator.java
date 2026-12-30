package com.spring.aichat.service.theater;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.spring.aichat.config.OpenAiProperties;
import com.spring.aichat.domain.character.Character;
import com.spring.aichat.domain.character.CharacterRepository;
import com.spring.aichat.domain.chat.ChatRoom;
import com.spring.aichat.domain.enums.BranchLevel;
import com.spring.aichat.domain.enums.ChatModePolicy;
import com.spring.aichat.domain.enums.EmotionTag;
import com.spring.aichat.domain.enums.RelationStatus;
import com.spring.aichat.domain.theater.*;
import com.spring.aichat.dto.theater.LlmSceneBatchOutput;
import com.spring.aichat.dto.theater.TheaterResponses.*;
import com.spring.aichat.exception.ExternalApiException;
import com.spring.aichat.external.OpenRouterClient;
import com.spring.aichat.service.illustration.BackgroundGenerationService;
import com.spring.aichat.service.prompt.TheaterPromptAssembler;
import com.spring.aichat.service.prompt.TheaterPromptAssembler.AssemblyContext;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.*;

/**
 * [Phase 5.5-Theater-Polish] Theater 배치 생성 서비스
 *
 * [v2 변경점]
 * 1. MongoDB Scene 로그 저장 — 대화 기록 조회 + 장기 기억 기반
 * 2. 호감도 델타 강력 클램프 — 배치당 최대 ±2로 제한
 * 3. 최근 씬 프롬프트 주입 — 장기 기억 연속성 (이전 10씬 요약)
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TheaterBatchGenerator {

    private final com.spring.aichat.external.HeavyJsonClient heavyJsonClient;
    private final TheaterPromptAssembler promptAssembler;
    private final com.spring.aichat.service.prompt.fragment.PromptShadowComparator promptShadow;
    private final TheaterBatchCacheService batchCache;
    private final TheaterDirectorEngine directorEngine;
    // [2026-07-31 에픽 A] enum PK 브리지 — 공식/UGC 월드 단일 뷰
    private final com.spring.aichat.service.story.WorldViewService worldViewService;
    private final CharacterRepository characterRepository;
    private final TheaterHeroineAffectionRepository affectionRepository;
    private final TheaterSceneLogRepository sceneLogRepository;
    /** [Phase 5.5 UX Polish · R3] 명령어 사용 마킹용 — wasUsed/usedAt/usedInBatchId */
    private final TheaterDirectorNoteRepository directorNoteRepository;
    /** [Phase 5.5 UX Polish · R6] AUTO_MOMENT / CHAPTER_END 노트 + 일러스트 통합 */
    private final TheaterAutoNoteService autoNoteService;
    /** [Phase 5.5 UX Polish · R6] 배치 도착 시 location prefetch */
    private final BackgroundGenerationService backgroundGenerationService;
    private final OpenAiProperties openAiProperties;
    private final ObjectMapper objectMapper;
    // [Phase III · 작업 3] 2단 모델 라우팅
    private final TheaterModelResolver modelResolver;
    /** [프롬프트 실험실 3단계] 배치 호출 실험실 런타임 — 라이브 설정이 없으면 운영 코드 경로 그대로. */
    private final com.spring.aichat.service.promptlab.TheaterBatchLab batchLab;

    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
    //  배치 호출 코드값 ([프롬프트 실험실 3단계] 상수로 이름만 붙였다 — 값은 종전 리터럴 그대로)
    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━

    public static final String BATCH_TRIGGER = "Generate the next batch now.";
    public static final int BATCH_MAX_TOKENS = 4000;
    public static final double BATCH_TEMPERATURE = 0.9;

    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
    //  호감도 클램프 상수 (v2 추가)
    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━

    /** 배치당 히로인별 호감도 변화 최대 절대값 */
    private static final int AFFECTION_DELTA_MAX_PER_BATCH = 2;

    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
    //  배치 생성 파라미터
    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━

    /**
     * GenerateParams
     *
     * @param room                   ChatRoom
     * @param state                  Theater 세션 상태
     * @param hintedSpeakerHeroineId 화자 힌트 (LOCATION 분기 후 등)
     * @param branchContext          분기 컨텍스트 (Redis에서 consume된 값)
     * @param effectiveSecretMode    시크릿 모드 활성 여부
     * @param justBranched           [Phase III · 작업 3]
     *                               직전 턴에 분기 적용이 있었는지.
     *                               true면 ModelResolver가 proModel을 선택.
     * @param injectedBranchLevel    [Phase 5.5 UX Polish · R2]
     *                               이번 배치 끝에 강제 발생시킬 분기 레벨
     *                               ("MINOR"/"MAJOR"/"CLIMAX") or null.
     *                               TheaterService가 decideBranchAfterBatch()로 결정 후 주입.
     * @param activeDirectorCommand  [Phase 5.5 UX Polish · R3]
     *                               유저가 발동한 검증 통과 명령어 텍스트 or null.
     *                               1배치 일회성으로 프롬프트에 흡수.
     */
    public record GenerateParams(
        ChatRoom room,
        TheaterState state,
        Long hintedSpeakerHeroineId,
        String branchContext,
        boolean effectiveSecretMode,
        boolean justBranched,
        String injectedBranchLevel,
        String activeDirectorCommand
    ) {
        /** 하위 호환 — 5-인자 호출부 (모든 신규 필드 null/false) */
        public GenerateParams(ChatRoom room, TheaterState state,
                              Long hintedSpeakerHeroineId, String branchContext,
                              boolean effectiveSecretMode) {
            this(room, state, hintedSpeakerHeroineId, branchContext,
                effectiveSecretMode, false, null, null);
        }

        /** 하위 호환 — 6-인자 호출부 (작업 3까지의 시그니처) */
        public GenerateParams(ChatRoom room, TheaterState state,
                              Long hintedSpeakerHeroineId, String branchContext,
                              boolean effectiveSecretMode, boolean justBranched) {
            this(room, state, hintedSpeakerHeroineId, branchContext,
                effectiveSecretMode, justBranched, null, null);
        }
    }

    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
    //  엔트리포인트
    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━

    public SceneBatch generateNextBatch(GenerateParams params) {
        long startMs = System.currentTimeMillis();
        ChatRoom room = params.room();
        TheaterState state = params.state();

        // [2026-07-31 에픽 A] 공식/UGC 공용 월드 뷰 — enum PK 브리지
        com.spring.aichat.domain.world.WorldRef worldRef = state.getWorldRef();
        if (worldRef == null) {
            throw new IllegalStateException("Theater state without world: room=" + room.getId());
        }
        com.spring.aichat.service.story.WorldView world = worldViewService.resolve(worldRef);

        // [에픽 A 리뷰픽스] UGC 세션 접근 재검증 — 월드 재잠금(수정 시 NONE 리셋)·캐릭터 철회 후
        // 진행 중 극이 계속 서빙되던 우회로 차단. requestNextBatch·prefetch가 모두 이 관문을 지난다
        // (V2 STORY의 blockIfUgcStoryInaccessible과 동일 기준).
        if (worldRef.isUgc()) {
            Long ownerId = room.getUser().getId();
            com.spring.aichat.domain.ugc.UgcWorld ugcWorld = world.ugc();
            if (!ugcWorld.isOwnedBy(ownerId)
                && ugcWorld.getReviewStatus() != com.spring.aichat.domain.ugc.WorldReviewStatus.APPROVED) {
                throw new com.spring.aichat.exception.BusinessException(
                    com.spring.aichat.exception.ErrorCode.FORBIDDEN, "이 세계관은 더 이상 이용할 수 없어요.");
            }
            boolean anyBlocked = affectionRepository.findByRoom_Id(room.getId()).stream()
                .map(TheaterHeroineAffection::getCharacter)
                .filter(java.util.Objects::nonNull)
                .anyMatch(c -> c.isUgc() && !c.isAccessibleBy(ownerId));
            if (anyBlocked) {
                throw new com.spring.aichat.exception.BusinessException(
                    com.spring.aichat.exception.ErrorCode.FORBIDDEN, "이 캐릭터는 더 이상 극에 출연할 수 없어요.");
            }
        }

        Character speaker = directorEngine.decideNextSpeakerHeroine(
            room, state, params.hintedSpeakerHeroineId());

        List<TheaterHeroineAffection> allAffections = affectionRepository
            .findByRoom_Id(room.getId());

        String chapterPlanHint = directorEngine.generateChapterPlanHint(state, speaker);
        String rollingSummary = batchCache.getRollingSummary(room.getId()).orElse(null);

        // [v2] 최근 씬 요약 주입 — 장기 기억 연속성
        String recentScenesMemory = buildRecentScenesMemory(room.getId(), state);

        int targetSize = decideBatchSize(state);

        // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
        //  [Phase 5.5 UX Polish · R2] 결정론적 분기 결정
        // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
        //  params에 명시된 값이 있으면 그것 우선(테스트/특수 진입), 없으면 DirectorEngine.
        //  null이면 분기 없음 (LOCATION 분기는 별도 경로이므로 여기서 처리하지 않음).
        String resolvedBranchLevel = params.injectedBranchLevel();
        if (resolvedBranchLevel == null) {
            BranchLevel computed = directorEngine.decideBranchAfterBatch(
                state, targetSize, state.getChapterTargetScenes());
            resolvedBranchLevel = computed != null ? computed.name() : null;
        }

        // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
        //  [Phase 5.5 UX Polish · R3] 활성 감독 명령어 consume
        // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
        //  params에 명시된 값이 있으면 그것 우선(테스트/특수 진입).
        //  없으면 Redis 활성 큐에서 consume — 1회 사용 후 자동 폐기.
        //  consume된 명령어의 noteId는 응답 처리 후 wasUsed 마킹용으로 보관.
        String resolvedDirectorCommand = params.activeDirectorCommand();
        Long consumedCommandNoteId = null;
        if (resolvedDirectorCommand == null) {
            var consumed = batchCache.consumeActiveDirectorCommand(room.getId());
            if (consumed.isPresent()) {
                resolvedDirectorCommand = consumed.get().text();
                consumedCommandNoteId = consumed.get().noteId();
                log.info("🎬 [BATCH-GEN] Director command consumed | roomId={} | noteId={}",
                    room.getId(), consumedCommandNoteId);
            }
        }

        AssemblyContext promptCtx = new AssemblyContext(
            room, state, world, speaker, allAffections,
            rollingSummary, chapterPlanHint, params.branchContext(),
            targetSize, params.effectiveSecretMode(),
            // [R2/R3] 결정론적 분기 + 감독 명령어 주입
            resolvedBranchLevel,
            resolvedDirectorCommand
        );

        // [프롬프트 실험실 0d] 섀도 대조 — 동결 오라클과 바이트 비교. 불일치면 오라클 결과를 대신 쓴다(유저 영향 0).
        var payload = promptShadow.compareTheater(promptCtx, promptAssembler.assembleBatchPrompt(promptCtx));

        // [v2] 최근 씬 메모리를 dynamic rules에 이어붙임
        String augmentedDynamicRules = payload.dynamicRules();
        if (recentScenesMemory != null && !recentScenesMemory.isBlank()) {
            augmentedDynamicRules = augmentedDynamicRules + "\n\n" + recentScenesMemory;
        }

        String systemPrompt = payload.staticRules() + "\n\n" + augmentedDynamicRules
            + "\n\n" + payload.outputFormat();

        log.info("🎭 [BATCH-GEN] Request | roomId={} | batchId={} | speaker={} | targetSize={} | branch={} | cmd={}",
            room.getId(), state.getCurrentBatchId(), speaker.getName(), targetSize,
            params.injectedBranchLevel(), params.activeDirectorCommand() != null ? "active" : "none");

        // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
        //  [프롬프트 실험실 3단계] LLM 호출 — 라이브 설정이 없으면(킬 스위치 포함) 종전 invokeLlm과 같은 요청 1회.
        //  라이브 설정이 있으면 그 칸(부스트 여부)·블록으로 호출하고, 실패·파싱·검증 실패면 운영 코드 경로로 1회 다시 만든다.
        //  예외 의미는 종전 그대로: 호출(파싱 포함) 실패 → "Theater 배치 생성에 실패했습니다: …", validateBatch 실패 → 그 예외 그대로.
        // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
        com.spring.aichat.service.promptlab.TheaterBatchLab.Generated generated;
        try {
            // [Phase III · 작업 3] 2단 모델 라우팅 — 분기 직후 또는 마지막 Chapter면 proModel
            boolean isLastChapter = directorEngine.isLastChapterOfAct(state);
            String codeModel = modelResolver.resolveBatchModel(
                room.getUser(), speaker, state, params.justBranched(), isLastChapter);
            log.info("🎭 [BATCH-GEN] model={} | speaker={} | justBranched={} | lastChapter={}",
                codeModel, speaker.getName(), params.justBranched(), isLastChapter);
            generated = batchLab.generate(new com.spring.aichat.service.promptlab.TheaterBatchLab.Request(
                    room.getId(), state.getCurrentAct().getNumber(), state.getCurrentChapter(), state.getCurrentBatchId(),
                    boostOf(room), promptCtx, recentScenesMemory, systemPrompt, codeModel),
                call -> invokeLlm(call, params.effectiveSecretMode() || room.isSecretModeActive() || !call.model().equals(codeModel)), out -> validateBatch(out, speaker, targetSize));
        } catch (com.spring.aichat.service.promptlab.TheaterBatchLab.ValidationFailed v) {
            throw v.original();
        } catch (Exception e) {
            Exception cause = e instanceof com.spring.aichat.service.promptlab.TheaterBatchLab.InvokeFailed f ? f.original() : e;
            log.error("🎭 [BATCH-GEN] LLM call failed | roomId={} | batchId={}: {}",
                room.getId(), state.getCurrentBatchId(), cause.getMessage());
            throw new ExternalApiException("Theater 배치 생성에 실패했습니다: " + cause.getMessage());
        }
        LlmSceneBatchOutput llmOutput = generated.output();

        SceneBatch batch = convertToSceneBatch(state, speaker, allAffections, llmOutput);

        // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
        //  [Phase 5.5 UX Polish · R2] 결정론적 분기 강제
        // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
        //  resolvedBranchLevel이 있는데 LLM이 branchSignal을 빠뜨렸다면
        //  백엔드가 강제로 채워준다. 이렇게 해야 분기 빈도가 보장됨.
        //  또한 MAJOR가 발동된 경우 state에 마킹하여 같은 Chapter의 두 번 발동 차단.
        if (resolvedBranchLevel != null && !resolvedBranchLevel.isBlank()) {
            String level = resolvedBranchLevel.toUpperCase(Locale.ROOT);
            BranchSignal incoming = batch.branchSignal();
            if (incoming == null || incoming.level() == null
                || !level.equalsIgnoreCase(incoming.level())) {
                // LLM이 빠뜨렸거나 다른 레벨로 응답 → 백엔드가 보정
                String forcedContext = (incoming != null && incoming.context() != null)
                    ? incoming.context()
                    : "주인공이 결정의 순간을 마주한다.";
                batch = new SceneBatch(
                    batch.batchId(), batch.actNumber(), batch.chapterNumber(),
                    batch.speakerHeroineId(), batch.speakerHeroineName(),
                    batch.scenes(), batch.chapterEndAfter(),
                    new BranchSignal(level, forcedContext),
                    // [적대적 리뷰 P3] 9번째 인자는 `nextBatchPrefetched`다 — 여기에
                    //   `locationChoiceAfter()`(파생 메서드)를 넘기고 있었다. 둘 다 boolean이라
                    //   컴파일은 통과하지만, 서버가 분기 신호를 강제 보정할 때마다 응답의
                    //   '다음 배치 프리페치됨' UX 힌트가 '이 배치가 LOCATION 분기인가'로 뒤바뀌어 나갔다.
                    //   강제 보정은 LLM이 신호를 빠뜨릴 때마다 발동하므로 빈도가 낮지 않다.
                    batch.nextBatchPrefetched(),
                    batch.heroineAffectionDeltas()
                );
                log.warn("🎭 [BATCH-GEN] Forced branch signal | injected={} | LLM-returned={} | roomId={}",
                    level, incoming != null ? incoming.level() : "null", room.getId());
            }
            // MAJOR 발동 시 state 마킹 (같은 Chapter 재발동 방지)
            if ("MAJOR".equals(level)) {
                state.markMajorBranchDoneInChapter();
            }
        } else if (batch.branchSignal() != null) {
            // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
            //  [적대적 리뷰 P2-d ①] LLM 자작 분기 신호를 버린다
            // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
            //  분기 발생 여부의 정본은 DirectorEngine이다(resolvedBranchLevel). 디렉터가
            //  '분기 없음'으로 결정한 배치에서 LLM이 제 마음대로 branch_signal을 채우면,
            //  그 값이 그대로 실려 나가 **오퍼 발급의 정본**이 되어 버린다. 구 코드에는
            //  MINOR 폴백이 있어 이런 케이스를 흡수했지만 서버 확정으로 옮긴 뒤에는
            //  미지 문자열·LOCATION이 그대로 분기 흐름을 열거나 400을 낳는다.
            //  근본 처방은 여기서 정규화해 **애초에 신호를 만들지 않는 것**이다.
            //  (미지 레벨의 2차 방어는 TheaterBranchService.normalizeSceneLevel의 MINOR 강등.)
            log.warn("🎭 [BATCH-GEN] Dropped LLM-authored branch signal (director decided none) "
                    + "| roomId={} | level={}", room.getId(), batch.branchSignal().level());
            batch = new SceneBatch(
                batch.batchId(), batch.actNumber(), batch.chapterNumber(),
                batch.speakerHeroineId(), batch.speakerHeroineName(),
                batch.scenes(), batch.chapterEndAfter(),
                null,
                batch.nextBatchPrefetched(),
                batch.heroineAffectionDeltas()
            );
        }

        // ─── [v2] Scene 로그 MongoDB 영구 저장 ───
        persistSceneLogs(room, state, speaker, batch);

        // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
        //  [Phase 5.5 UX Polish · R3] 명령어 사용 마킹
        // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
        //  consume된 명령어 noteId가 있으면 DB에 wasUsed=true / usedAt / usedInBatchId 마킹.
        //  실패해도 본 흐름엔 영향 없음 (try-catch 격리).
        if (consumedCommandNoteId != null) {
            try {
                directorNoteRepository.findById(consumedCommandNoteId).ifPresent(n -> {
                    n.markUsed(state.getCurrentBatchId());
                    directorNoteRepository.save(n);
                });
                log.debug("🎬 [BATCH-GEN] Command marked used | noteId={}", consumedCommandNoteId);
            } catch (Exception e) {
                log.warn("🎬 [BATCH-GEN] Mark command-used failed (non-fatal): noteId={}, err={}",
                    consumedCommandNoteId, e.getMessage());
            }
        }

        // ─── 캐시 저장 ───
        // [프롬프트 실험실 3단계] 이 배치를 만든 실험실 버전(0 = 운영 코드 경로)을 캐시 본문에 함께 남긴다(SceneBatch 응답은 그대로).
        //   폴백이면 labVersion 0 + labFallback "v{원인 라이브 버전}:{사유}"(리뷰 하-8).
        batchCache.putBatch(room.getId(), state.getCurrentBatchId(), batch, generated.labVersion(),
            generated.fallbackReason() == null ? null : "v" + generated.liveVersion() + ":" + generated.fallbackReason());
        batchCache.putRawBatch(room.getId(), state.getCurrentBatchId(), llmOutput);
        if (llmOutput.rollingSummary() != null && !llmOutput.rollingSummary().isBlank()) {
            batchCache.putRollingSummary(room.getId(), llmOutput.rollingSummary());
        }

        // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
        //  [Phase 5.5 UX Polish · R6] AUTO_MOMENT / CHAPTER_END 자동 캡처
        // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
        //  1. 호감도 ±2 검출 → AUTO_MOMENT 노트 + 일러스트 트리거
        //  2. chapterEnd 시 → CHAPTER_END 노트 + 일러스트 트리거
        //  실패해도 본 흐름엔 영향 없음 (autoNoteService 자체에 try-catch).
        captureAutoMomentsFromBatch(room, state, batch);
        if (batch.chapterEndAfter()) {
            captureChapterEndFromBatch(room, state, llmOutput, batch);
        }

        // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
        //  [Phase 5.5 UX Polish · R6] Location prefetch
        // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
        //  배치 내 location 변화 검출 → 백그라운드 prefetch.
        //  유저가 씬을 한 장씩 넘기는 동안 배경이 미리 준비되어 latency 마스킹.
        prefetchBatchLocations(speaker.getId(), batch);

        long elapsed = System.currentTimeMillis() - startMs;
        log.info("🎭 [BATCH-GEN] Complete | roomId={} | batchId={} | scenes={} | {}ms",
            room.getId(), state.getCurrentBatchId(),
            batch.scenes() == null ? 0 : batch.scenes().size(), elapsed);

        return batch;
    }

    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
    //  [프롬프트 실험실 3단계] 미리보기·시험·게이트용 입력 수집 — 읽기 전용
    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━

    /**
     * "지금 이 방에서 다음 배치를 만든다면"의 조립 입력. generateNextBatch와 같은 값을 모으되 부수효과가 없다.
     *
     * @param speakerDecision 화자 결정 경로(forced·room_character·single_heroine·hint·chapter_current·main_heroine·seeded_random)
     * @param hintedHeroineId peek한 화자 hint(없으면 null)
     */
    public record LabInput(ChatRoom room, TheaterState state, Character speaker, String speakerDecision,
                           AssemblyContext ctx, String recentScenes, int targetSize, String branchLevel,
                           boolean justBranched, boolean isLastChapter, boolean directorCommandActive,
                           boolean branchContextActive, Long hintedHeroineId) {}

    /**
     * [프롬프트 실험실 3단계 · docs/67 §4 "턴 입력 스냅샷 수집기"] 실제 배치와 같은 입력을 <b>읽기 전용</b>으로 모은다.
     * <ul>
     *   <li>1회용 값(분기 컨텍스트·감독 명령·화자 hint)은 <b>peek</b>만 한다 — consume하면 실제 다음 배치가 그 값을 잃는다.</li>
     *   <li>화자는 실제 진행용 난수원을 쓰지 않고 (방·막·챕터·배치)로 시드를 고정한 난수원으로 1회 결정한다 — 같은 상태에서는
     *       미리보기·시험·게이트가 같은 화자를 본다(실제 배치는 Act 1~3 다인 히로인에서 다른 화자가 나올 수 있다).</li>
     *   <li>UGC 접근 재검증·DB·Redis·Mongo 쓰기·명령 사용 마킹·캐시 저장·프리페치 없음. 호출자는 읽기 전용 트랜잭션 안에서 부른다.</li>
     * </ul>
     *
     * @param forcedSpeakerId 화자 지정(이 방 히로인 id) — null이면 위 규칙
     */
    public LabInput collectLabInput(ChatRoom room, TheaterState state, Long forcedSpeakerId) {
        com.spring.aichat.domain.world.WorldRef worldRef = state.getWorldRef();
        if (worldRef == null) {
            throw new IllegalStateException("Theater state without world: room=" + room.getId());
        }
        com.spring.aichat.service.story.WorldView world = worldViewService.resolve(worldRef);
        List<TheaterHeroineAffection> allAffections = affectionRepository.findByRoom_Id(room.getId());
        Long hint = batchCache.peekHeroineHint(room.getId()).orElse(null);
        String branchContext = batchCache.peekBranchContext(room.getId(), "active").orElse(null);

        Character speaker;
        String decision;
        if (forcedSpeakerId != null) {
            speaker = allAffections.stream().map(TheaterHeroineAffection::getCharacter)
                .filter(c -> c != null && forcedSpeakerId.equals(c.getId())).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("이 방의 히로인이 아니다: speakerId=" + forcedSpeakerId));
            decision = "forced";
        } else {
            // 막은 번호로 — enum hashCode는 JVM 기동마다 바뀐다(리뷰 하-4)
            long seed = java.util.Objects.hash(room.getId(),
                state.getCurrentAct() == null ? 0 : state.getCurrentAct().getNumber(), state.getCurrentChapter(),
                state.getCurrentBatchId(), state.getScenesInCurrentChapter());
            speaker = directorEngine.decideNextSpeakerHeroine(room, state, hint, new Random(seed));
            decision = speakerDecision(allAffections, state, hint);
        }

        String chapterPlanHint = directorEngine.generateChapterPlanHint(state, speaker);
        String rollingSummary = batchCache.getRollingSummary(room.getId()).orElse(null);
        String recentScenesMemory = buildRecentScenesMemory(room.getId(), state);
        int targetSize = decideBatchSize(state);
        BranchLevel computed = directorEngine.decideBranchAfterBatch(state, targetSize, state.getChapterTargetScenes());
        String branchLevel = computed != null ? computed.name() : null;
        String command = batchCache.peekActiveDirectorCommand(room.getId())
            .map(TheaterBatchCacheService.ActiveDirectorCommand::text).orElse(null);

        // 시크릿은 운영 호출부(TheaterService)와 같이 false 고정
        AssemblyContext ctx = new AssemblyContext(room, state, world, speaker, allAffections, rollingSummary,
            chapterPlanHint, branchContext, targetSize, false, branchLevel, command);
        return new LabInput(room, state, speaker, decision, ctx, recentScenesMemory, targetSize, branchLevel,
            branchContext != null, directorEngine.isLastChapterOfAct(state), command != null, branchContext != null, hint);
    }

    /**
     * [프롬프트 실험실 3단계] 실험실 칸(NORMAL/BOOST) 선택용 부스트 여부. 읽기 실패(분리된 지연 프록시 등)는 false —
     * 이 값은 실험실 칸 선택·실행 기록에만 쓰이고 운영 코드 경로 요청(리졸버는 따로 User를 본다)에는 영향이 없다.
     */
    static boolean boostOf(ChatRoom room) {
        try {
            return room.getUser() != null && Boolean.TRUE.equals(room.getUser().getBoostMode());
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** decideNextSpeakerHeroine의 분기 순서를 그대로 따라 화자 결정 경로 이름만 낸다(표시용). */
    static String speakerDecision(List<TheaterHeroineAffection> affections, TheaterState state, Long hint) {
        if (affections.isEmpty()) return "room_character";
        if (affections.size() == 1) return "single_heroine";
        if (hint != null && affections.stream().anyMatch(a -> a.getCharacter().getId().equals(hint))) return "hint";
        if (state.getCurrentHeroineId() != null && state.getScenesInCurrentChapter() > 0
            && affections.stream().anyMatch(a -> a.getCharacter().getId().equals(state.getCurrentHeroineId())))
            return "chapter_current";
        if (state.getCurrentAct() == com.spring.aichat.domain.enums.TheaterAct.ACT_4_RESOLUTION) return "main_heroine";
        return "seeded_random";
    }

    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
    //  [Phase 5.5 UX Polish · R6] 자동 노트 트리거 헬퍼
    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━

    /**
     * 배치의 heroineAffectionDeltas에서 ±2(또는 그 이상)를 잡아 AUTO_MOMENT 캡처.
     * 한 배치당 여러 히로인의 큰 변동이 있을 수 있지만, 비용 절감을 위해
     * 절대값이 가장 큰 1명만 트리거 (결정적 순간 1회).
     */
    private void captureAutoMomentsFromBatch(ChatRoom room, TheaterState state, SceneBatch batch) {
        if (batch.heroineAffectionDeltas() == null || batch.heroineAffectionDeltas().isEmpty()) return;

        Long topHeroineId = null;
        int topAbs = 0;
        int topDelta = 0;
        for (Map.Entry<Long, Integer> e : batch.heroineAffectionDeltas().entrySet()) {
            int delta = e.getValue() == null ? 0 : e.getValue();
            int abs = Math.abs(delta);
            if (abs >= AFFECTION_DELTA_MAX_PER_BATCH && abs > topAbs) {
                topAbs = abs;
                topDelta = delta;
                topHeroineId = e.getKey();
            }
        }
        if (topHeroineId == null) return;

        Character heroine = characterRepository.findById(topHeroineId).orElse(null);
        if (heroine == null) return;

        String sceneRefId = state.getCurrentBatchId() + ":auto-moment";
        autoNoteService.captureAffectionMoment(room, state, heroine, topDelta, sceneRefId);
    }

    /**
     * Chapter 종료 직전 호출 — 호감도 1위 히로인을 일러스트 화자로 캡처.
     */
    private void captureChapterEndFromBatch(ChatRoom room, TheaterState state,
                                            LlmSceneBatchOutput out, SceneBatch batch) {
        // LLM이 batch_meta.chapter_title을 제공했다면 사용
        String chapterTitle = (out.batchMeta() != null) ? out.batchMeta().chapterTitle() : null;

        // 호감도 1위 히로인 (이번 Chapter 누적 — 일러스트 화자)
        Character leader = pickLeaderHeroine(room.getId());
        autoNoteService.captureChapterEnd(room, state, chapterTitle, leader);
    }

    private Character pickLeaderHeroine(Long roomId) {
        try {
            return affectionRepository.findByRoom_Id(roomId).stream()
                .max(Comparator.comparingInt(TheaterHeroineAffection::getAffection))
                .map(TheaterHeroineAffection::getCharacter)
                .orElse(null);
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * 배치의 location 변화를 검출 → 새 location마다 BackgroundGenerationService.resolveBackground 호출.
     *
     * 효과:
     *  - cache HIT면 즉시 반환 (URL이 이미 있음 — Redis 캐시 업데이트)
     *  - cache MISS면 BackgroundGenerationService 내부에서 비동기 생성 트리거
     *
     * 이미 본 location은 Set으로 dedup. 비동기 호출이라 본 흐름 블로킹 없음.
     * 동일 batch 내 같은 character의 같은 location/time은 한 번만 prefetch.
     */
    private void prefetchBatchLocations(Long characterId, SceneBatch batch) {
        if (batch.scenes() == null || batch.scenes().isEmpty()) return;

        Set<String> seen = new HashSet<>();
        for (TheaterScene scene : batch.scenes()) {
            String loc = scene.location();
            String time = scene.time();
            if (loc == null || loc.isBlank()) continue;
            String key = loc + "|" + (time == null ? "" : time);
            if (!seen.add(key)) continue;
            try {
                // [Phase 6-Illust] Theater enum location은 canonical_key 없음 (null 전달 — 폴백으로 loc 직해싱).
                //                  Secret Mode 분기 불필요 (Theater는 currently public BGM/BG track 사용).
                var result = backgroundGenerationService.resolveBackground(
                    loc,           // locationName
                    null,          // canonicalKey — enum 기반이므로 부재 (폴백)
                    null,          // locationDescription — enum location은 정적 묘사 사용
                    time,
                    characterId
                );
                if (result != null && !result.cacheHit()) {
                    backgroundGenerationService.generateBackgroundAsync(
                        loc,           // locationName
                        null,          // canonicalKey
                        null,          // locationDescription
                        time,
                        characterId,
                        null,          // world — 옵션 A: 미사용
                        false          // secretMode — Theater 모드는 Fal.ai 트랙
                    );
                }
            } catch (Exception e) {
                log.debug("🎭 [BG-PREFETCH] failed for {}/{}: {}", loc, time, e.getMessage());
            }
        }
        log.debug("🎭 [BG-PREFETCH] checked {} unique locations | charId={}", seen.size(), characterId);
    }

    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
    //  [v2] Scene 로그 영구 저장
    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━

    private void persistSceneLogs(ChatRoom room, TheaterState state, Character speaker, SceneBatch batch) {
        if (batch.scenes() == null || batch.scenes().isEmpty()) return;

        long globalSeqStart = state.getTotalSceneCount();
        int chapterSeqStart = state.getScenesInCurrentChapter();

        List<TheaterSceneLog> logs = new ArrayList<>();
        int idx = 0;
        for (TheaterScene scene : batch.scenes()) {
            String speakerType;
            Long heroineId = null;
            String speakerName = scene.speakerName();

            if (speakerName == null || speakerName.isBlank()) {
                speakerType = null; // 나레이션 only
            } else if (speakerName.equals(state.getAvatarName())
                || "AVATAR".equalsIgnoreCase(speakerName)) {
                speakerType = "AVATAR";
            } else {
                speakerType = "HEROINE";
                heroineId = speaker.getId();
            }

            EmotionTag emotion = parseEmotion(scene.emotion());

            logs.add(TheaterSceneLog.builder()
                .roomId(room.getId())
                .actNumber(state.getCurrentAct().getNumber())
                .chapterNumber(state.getCurrentChapter())
                .batchId(state.getCurrentBatchId())
                .sceneIndexInBatch(idx)
                .sceneSeqInChapter(chapterSeqStart + idx)
                .globalSceneSeq(globalSeqStart + idx)
                .narration(scene.narration())
                // [Phase 5.5 UX Polish · R1] innerNarration 필드는 의미상 protagonist의 속내로 정확히 사용.
                //   MongoDB 필드명은 그대로 유지(인덱스 호환), Java 변수의 의미만 정정.
                .innerNarration(scene.protagonistInner())
                .heroineInner(scene.heroineInner())
                .dialogue(scene.dialogue())
                .speakerType(speakerType)
                .speakerName(speakerName)
                .heroineId(heroineId)
                .sceneType(scene.sceneType())
                .emotion(emotion)
                .expressionId(scene.expressionId())
                .expressionImageUrl(scene.expressionImageUrl())
                .location(scene.location())
                .timeOfDay(scene.time())
                .outfit(scene.outfit())
                .bgmMode(scene.bgmMode())
                .illustrationUrl(scene.illustrationUrl())
                .statReflectionHint(scene.statReflectionHint())
                .build());
            idx++;
        }

        try {
            // [D-5.4] ★ 같은 좌표를 먼저 비운다 — 재생성이 append가 아니라 overwrite가 되게.
            //
            //   이 컬렉션의 복합 인덱스 3개에 unique가 없고, 이 메서드는 배치 '생성' 시점에
            //   무조건 돈다. 그런데 seq가 전부 state 현재값에서 파생되므로, 같은 배치가 다시
            //   생성되면 **같은 자리에 행이 하나 더 쌓인다.** 유저에게는 같은 장면이 두 번
            //   보이고, 최근 기억 주입도 중복된 장면을 프롬프트에 넣는다.
            //
            //   실제 도달 경로는 둘이다(문서가 적은 4개가 아니다):
            //     ① 세이브 로드 — 캐시를 비우고 seq를 되돌린 뒤 다시 진행한다
            //     ② 배치 캐시 TTL(6시간) 만료 — state는 안 움직였는데 캐시만 사라져 재생성된다
            //   난입은 UI 경로가 아니고(D-29c로 노브까지 닫혔다), 분기 확정은 소비 후
            //   무효화 지점을 currentBatchId로 잡아 중복을 만들지 않는다.
            //
            //   삭제를 '생성 실패해도 배치를 죽이지 않는다'는 기존 try 안에 둔 것은 의도다 —
            //   로그 정합 때문에 유저의 배치 생성이 실패하면 안 된다.
            //
            //   ★★ 프리페치 결합 경고 — 이 삭제는 **프리페치가 죽어 있다는 전제** 위에 있다.
            //     좌표가 전부 state 현재값이라(D-5.1/5.2: 프리페치는 state를 전진시키지 않은 채
            //     generateNextBatch를 부른다) 프리페치가 되살아나면 이 삭제가
            //     **유저가 지금 보고 있는 배치 N의 로그를 지우고 다른 LLM 롤로 덮는다.**
            //     종전에는 행이 하나 더 쌓이는 additive 결함이었는데, 파괴적으로 바뀐다.
            //     지금 이걸 막는 것은 TheaterService의 워터마크 가드 하나뿐이고,
            //     그 주석이 스스로 "D-5.6이 **우연히** 막고 있을 뿐"이라 적어 두었다.
            //   → **미리 만들기를 되살리는 커밋(§H)은 이 삭제를 반드시 함께 봐야 한다.**
            //     그 커밋에서 persistSceneLogs를 onBatchConsumed로 옮기면(원래 (A)안) 둘 다 닫힌다.
            //   ★ 순서: **읽기 → 저장 → 삭제.** delete-then-save로 하면 저장이 실패했을 때
            //     기존 로그만 사라지고 새 로그는 없는 상태가 남는다(append-only 시절보다 나쁘다).
            //     이 순서면 최악이 '중복이 남는다' = 종전 증상으로 떨어진다.
            List<TheaterSceneLog> stale = sceneLogRepository
                .findByRoomIdAndActNumberAndChapterNumberAndBatchId(
                    room.getId(), state.getCurrentAct().getNumber(),
                    state.getCurrentChapter(), state.getCurrentBatchId());
            sceneLogRepository.saveAll(logs);
            if (!stale.isEmpty()) sceneLogRepository.deleteAll(stale);
            log.debug("🎭 [SCENE-LOG] Persisted {} scenes | roomId={} | batchId={}",
                logs.size(), room.getId(), state.getCurrentBatchId());
        } catch (Exception e) {
            // Scene 로그 저장 실패는 배치 생성 전체를 실패시키지 않음
            log.warn("🎭 [SCENE-LOG] Persist failed | roomId={} : {}", room.getId(), e.getMessage());
        }
    }

    private EmotionTag parseEmotion(String s) {
        if (s == null || s.isBlank()) return EmotionTag.NEUTRAL;
        try {
            return EmotionTag.valueOf(s.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            return EmotionTag.NEUTRAL;
        }
    }

    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
    //  [v2] 최근 씬 기억 요약
    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━

    /**
     * 최근 10씬을 요약 형태로 프롬프트에 주입.
     * 단순 대사+나레이션 연결로 LLM에게 직전 맥락을 재환기시킨다.
     */
    private String buildRecentScenesMemory(Long roomId, TheaterState state) {
        if (state.getTotalSceneCount() == 0) return null;

        // [D-5.4] 되돌린 지점 이후의 '유령 장면'을 제외하고 읽는다.
        //   세이브 로드는 state만 과거로 되돌리고 씬 로그는 남긴다. 그 장면들이 여기로 새어
        //   들어가면 **캐릭터가 아직 없던 일을 기억한다** — 화면과 달리 눈에 안 보인다.
        //   삭제가 아니라 필터인 이유는 리포지토리 메서드 javadoc 참조(슬롯 간 이동 시
        //   진짜 과거가 지워지는 거울상 결함을 피하기 위해서다).
        List<TheaterSceneLog> recent = sceneLogRepository
            .findTop30ByRoomIdAndGlobalSceneSeqLessThanOrderByGlobalSceneSeqDesc(
                roomId, state.getTotalSceneCount());
        return renderRecentScenes(recent);
    }

    /**
     * [프롬프트 실험실 3단계] 최근 씬 기억 본문 — 종전 buildRecentScenesMemory의 렌더 부분 그대로(실험실 표본이 같은 형식을 쓴다).
     *
     * @param newestFirst 최신순 씬 로그(리포지토리 결과 형태). 비었으면 null. 입력 목록은 바꾸지 않는다.
     */
    public static String renderRecentScenes(List<TheaterSceneLog> newestFirst) {
        if (newestFirst == null || newestFirst.isEmpty()) return null;
        List<TheaterSceneLog> recent = new ArrayList<>(newestFirst);

        // 역순 정렬 → 시간순
        Collections.reverse(recent);

        // 최근 10씬만 사용 (너무 많으면 토큰 낭비)
        int take = Math.min(10, recent.size());
        List<TheaterSceneLog> window = recent.subList(Math.max(0, recent.size() - take), recent.size());

        StringBuilder sb = new StringBuilder();
        sb.append("# 📚 Recent Scenes (주인공이 기억하는 최근 흐름)\n");
        sb.append("다음은 최근 씬들의 요약이다. 이 흐름에서 자연스럽게 이어지도록 생성하라.\n\n");

        for (TheaterSceneLog s : window) {
            sb.append("[Ch").append(s.getChapterNumber())
                .append(" #").append(s.getSceneSeqInChapter() + 1).append("] ");
            if (s.getNarration() != null && !s.getNarration().isBlank()) {
                sb.append(truncate(s.getNarration(), 120));
            }
            if (s.getDialogue() != null && !s.getDialogue().isBlank()) {
                sb.append(" ").append(s.getSpeakerName() != null ? s.getSpeakerName() : "?")
                    .append(": \"").append(truncate(s.getDialogue(), 80)).append("\"");
            }
            sb.append("\n");
        }

        return sb.toString();
    }

    private static String truncate(String s, int max) {
        if (s == null) return "";
        if (s.length() <= max) return s;
        return s.substring(0, max) + "…";
    }

    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
    //  배치 크기 결정
    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━

    static int decideBatchSize(TheaterState state) {
        int min = ChatModePolicy.THEATER_BATCH_SIZE_MIN;
        int max = ChatModePolicy.THEATER_BATCH_SIZE_MAX;
        int remaining = state.getChapterTargetScenes() - state.getScenesInCurrentChapter();
        if (remaining <= 0) return min;
        return Math.max(min, Math.min(max, remaining));
    }

    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
    //  LLM 호출
    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━

    /**
     * [프롬프트 실험실 3단계] 배치 호출 1회 — 모델·system·user·예산·온도는 호출자({@code TheaterBatchLab})가 정한다.
     * 운영 코드 경로 값은 종전 리터럴 그대로(리졸버 모델, 코드 system, {@value #BATCH_TRIGGER}, {@value #BATCH_MAX_TOKENS}, 0.9).
     * 파싱 실패는 종전 문구 "배치 JSON 파싱 실패: …"의 {@code ParseFailed}(ExternalApiException 하위)로 던진다.
     */
    private com.spring.aichat.service.promptlab.TheaterBatchLab.Invocation invokeLlm(
            com.spring.aichat.service.promptlab.TheaterBatchLab.Call call, boolean original) {
        OpenRouterClient.JsonCompletion completion = heavyJsonClient.completeJsonDetailed(
            call.model(), call.system(), call.user(), call.maxTokens(), call.temperature(), original, "scenes");
        String responseText = completion.content();

        String cleanJson = extractJson(responseText);

        try {
            return new com.spring.aichat.service.promptlab.TheaterBatchLab.Invocation(
                objectMapper.readValue(cleanJson, LlmSceneBatchOutput.class), completion);
        } catch (JsonProcessingException e) {
            log.warn("🎭 [BATCH-GEN] JSON parse failed, raw response:\n{}", responseText);
            throw new com.spring.aichat.service.promptlab.TheaterBatchLab.ParseFailed(
                "배치 JSON 파싱 실패: " + e.getMessage(), completion);
        }
    }

    /** 응답 텍스트 → JSON 본문(코드 펜스·앞뒤 잡음 제거). [3단계] 실험실 시험 경로가 같은 추출을 쓰도록 공개(동작 동일). */
    public static String extractJson(String text) {
        if (text == null) return "{}";
        String trimmed = text.trim();
        if (trimmed.startsWith("```")) {
            int firstNL = trimmed.indexOf('\n');
            if (firstNL > 0) trimmed = trimmed.substring(firstNL + 1);
            int lastFence = trimmed.lastIndexOf("```");
            if (lastFence > 0) trimmed = trimmed.substring(0, lastFence);
        }
        int start = trimmed.indexOf('{');
        int end = trimmed.lastIndexOf('}');
        if (start >= 0 && end > start) {
            return trimmed.substring(start, end + 1);
        }
        return trimmed.trim();
    }

    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
    //  검증
    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━

    private void validateBatch(LlmSceneBatchOutput out, Character speaker, int targetSize) {
        if (out == null || out.scenes() == null || out.scenes().isEmpty()) {
            throw new ExternalApiException("배치에 씬이 없습니다.");
        }
        int scenes = out.scenes().size();
        if (scenes < ChatModePolicy.THEATER_BATCH_SIZE_MIN
            || scenes > ChatModePolicy.THEATER_BATCH_SIZE_MAX) {
            log.warn("🎭 [BATCH-GEN] Scene count out of range | got={} | expected=[{},{}]",
                scenes, ChatModePolicy.THEATER_BATCH_SIZE_MIN, ChatModePolicy.THEATER_BATCH_SIZE_MAX);
        }
        if (out.batchMeta() != null && out.batchMeta().speakerHeroineSlug() != null) {
            String declared = out.batchMeta().speakerHeroineSlug();
            if (!declared.equalsIgnoreCase(speaker.getSlug())) {
                log.warn("🎭 [BATCH-GEN] Speaker slug mismatch | declared={} | expected={}",
                    declared, speaker.getSlug());
            }
        }
    }

    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
    //  DTO 변환 — [v2] 호감도 클램프 포함
    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━

    private SceneBatch convertToSceneBatch(TheaterState state, Character speaker,
                                           List<TheaterHeroineAffection> allAffections,
                                           LlmSceneBatchOutput out) {
        // [Polish-v2] 히로인의 허용 location/outfit enum 세트 미리 캐싱
        // LLM이 임의 문자열을 반환할 경우 기본값으로 폴백하여 BackgroundDisplay/CharacterDisplay가 정상 동작하도록
        Set<String> allowedLocations = null;
        Set<String> allowedOutfits = null;
        String fallbackLocation = speaker.getEffectiveDefaultLocation();
        String fallbackOutfit = speaker.getEffectiveDefaultOutfit();
        try {
            allowedLocations = speaker.getAllowedLocations(RelationStatus.STRANGER, false, /* relationGated */ true);
            allowedOutfits = speaker.getAllowedOutfits(RelationStatus.STRANGER, false, /* relationGated */ true);
        } catch (Exception ignored) {
            // 세트 조회 실패 시 sanitize 스킵
        }

        // [Polish · P1 #2] dialogue prefix sanitizer를 위해 알려진 화자 이름 모음.
        //   아바타 이름 + 모든 히로인 이름 + 화자 캐릭터의 메인 이름. 중복은 Set이 처리.
        java.util.Set<String> knownSpeakers = new java.util.LinkedHashSet<>();
        if (state.getAvatarName() != null && !state.getAvatarName().isBlank()) {
            knownSpeakers.add(state.getAvatarName().trim());
        }
        if (speaker != null && speaker.getName() != null) {
            knownSpeakers.add(speaker.getName().trim());
        }
        if (allAffections != null) {
            for (TheaterHeroineAffection a : allAffections) {
                if (a.getCharacter() != null && a.getCharacter().getName() != null) {
                    knownSpeakers.add(a.getCharacter().getName().trim());
                }
            }
        }

        List<TheaterScene> scenes = new ArrayList<>();
        int seq = 0;
        for (LlmSceneBatchOutput.LlmScene s : out.scenes()) {
            String sanitizedLocation = sanitizeEnumValue(s.location(), allowedLocations, fallbackLocation);
            String sanitizedOutfit = sanitizeEnumValue(s.outfit(), allowedOutfits, fallbackOutfit);
            String sanitizedTime = sanitizeTime(s.time());
            String sanitizedBgm = sanitizeBgmMode(s.bgmMode());

            // [Polish · P1 #2] dialogue 화자 prefix 결정론적 제거.
            //   LLM이 종종 dialogue에 "연화: 안녕"처럼 화자명을 prefix로 섞어 출력하던 버그 fix.
            //   이미 speaker는 별도 필드로 갖고 있으므로 prefix는 항상 redundant.
            String sanitizedDialogue = com.spring.aichat.service.util.DialogueSanitizer
                .stripSpeakerPrefix(s.dialogue(), knownSpeakers);
            // narration에도 동일하게 prefix가 묻어나오는 케이스 흡수 (드물지만 발생).
            String sanitizedNarration = com.spring.aichat.service.util.DialogueSanitizer
                .stripSpeakerPrefix(s.narration(), knownSpeakers);

            // [Phase 5.5 UX Polish · R1] 속내 필드 진화 처리
            //   - 우선순위: protagonist_inner > inner_narration (legacy fallback)
            //   - heroine_inner는 그대로 보존 (UI는 미노출)
            //   - 응답 호환을 위해 innerNarration alias도 동일 값으로 채움
            String resolvedProtagonistInner = s.resolvedProtagonistInner();
            String resolvedSceneType = s.sceneType(); // null 가능 — LLM이 빠뜨려도 무방

            var resolvedExpression = com.spring.aichat.service.ugc.ExpressionResolver.resolve(
                com.spring.aichat.service.ugc.ExpressionResolver.matches(speaker, s.speaker()) ? speaker : null, s.expressionId(), parseEmotion(s.emotion()));
            scenes.add(new TheaterScene(
                seq++,
                resolveSpeakerName(s.speaker(), speaker, state),
                sanitizedNarration,
                resolvedProtagonistInner,        // 신규: protagonistInner
                s.heroineInner(),                // 신규: heroineInner (백엔드 자산, UI 미노출)
                resolvedProtagonistInner,        // alias: innerNarration (구버전 클라이언트)
                sanitizedDialogue,
                resolvedSceneType,               // 신규: sceneType
                s.emotion(),
                sanitizedLocation,
                sanitizedTime,
                sanitizedOutfit,
                sanitizedBgm,
                null,
                s.statReflectionHint(),
                resolvedExpression.id(), resolvedExpression.imageUrl()
            ));
        }

        // ─── [v2] 호감도 델타 클램프 ───
        Map<Long, Integer> affectionDeltas = new LinkedHashMap<>();
        if (out.heroineAffectionDeltas() != null) {
            for (Map.Entry<String, Integer> e : out.heroineAffectionDeltas().entrySet()) {
                characterRepository.findBySlug(e.getKey())
                    .ifPresent(c -> {
                        int rawDelta = e.getValue() == null ? 0 : e.getValue();
                        int clamped = clampAffectionDelta(rawDelta);
                        if (clamped != rawDelta) {
                            log.debug("🎭 [AFFECTION-CLAMP] {} delta {}→{}",
                                c.getSlug(), rawDelta, clamped);
                        }
                        affectionDeltas.put(c.getId(), clamped);
                    });
            }
        }

        boolean chapterEndAfter = out.batchMeta() != null
            && Boolean.TRUE.equals(out.batchMeta().chapterEndAfter());

        BranchSignal branchSignal = null;
        if (out.branchSignal() != null && out.branchSignal().level() != null) {
            branchSignal = new BranchSignal(
                out.branchSignal().level().toUpperCase(Locale.ROOT),
                out.branchSignal().context()
            );
        }

        return new SceneBatch(
            state.getCurrentBatchId(),
            state.getCurrentAct().getNumber(),
            state.getCurrentChapter(),
            speaker.getId(),
            speaker.getName(),
            scenes,
            chapterEndAfter,
            branchSignal,
            false,
            affectionDeltas
        );
    }

    /** [v2] 배치당 호감도 델타를 ±{AFFECTION_DELTA_MAX_PER_BATCH}로 클램프 */
    private int clampAffectionDelta(int raw) {
        if (raw > AFFECTION_DELTA_MAX_PER_BATCH) return AFFECTION_DELTA_MAX_PER_BATCH;
        if (raw < -AFFECTION_DELTA_MAX_PER_BATCH) return -AFFECTION_DELTA_MAX_PER_BATCH;
        return raw;
    }

    private String resolveSpeakerName(String rawSpeaker, Character speaker, TheaterState state) {
        if (rawSpeaker == null || rawSpeaker.isBlank()) return null;
        if ("AVATAR".equalsIgnoreCase(rawSpeaker.trim())) {
            return state.getAvatarName() != null ? state.getAvatarName() : "주인공";
        }
        if (speaker.getSlug().equalsIgnoreCase(rawSpeaker.trim())) return speaker.getName();
        return rawSpeaker;
    }

    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
    //  [Polish-v2] Enum 필드 sanitize
    //  LLM이 임의 문자열을 반환해도 에셋 해상도가 깨지지 않도록 방어
    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━

    /** 허용 enum 세트에 있으면 그대로, 없으면 fallback으로 대체. 세트가 null이면 raw 그대로. */
    private String sanitizeEnumValue(String raw, Set<String> allowed, String fallback) {
        if (raw == null || raw.isBlank()) return fallback;
        if (allowed == null || allowed.isEmpty()) return raw;
        String trimmed = raw.trim();
        // 대소문자 무시 매칭
        for (String a : allowed) {
            if (a.equalsIgnoreCase(trimmed)) return a;
        }
        log.debug("🎭 [SANITIZE] enum out-of-range | raw='{}' | fallback='{}'", raw, fallback);
        return fallback != null ? fallback : (allowed.iterator().next());
    }

    /** TimeOfDay enum 검증 — 시스템이 쓰는 표준 세트로 한정 */
    private static final Set<String> VALID_TIMES = Set.of(
        "DAY", "NIGHT", "DAWN", "SUNSET", "MORNING", "AFTERNOON", "EVENING"
    );

    private String sanitizeTime(String raw) {
        if (raw == null || raw.isBlank()) return "NIGHT";
        String upper = raw.trim().toUpperCase();
        return VALID_TIMES.contains(upper) ? upper : "NIGHT";
    }

    /** BgmMode enum 검증 */
    private static final Set<String> VALID_BGM = Set.of(
        "DAILY", "ROMANTIC", "EXCITING", "TOUCHING", "TENSE", "EROTIC"
    );

    private String sanitizeBgmMode(String raw) {
        if (raw == null || raw.isBlank()) return "DAILY";
        String upper = raw.trim().toUpperCase();
        return VALID_BGM.contains(upper) ? upper : "DAILY";
    }
}