package com.spring.aichat.service.illustration.scene;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.spring.aichat.config.SceneIllustrationProperties;
import com.spring.aichat.domain.character.Character;
import com.spring.aichat.domain.illustration.SceneIllustration;
import com.spring.aichat.domain.illustration.SceneIllustrationRepository;
import com.spring.aichat.domain.user.EnergySplit;
import com.spring.aichat.dto.chat.AiJsonOutput;
import com.spring.aichat.external.FalGptEmotionEditClient;
import com.spring.aichat.external.FalSceneEditClient;
import com.spring.aichat.external.SceneComfyClient;

import lombok.extern.slf4j.Slf4j;

import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * [2026-07-30 B-2/A-1 재피벗] 매턴 실시간 씬 일러 오케스트레이션 — 디오라마 검증본 개별 포팅.
 *
 * <p>docs/09 §A-1 확정 구성: LLM skip 플래그 + scene_hash(장소+행위+cast SHA) 이중 디덥(비용 통제) /
 * 비동기 제출+폴링(2s×360=12분 — 콜드스타트 기준) / IN_QUEUE 90s 하트비트 경고.
 * 콘텐츠 통제: 입력은 프로드 채팅 파이프라인의 모더레이션(키워드 게이트·인젝션 기록)을 이미
 * 통과한 LLM 산출만 — 무검열 샌드박스 프롬프트는 이식하지 않았다(모더레이션 게이트 유지).
 *
 * <p>과금: v1 배선은 무과금(스킵 디덥이 비용 통제) — 에너지 정책은 활성화 전 종원 확정 필요.
 */
@Slf4j
@Service
public class SceneRenderService {

    private static final int MAX_POLL_ATTEMPTS = 360;   // ~12분 (2s 간격) — 콜드스타트 실측 기준
    private static final long POLL_INTERVAL_MS = 2000L;
    private static final int HEARTBEAT_EVERY = 15;      // 30s마다 현재 RunPod 상태 로그

    private final SceneIllustrationProperties props;
    private final ScenePromptAssembler assembler;
    private final SceneWorkflowFactory workflowFactory;
    private final SceneComfyClient comfyClient;
    private final SceneAssetService assetService;
    private final SceneRenderWriteService writeService;
    private final SceneIllustrationRepository repository;
    /**
     * [리뷰픽스] 폴링 전용 executor 명시 제출 — @Async 자기호출은 프록시를 우회해 폴링(최대 12분)이
     * 채팅 SSE 스레드에서 동기 실행되던 크리티컬. 전용 풀로 채팅 스트림과 격리.
     */
    private final java.util.concurrent.Executor sceneRenderExecutor;
    // [2026-12-10 docs/68 · 결정 §O] 일반 방 i2i 경로
    private final FalSceneEditClient falSceneClient;
    private final SceneI2iPromptAssembler i2iAssembler;

    /** i2i 폴링 — medium 실측 14.6~28.5초(docs/68 §9-3). 큐 적체 여유를 둔 상한. 고아 스윕(20분)보다 짧아야 한다. */
    private static final long I2I_POLL_INTERVAL_MS = 1500L;
    private static final long I2I_TIMEOUT_MS = 5 * 60 * 1000L;

    public SceneRenderService(SceneIllustrationProperties props, ScenePromptAssembler assembler,
                              SceneWorkflowFactory workflowFactory, SceneComfyClient comfyClient,
                              SceneAssetService assetService, SceneRenderWriteService writeService,
                              SceneIllustrationRepository repository,
                              @org.springframework.beans.factory.annotation.Qualifier("sceneRenderExecutor")
                              java.util.concurrent.Executor sceneRenderExecutor,
                              FalSceneEditClient falSceneClient, SceneI2iPromptAssembler i2iAssembler) {
        this.falSceneClient = falSceneClient;
        this.i2iAssembler = i2iAssembler;
        this.props = props;
        this.assembler = assembler;
        this.workflowFactory = workflowFactory;
        this.comfyClient = comfyClient;
        this.assetService = assetService;
        this.writeService = writeService;
        this.repository = repository;
        this.sceneRenderExecutor = sceneRenderExecutor;
    }

    /** 씬 렌더 트랙 가동 가능 여부 — 둘 중 한 경로라도 가동이면 true. 방별 경로 판정은 {@link #runpodReady()}·{@link #i2iReady()}. */
    public boolean ready() {
        return runpodReady() || i2iReady();
    }

    /** RunPod(태그) 경로 — 시크릿 방·배경 전용 씬·인밴드 자동 경로. */
    public boolean runpodReady() {
        return props.ready() && comfyClient != null && comfyClient.configured();
    }

    /** [2026-12-10 docs/68] i2i 경로 — 일반(비시크릿) 방 전용. 노브 {@code illustration.scene.i2i.enabled} + fal 키. */
    public boolean i2iReady() {
        return props.isEnabled() && props.i2i().isEnabled() && falSceneClient != null && falSceneClient.configured();
    }

    /**
     * [2026-07-31 에픽 B] 인밴드 자동 경로 게이트 — 트리거 기본값이 manual로 바뀌면서
     * 매턴 resolveForTurn 배선(V1 ChatStreamService)은 {@code trigger=auto}일 때만 살아난다.
     */
    public boolean autoReady() {
        // 자동 경로는 RunPod 전용 — i2i만 켜진 환경에서 RunPod 미설정 렌더가 매턴 실패하지 않게
        return runpodReady() && props.isAutoTrigger();
    }

    /** 프론트 폴링/네비게이션 응답용 뷰. */
    public record SceneView(Long id, int turnIndex, String status, String imageUrl) {
        static SceneView of(SceneIllustration s) {
            return new SceneView(s.getId(), s.getTurnIndex(), s.getStatus(), s.getImageUrl());
        }
    }

    /**
     * 턴 처리 — 디덥 판단 후 SKIPPED 행(재사용) 또는 PENDING 행(+비동기 렌더)을 만든다.
     * 채팅 흐름을 절대 깨지 않는다(실패는 로그만 — 호출측 try-catch 이중 방어).
     *
     * @param roomCharacters 방 캐릭터(V1 SANDBOX=1인, V2 확장 대비 리스트)
     * @param turnIndex      현재 턴 수(로그 카운트 기준)
     */
    public SceneView resolveForTurn(Long roomId, List<Character> roomCharacters,
                                    AiJsonOutput out, int turnIndex, boolean sfw, Boolean userMale) {
        // [docs/56 §10] 그림 방식 캐릭터는 씬 일러 잠금 — 수동 경로(SceneRequestService)와 같은 규칙.
        //   자동 경로는 현재 trigger=manual로 휴면이지만, 되살릴 때 잠금이 우회되지 않게 여기서도 막는다.
        if (roomCharacters != null && roomCharacters.stream().anyMatch(c -> c != null && c.isReferenceBuilt())) {
            return null;
        }
        SceneRenderPlan plan = planRender(roomCharacters, out, sfw, userMale);

        // [리뷰픽스] 인플라이트 디덥 — 동일 scene_hash 렌더가 아직 PENDING/GENERATING이면
        // 새 RunPod 잡을 제출하지 않고 그 행을 그대로 반환(프론트가 같은 id 폴링).
        // 기존엔 최신 COMPLETED만 비교해 콜드스타트 중 연속 턴이 동일 씬을 중복 과금했다.
        SceneIllustration latest = repository.findTopByChatRoomIdOrderByIdDesc(roomId).orElse(null);
        if (latest != null && !latest.isTerminal() && plan.sceneHash().equals(latest.getSceneHash())) {
            log.info("[SCENE-RENDER] 인플라이트 재사용: roomId={} turn={} illustrationId={}",
                roomId, turnIndex, latest.getId());
            return SceneView.of(latest);
        }

        SceneIllustration last = repository
            .findTopByChatRoomIdAndStatusOrderByIdDesc(roomId, "COMPLETED").orElse(null);

        boolean llmSkip = out != null && Boolean.TRUE.equals(out.skipIllustrationRegen());
        boolean sameScene = last != null && plan.sceneHash().equals(last.getSceneHash());
        if ((llmSkip || sameScene) && last != null) {
            SceneIllustration skipped = repository.save(SceneIllustration.skipped(
                roomId, turnIndex, plan.sceneHash(), last.getId(), last.getImageUrl()));
            log.info("[SCENE-RENDER] 스킵(재사용): roomId={} turn={} 이유={}",
                roomId, turnIndex, llmSkip ? "llm-skip" : "same-hash");
            return SceneView.of(skipped);
        }

        SceneIllustration pending = repository.save(SceneIllustration.pending(
            roomId, turnIndex, plan.sceneHash(), plan.prompt().fullPrompt()));
        // [리뷰픽스] @Async 자기호출(프록시 우회) 대신 전용 executor 명시 제출.
        // 풀 포화(AbortPolicy) 시 렌더만 실패 처리 — 채팅 흐름은 계속.
        try {
            sceneRenderExecutor.execute(() -> render(pending.getId(), plan.prompt(), roomId, turnIndex));
        } catch (java.util.concurrent.RejectedExecutionException e) {
            writeService.failRender(pending.getId(), "씬 렌더 풀 포화 — 렌더 유실");
        }
        return SceneView.of(pending);
    }

    /**
     * [리뷰픽스] 고아 판정 컷오프 — 렌더 최장 수명은 폴링 12분 + 마진. 이보다 오래된 비종결 행은
     * 서버 재시작/크래시로 render() 스레드를 잃은 고아다(정상 경로는 반드시 12분 내 종결).
     */
    private static final long STALE_IN_FLIGHT_MINUTES = 20;

    /**
     * [2026-07-31 에픽 B] 인플라이트 뷰 — 방의 마지막 행이 아직 렌더 중이면 반환.
     * 수동 요청의 과금 전 중복 가드(같은 방 동시 1렌더 원칙 — 프론트 버튼 비활성의 서버측 짝).
     *
     * <p>[리뷰픽스] 고아 행 지연 스윕: 컷오프를 넘긴 비종결 행은 여기서 실패 종결시킨다
     * (failRender가 MANUAL 행의 에너지를 원요청자에게 환불). 스케줄러 없이도 다음 요청이
     * 방을 자연 복구 — 서버 재시작으로 방이 영구 409에 갇히던 문제의 해소.
     */
    public SceneView inFlightView(Long roomId) {
        SceneIllustration latest = repository.findTopByChatRoomIdOrderByIdDesc(roomId)
            .filter(s -> !s.isTerminal())
            .orElse(null);
        if (latest == null) return null;
        if (latest.getUpdatedAt() != null && latest.getUpdatedAt()
            .isBefore(java.time.LocalDateTime.now().minusMinutes(STALE_IN_FLIGHT_MINUTES))) {
            log.warn("[SCENE-RENDER] 고아 비종결 행 지연 스윕: roomId={} illustrationId={} status={}",
                roomId, latest.getId(), latest.getStatus());
            writeService.failRender(latest.getId(), "서버 재시작 등으로 유실된 렌더 — 자동 정리(환불)");
            return null;
        }
        return SceneView.of(latest);
    }

    /**
     * [리뷰픽스] 렌더 풀 포화 신호 — <b>환불은 이미 failRender가 완료한 상태</b>임을 타입으로 전달.
     * 호출측(SceneRequestService)은 이 예외에서 절대 재환불하지 않는다(이중 환불 결함의 재발 방지 계약).
     */
    public static class RenderPoolSaturatedException extends RuntimeException {
        public RenderPoolSaturatedException(Throwable cause) {
            super("씬 렌더 풀 포화", cause);
        }
    }

    /**
     * [2026-07-31 에픽 B] 수동 요청 제출 — 씬 디렉터 스펙으로 즉시 렌더.
     * 디덥 없음(유저가 명시적으로 과금 요청 — 같은 씬 재요청도 새 시드로 새 렌더).
     * 과금·환불 정산은 행에 기록(requestedBy/energyCharged) — 실패 시 failRender가 환불.
     *
     * @throws RenderPoolSaturatedException 렌더 풀 포화 — <b>환불 완료됨</b>, 호출측은 재환불 금지
     */
    public SceneView submitManual(Long roomId, List<Character> cast,
                                  AiJsonOutput.SceneIllustrationSpec spec, int turnIndex,
                                  boolean sfw, Long requestedBy, EnergySplit charge,
                                  Boolean userMale, java.util.Map<Long, String> referenceUrls) {
        // [2026-12-10 docs/68] i2i — 호출측이 일반 방 + i2i 가동일 때만 참조 맵을 넘긴다(null = RunPod).
        //   참조로 쓸 인물이 없으면(배경 전용 씬) RunPod 경로로 내려간다.
        if (sfw && referenceUrls != null && !referenceUrls.isEmpty()) {
            I2iPlan i2i = planI2i(cast, spec, referenceUrls);
            if (i2i != null) {
                SceneIllustration pending = repository.save(SceneIllustration.pendingManual(
                    roomId, turnIndex, i2i.sceneHash(), i2i.prompt(), requestedBy, charge));
                try {
                    sceneRenderExecutor.execute(() -> renderI2i(pending.getId(), i2i, roomId, turnIndex));
                } catch (java.util.concurrent.RejectedExecutionException e) {
                    writeService.failRender(pending.getId(), "씬 렌더 풀 포화 — 렌더 유실");
                    throw new RenderPoolSaturatedException(e);
                }
                log.info("[SCENE-RENDER] i2i 수동 제출: roomId={} turn={} illustrationId={} refs={} by={}",
                    roomId, turnIndex, pending.getId(), i2i.referenceUrls().size(), requestedBy);
                return SceneView.of(pending);
            }
        }
        if (!runpodReady()) {
            // 차감 전에 호출측이 막는 조건 — 여기 오면 동기 예외로 호출측이 환불한다
            throw new IllegalStateException("RunPod 씬 경로 미설정");
        }
        SceneRenderPlan plan = planRender(cast, spec, sfw, userMale);
        SceneIllustration pending = repository.save(SceneIllustration.pendingManual(
            roomId, turnIndex, plan.sceneHash(), plan.prompt().fullPrompt(),
            requestedBy, charge));
        try {
            sceneRenderExecutor.execute(() -> render(pending.getId(), plan.prompt(), roomId, turnIndex));
        } catch (java.util.concurrent.RejectedExecutionException e) {
            // failRender가 행 기반 멱등 환불까지 수행 — 전용 예외로 '환불 완료' 사실을 전파
            writeService.failRender(pending.getId(), "씬 렌더 풀 포화 — 렌더 유실");
            throw new RenderPoolSaturatedException(e);
        }
        log.info("[SCENE-RENDER] 수동 제출: roomId={} turn={} illustrationId={} by={}",
            roomId, turnIndex, pending.getId(), requestedBy);
        return SceneView.of(pending);
    }

    /** 프론트 폴링 — 방 스코프 검증은 컨트롤러(AuthGuard)가 담당. */
    public SceneView getView(Long roomId, Long illustrationId) {
        return repository.findById(illustrationId)
            .filter(s -> s.getChatRoomId().equals(roomId))
            .map(SceneView::of)
            .orElse(null);
    }

    /** 씬 네비게이션(A-2) — 방의 턴별 씬 목록(오름차순). */
    public List<SceneView> listViews(Long roomId) {
        return repository.findByChatRoomIdOrderByIdAsc(roomId).stream()
            .map(SceneView::of)
            .toList();
    }

    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
    //  계획 (순수 함수 — 단위 테스트 대상)
    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━

    public record SceneRenderPlan(ScenePromptAssembler.ScenePrompt prompt, String sceneHash) {}

    /**
     * LLM 출력 + 방 캐릭터로 씬 positive와 scene_hash를 계산.
     *
     * @param sfw [리뷰픽스 수위 게이트] 비시크릿 방이면 true — sfw 태그 강제 + NSFW 밴.
     *            시크릿 방(SecretModeService 통과)만 false.
     */
    public SceneRenderPlan planRender(List<Character> roomCharacters, AiJsonOutput out, boolean sfw,
                                      Boolean userMale) {
        return planRender(roomCharacters, out == null ? null : out.sceneIllustration(), sfw, userMale);
    }

    /** [2026-07-31 에픽 B] 스펙 직접 수용 오버로드 — 씬 디렉터(수동 경로) 산출용. */
    public SceneRenderPlan planRender(List<Character> roomCharacters,
                                      AiJsonOutput.SceneIllustrationSpec spec, boolean sfw,
                                      Boolean userMale) {
        String location = spec == null ? "" : nz(spec.locationDescription());
        String action = spec == null ? "" : nz(spec.actionDescription());

        Map<String, Character> byName = roomCharacters.stream()
            .collect(Collectors.toMap(c -> c.getName().toLowerCase(Locale.ROOT), c -> c, (a, b) -> a));

        List<ScenePromptAssembler.SceneActor> actors = new ArrayList<>();
        StringBuilder castKey = new StringBuilder();

        if (spec != null && spec.cast() != null && !spec.cast().isEmpty()) {
            for (AiJsonOutput.SceneCast c : spec.cast()) {
                // [E-2.15] 유저 액터의 성별은 **페르소나 스냅샷이 권위**다 — 히로인이 DB 권위인 것과 대칭.
                //   종전엔 LLM이 낸 cast.gender를 그대로 믿어 여성 페르소나가 남성으로 렌더될 수 있었다.
                //   ★ castKey도 같은 값으로 계산해야 scene_hash 디덥이 성별 변경을 인지한다 —
                //     빠뜨리면 페르소나 성별을 바꿔도 옛 렌더가 재사용된다.
                boolean male = (c.isUser() && userMale != null) ? userMale : c.isMale();
                castKey.append('|').append(nz(c.ref())).append(':').append(male ? 'M' : 'F')
                    .append(':').append(nz(c.emotion())).append(':').append(nz(c.pose()));
                if (c.isUser()) {
                    actors.add(new ScenePromptAssembler.SceneActor(null, c.emotion(), c.pose(), true, male));
                } else {
                    Character hero = c.ref() == null ? null : byName.get(c.ref().toLowerCase(Locale.ROOT));
                    String tags = hero != null ? hero.getAppearanceTags() : null;
                    // [2026-08-04 남캐] DB 성별이 권위 — LLM cast.gender는 미등록 ref 폴백만
                    boolean actorMale = hero != null ? hero.getGenderOrDefault().isMale() : male;
                    actors.add(new ScenePromptAssembler.SceneActor(tags, c.emotion(), c.pose(), false, actorMale));
                }
            }
        } else {
            // 폴백: cast 미제공 시 방 히로인 전원 등장 — 성별은 DB 기준([2026-08-04 남캐])
            for (Character hero : roomCharacters) {
                castKey.append('|').append(hero.getName());
                actors.add(new ScenePromptAssembler.SceneActor(hero.getAppearanceTags(), null, null,
                    false, hero.getGenderOrDefault().isMale()));
            }
        }

        ScenePromptAssembler.ScenePrompt prompt = assembler.assemble(location, action, actors, sfw);
        String sceneHash = sha256(location + "##" + action + "##" + castKey);
        return new SceneRenderPlan(prompt, sceneHash);
    }

    /**
     * [2026-12-10 docs/68] i2i 계획 — 참조 이미지 순서·프롬프트·scene_hash.
     * 등장 인물은 디렉터 cast의 히로인(이름 일치·참조 보유) 순서, 없으면 캐스트 중 참조 보유 인물. 최대 2명(화면 인원 규약).
     *
     * @return 참조로 쓸 인물이 없으면 null(호출측이 RunPod로 내린다)
     */
    public I2iPlan planI2i(List<Character> cast, AiJsonOutput.SceneIllustrationSpec spec,
                           java.util.Map<Long, String> referenceUrls) {
        Map<String, Character> byName = cast.stream()
            .collect(Collectors.toMap(c -> c.getName().toLowerCase(Locale.ROOT), c -> c, (a, b) -> a));
        java.util.LinkedHashMap<Long, Character> chosen = new java.util.LinkedHashMap<>();
        if (spec != null && spec.cast() != null) {
            for (AiJsonOutput.SceneCast c : spec.cast()) {
                if (c.isUser() || c.ref() == null) continue;
                Character hero = byName.get(c.ref().toLowerCase(Locale.ROOT));
                if (hero != null && referenceUrls.get(hero.getId()) != null) chosen.putIfAbsent(hero.getId(), hero);
            }
        }
        if (chosen.isEmpty()) {
            for (Character hero : cast) {
                if (referenceUrls.get(hero.getId()) != null) chosen.putIfAbsent(hero.getId(), hero);
            }
        }
        if (chosen.isEmpty()) return null;
        List<Character> refs = chosen.values().stream().limit(MAX_I2I_REFERENCES).toList();
        List<String> urls = refs.stream().map(h -> referenceUrls.get(h.getId())).toList();
        List<String> names = refs.stream().map(Character::getName).toList();
        String prompt = i2iAssembler.assemble(names, spec);
        String sceneHash = sha256("i2i##" + String.join(",", urls) + "##" + prompt);
        return new I2iPlan(prompt, urls, sceneHash);
    }

    public record I2iPlan(String prompt, List<String> referenceUrls, String sceneHash) {}

    private static final int MAX_I2I_REFERENCES = 2;

    /**
     * [2026-12-10 docs/68] i2i 렌더 — fal 큐 제출 → 영수증 저장 → 폴링 → 결과를 서비스 스토리지로 복사.
     * 모호한 제출 실패는 재시도하지 않는다(이중 과금 방지) — 실패는 failRender가 환불.
     */
    void renderI2i(Long illustrationId, I2iPlan plan, Long roomId, int turnIndex) {
        if (repository.findById(illustrationId).map(SceneIllustration::isTerminal).orElse(true)) {
            log.info("[SCENE-RENDER] 종결 행 i2i 스킵(스윕 회수분): illustrationId={}", illustrationId);
            return;
        }
        if (falSceneClient == null || !falSceneClient.configured()) {
            writeService.failRender(illustrationId, "fal 키 미설정");
            return;
        }
        long started = System.currentTimeMillis();
        try {
            SceneIllustrationProperties.I2i cfg = props.i2i();
            FalSceneEditClient.Receipt receipt = falSceneClient.submit(cfg.modelOrDefault(),
                FalSceneEditClient.input(plan.prompt(), plan.referenceUrls(), cfg.qualityOrDefault(),
                    cfg.widthOrDefault(), cfg.heightOrDefault()));
            writeService.markSubmitted(illustrationId, receipt.requestId());
            log.info("[SCENE-RENDER] i2i 제출 illustrationId={} falRequest={}", illustrationId, receipt.requestId());

            long deadline = started + I2I_TIMEOUT_MS;
            String last = "";
            while (System.currentTimeMillis() < deadline) {
                sleep(I2I_POLL_INTERVAL_MS);
                if (Thread.currentThread().isInterrupted()) {
                    // 종료 중(shutdownNow) — 조회 예외를 삼키며 기한까지 헛돌지 않게 즉시 종결(환불)
                    writeService.failRender(illustrationId, "i2i 중단(서버 종료)");
                    return;
                }
                String status;
                try {
                    status = falSceneClient.status(receipt);
                } catch (FalGptEmotionEditClient.ProviderFailure e) {
                    throw e;
                } catch (Exception e) {
                    // 조회 일시 오류 — 영수증이 있으니 기한 안에서 계속 조회(제출 재시도와 다르다)
                    log.warn("[SCENE-RENDER] i2i 상태 조회 실패(재조회) illustrationId={}: {}", illustrationId, e.getMessage());
                    continue;
                }
                if (!status.equals(last)) {
                    log.info("[SCENE-RENDER] i2i falRequest={} status={} ({}ms)", receipt.requestId(), status,
                        System.currentTimeMillis() - started);
                    last = status;
                }
                if ("COMPLETED".equals(status)) {
                    // 결과 조회·복사는 재과금이 없는 GET — 일시 오류로 이미 과금된 결과를 버리지 않게 몇 번 더 시도
                    String publicUrl = fetchAndStoreWithRetry(receipt, roomId, turnIndex, illustrationId);
                    writeService.completeRender(illustrationId, publicUrl);
                    log.info("[SCENE-RENDER] i2i 완료 illustrationId={} {}ms url={}", illustrationId,
                        System.currentTimeMillis() - started, publicUrl);
                    return;
                }
            }
            writeService.failRender(illustrationId, "i2i 타임아웃(" + I2I_TIMEOUT_MS / 1000 + "s, 마지막 상태 " + last + ")");
        } catch (FalGptEmotionEditClient.RequestRejected e) {
            log.warn("[SCENE-RENDER] i2i 거절 illustrationId={} reason={}", illustrationId, e.reason());
            writeService.failRender(illustrationId, "i2i 거절: " + e.reason());
        } catch (Exception e) {
            log.error("[SCENE-RENDER] i2i 예외 illustrationId={}: {}", illustrationId, e.getMessage());
            writeService.failRender(illustrationId, "i2i 예외: " + e.getMessage());
        }
    }

    private static final int I2I_RESULT_ATTEMPTS = 3;

    private String fetchAndStoreWithRetry(FalSceneEditClient.Receipt receipt, Long roomId, int turnIndex,
                                          Long illustrationId) throws Exception {
        for (int attempt = 1; ; attempt++) {
            try {
                String source = falSceneClient.resultImageUrl(receipt);
                return assetService.storeScene(source, roomId, turnIndex);
            } catch (FalGptEmotionEditClient.ProviderFailure e) {
                throw e;   // 결과 거절·형식 오류는 재시도해도 같다
            } catch (Exception e) {
                if (attempt >= I2I_RESULT_ATTEMPTS || Thread.currentThread().isInterrupted()) throw e;
                log.warn("[SCENE-RENDER] i2i 결과 저장 재시도 {}/{} illustrationId={}: {}",
                    attempt, I2I_RESULT_ATTEMPTS, illustrationId, e.getMessage());
                sleep(2000L * attempt);
            }
        }
    }

    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
    //  렌더 본체 — 제출 + 폴링 + S3 복사 (sceneRenderExecutor 스레드에서만 실행)
    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━

    void render(Long illustrationId, ScenePromptAssembler.ScenePrompt prompt,
                Long roomId, int turnIndex) {
        // [D-3.3 ①] 제출 *전* 종결 확인 — 큐 대기 중 스윕이 FAILED+환불한 행이면 RunPod 제출 자체를 막는다.
        //   쓰기 빈의 터미널 가드만으로는 결과만 버리고 GPU 비용은 그대로 나간다. UgcPipelineWorker.submitRefine의
        //   '제출 직전 터미널 재확인'과 같은 패턴.
        if (repository.findById(illustrationId).map(SceneIllustration::isTerminal).orElse(true)) {
            log.info("[SCENE-RENDER] 종결 행 렌더 스킵(스윕 회수분): illustrationId={}", illustrationId);
            return;
        }
        if (!comfyClient.configured()) {
            writeService.failRender(illustrationId, "illustration.scene.runpod 미설정");
            return;
        }
        try {
            ObjectNode workflow = workflowFactory.buildScene(prompt, "scene_r" + roomId + "_t" + turnIndex);
            SceneComfyClient.SubmitResult submit = comfyClient.submit(workflow);
            writeService.markSubmitted(illustrationId, submit.jobId());
            log.info("[SCENE-RENDER] 제출 illustrationId={} runpodJob={} 초기상태={}",
                illustrationId, submit.jobId(), submit.status());

            String lastStatus = submit.status();
            for (int attempt = 0; attempt < MAX_POLL_ATTEMPTS; attempt++) {
                sleep(POLL_INTERVAL_MS);
                SceneComfyClient.JobStatus status = comfyClient.getStatus(submit.jobId());

                // 상태 전이 + 30s 하트비트 — IN_QUEUE 장기 대기(워커 미기동)를 백엔드에서 가시화
                boolean changed = !status.status().equalsIgnoreCase(lastStatus);
                if (changed || attempt % HEARTBEAT_EVERY == HEARTBEAT_EVERY - 1) {
                    long elapsed = (long) (attempt + 1) * POLL_INTERVAL_MS / 1000;
                    if ("IN_QUEUE".equalsIgnoreCase(status.status()) && elapsed >= 90) {
                        log.warn("[SCENE-RENDER] runpodJob={} {}s째 IN_QUEUE — 워커 미기동/미가용 의심 "
                            + "(RunPod 엔드포인트 Workers 탭·Container Disk·GPU 가용성 확인)", submit.jobId(), elapsed);
                    } else {
                        log.info("[SCENE-RENDER] runpodJob={} status={} ({}s 경과)", submit.jobId(), status.status(), elapsed);
                    }
                    lastStatus = status.status();
                }

                if (status.completed()) {
                    if (status.images().isEmpty()) {
                        writeService.failRender(illustrationId, "완료됐으나 산출 이미지 없음");
                        return;
                    }
                    String presigned = status.images().get(0).data();
                    String publicUrl = assetService.storeScene(presigned, roomId, turnIndex);
                    writeService.completeRender(illustrationId, publicUrl);
                    log.info("[SCENE-RENDER] 렌더 완료 illustrationId={} url={}", illustrationId, publicUrl);
                    return;
                }
                if (status.failed()) {
                    writeService.failRender(illustrationId, "RunPod 실패: " + nz(status.error()));
                    return;
                }
            }
            long timeoutSec = (long) MAX_POLL_ATTEMPTS * POLL_INTERVAL_MS / 1000;
            writeService.failRender(illustrationId, "렌더 타임아웃(" + timeoutSec + "s, 마지막 상태 " + lastStatus + ")");
        } catch (Exception e) {
            log.error("[SCENE-RENDER] 렌더 예외 illustrationId={}: {}", illustrationId, e.getMessage());
            writeService.failRender(illustrationId, "렌더 예외: " + e.getMessage());
        }
    }

    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static String sha256(String s) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(s.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : digest) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) {
            return Integer.toHexString(s.hashCode());
        }
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }
}
