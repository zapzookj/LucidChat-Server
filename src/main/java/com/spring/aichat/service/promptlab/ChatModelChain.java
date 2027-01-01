package com.spring.aichat.service.promptlab;

import com.spring.aichat.dto.openai.OpenAiChatRequest;
import com.spring.aichat.dto.openai.OpenAiMessage;
import com.spring.aichat.external.ClaudeChatStreamClient;
import com.spring.aichat.external.ClaudeChatStreamClient.ClaudeCall;
import com.spring.aichat.external.LlmCircuitBreaker;
import com.spring.aichat.external.LlmCircuitBreaker.TtftTimeoutException;
import com.spring.aichat.external.OpenRouterStreamClient;
import com.spring.aichat.external.OpenRouterStreamClient.StreamResult;
import com.spring.aichat.service.promptlab.PromptLabConfig.ClaudeStage;
import com.spring.aichat.service.promptlab.PromptLabConfig.EffectiveSlot;
import com.spring.aichat.service.promptlab.PromptLabConfig.OpenRouterStage;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * [프롬프트 실험실 1b · stage1 spec §5 · docs/67 §3 "모델 칸 = 체인"] 자유(V1)·스토리(V2) 채팅 턴의 모델 체인 —
 * {@code [Claude 단계(선택)] → [OpenRouter 단계(+google_circuit이면 AI Studio→Vertex)]}.
 *
 * <p>예전에 두 스트림 서비스에 복제돼 있던 "Claude 1차 → 서킷 결정 → OpenRouter → TTFT 초과면 Vertex 재시도" 흐름을 그대로 옮기고,
 * 값만 토글 칸의 실효값에서 읽는다. 칸 = (시크릿, 부스트). 실효값 = {@link SlotResolver}(라이브 설정, {@link SlotCodeDefaults}).
 * <b>라이브 설정이 없으면 실효값 = 코드 기본값이라 요청은 예전과 바이트 동일</b>(ModelChainRequestIdentityTest).
 *
 * <ul>
 *   <li>Claude: 칸에 Claude 단계가 있으면 그 모델·사고·effort·maxTokens로. 시크릿이면 설정과 무관하게 건너뜀(이중 방어).</li>
 *   <li>OpenRouter routing=google_circuit(기본): 서킷 결정 + provider 고정 + TTFT 데드라인, 초과면 Vertex 재시도.
 *       routing=openrouter_auto: provider 필드 없음, 서킷·데드라인 미사용(서킷 상태를 읽지도 바꾸지도 않는다).</li>
 *   <li>서킷 격리(§2-4): AI Studio 시도의 실패는 코드 기본 단계일 때 {@link LlmCircuitBreaker#countsAsCircuitFailure}인 것만 센다
 *       (요청 자체의 4xx 제외). 실험실이 바꾼 단계의 실패는 세지 않는다(성공은 provider 건강 신호라 기록).</li>
 *   <li>실험실 강등: 실험실 OpenRouter 단계가 4xx면 그 턴은 코드 기본 단계로 1회 재시도(TTFT → Vertex 재시도가 4xx로 끝나도 같다).
 *       시크릿 칸의 실험실 단계가 허용 목록({@link SecretModelPolicy}) 밖 모델이면 코드 기본 단계로 바꾼다.</li>
 *   <li>킬 스위치(prompt-lab.runtime.enabled=false): 라이브 스냅샷을 무시하고 순수 코드 기본값. 실행 기록은 계속한다.</li>
 * </ul>
 * 실패 처리(보상 롤백·SSE 오류)는 서비스가 {@link Outcome}을 보고 한다.
 */
@Slf4j
@Component
public class ChatModelChain {

    private final ClaudeChatStreamClient claudeStreamClient;
    private final OpenRouterStreamClient streamClient;
    private final LlmCircuitBreaker llmCircuitBreaker;
    private final SlotCodeDefaults codeDefaults;
    /** [1c] 실행 기록기 — null이면 기록하지 않는다(테스트용 4인자 생성자). */
    private final PromptLabRunRecorder recorder;
    /** [1단계 수리 · 상-1] 저장 직후 조기 경보(칸별 첫 턴 실패율·파싱 실패율) — null이면 생략. */
    private final PromptLabEarlyWatch earlyWatch;
    /** [1단계 수리 · 하-9] 킬 스위치 — false면 라이브 스냅샷을 무시하고 순수 코드 기본값(null = 켜짐으로 본다, 테스트). */
    private final java.util.function.BooleanSupplier labEnabled;

    public ChatModelChain(ClaudeChatStreamClient claudeStreamClient, OpenRouterStreamClient streamClient,
                          LlmCircuitBreaker llmCircuitBreaker, SlotCodeDefaults codeDefaults) {
        this(claudeStreamClient, streamClient, llmCircuitBreaker, codeDefaults, (PromptLabRunRecorder) null);
    }

    public ChatModelChain(ClaudeChatStreamClient claudeStreamClient, OpenRouterStreamClient streamClient,
                          LlmCircuitBreaker llmCircuitBreaker, SlotCodeDefaults codeDefaults,
                          PromptLabRunRecorder recorder) {
        this(claudeStreamClient, streamClient, llmCircuitBreaker, codeDefaults, recorder, null,
            (java.util.function.BooleanSupplier) null);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public ChatModelChain(ClaudeChatStreamClient claudeStreamClient, OpenRouterStreamClient streamClient,
                          LlmCircuitBreaker llmCircuitBreaker, SlotCodeDefaults codeDefaults,
                          PromptLabRunRecorder recorder, PromptLabEarlyWatch earlyWatch, PromptLabRuntime runtime,
                          com.spring.aichat.service.llmroute.LlmRouteRuntime routeRuntime,
                          com.spring.aichat.external.GoogleAiClient googleClient,
                          com.spring.aichat.service.llmroute.LlmRouteStats routeStats) {
        this(claudeStreamClient, streamClient, llmCircuitBreaker, codeDefaults, recorder, earlyWatch,
            runtime == null ? null : (java.util.function.BooleanSupplier) runtime::isEnabled);
        this.routeRuntime = routeRuntime;
        this.googleClient = googleClient;
        this.routeStats = routeStats;
    }

    /** [LLM 라우팅 · docs/74] 테스트용 — 라우팅 의존성을 따로 꽂는다. */
    void routing(com.spring.aichat.service.llmroute.LlmRouteRuntime routeRuntime,
                 com.spring.aichat.external.GoogleAiClient googleClient,
                 com.spring.aichat.service.llmroute.LlmRouteStats routeStats) {
        this.routeRuntime = routeRuntime;
        this.googleClient = googleClient;
        this.routeStats = routeStats;
    }

    /** [LLM 라우팅 · docs/74] 호출 지점별 1~3순위 — null이거나 그 호출 지점에 설정이 없으면 아래 예전 흐름 그대로(바이트 동일). */
    private com.spring.aichat.service.llmroute.LlmRouteRuntime routeRuntime;
    private com.spring.aichat.external.GoogleAiClient googleClient;
    private com.spring.aichat.service.llmroute.LlmRouteStats routeStats;

    ChatModelChain(ClaudeChatStreamClient claudeStreamClient, OpenRouterStreamClient streamClient,
                   LlmCircuitBreaker llmCircuitBreaker, SlotCodeDefaults codeDefaults,
                   PromptLabRunRecorder recorder, PromptLabEarlyWatch earlyWatch,
                   java.util.function.BooleanSupplier labEnabled) {
        this.claudeStreamClient = claudeStreamClient;
        this.streamClient = streamClient;
        this.llmCircuitBreaker = llmCircuitBreaker;
        this.codeDefaults = codeDefaults;
        this.recorder = recorder;
        this.earlyWatch = earlyWatch;
        this.labEnabled = labEnabled;
    }

    private final AtomicLong resolveFailures = new AtomicLong();
    private final AtomicLong lastResolveWarnAt = new AtomicLong();

    public enum Failure {
        NONE,
        /** OpenRouter 1차가 실패(재시도 없음). 예전 메시지 "AI 응답 생성 실패". */
        FAILED,
        /** TTFT 초과 후 Vertex 재시도마저 실패. 예전 메시지 "AI 응답 생성 실패 (폴백 포함)". */
        FALLBACK_FAILED
    }

    /**
     * 턴 결과. {@code provider}는 응답을 낸 단계(claude|openrouter, 실패면 마지막 시도 단계), {@code fallbackReason}은
     * claude_failed(Claude 시도 후 OpenRouter) | ttft_vertex(AI Studio TTFT 초과 → Vertex)
     * | lab_4xx_code(실험실 OpenRouter 단계 4xx → 코드 기본 단계로 재시도) | null.
     * {@code errorKind}는 실패 종류(ttft|4xx|5xx|network) — 1c 실행 기록용.
     */
    public record Outcome(StreamResult result, Failure failure, String slot, int versionNo, String provider,
                          String requestModel, boolean claudeAttempted, String fallbackReason, String errorKind,
                          Throwable error, String mode, String claudeFailure, long latencyMs) {
        /** 단계 결과(모드·Claude 실패 사유·지연은 {@link #run}이 마지막에 채운다). */
        public Outcome(StreamResult result, Failure failure, String slot, int versionNo, String provider,
                       String requestModel, boolean claudeAttempted, String fallbackReason, String errorKind,
                       Throwable error) {
            this(result, failure, slot, versionNo, provider, requestModel, claudeAttempted, fallbackReason, errorKind,
                error, null, null, 0);
        }

        public boolean ok() {
            return result != null;
        }

        /** 원래 흐름보다 앞서 실패한 1순위의 흔적을 fallbackReason 앞에 붙인다. */
        Outcome after(String trail) {
            return new Outcome(result, failure, slot, versionNo, provider, requestModel, claudeAttempted,
                clip80(fallbackReason == null ? trail : trail + ">" + fallbackReason), errorKind, error, mode, claudeFailure, latencyMs);
        }

        Outcome finish(String mode, String claudeFailure, long latencyMs) {
            return new Outcome(result, failure, slot, versionNo, provider, requestModel, claudeAttempted, fallbackReason,
                errorKind, error, mode, claudeFailure, latencyMs);
        }
    }

    /**
     * @param mode   {@link PromptLabCatalog#FREE} | {@link PromptLabCatalog#STORY}
     * @param live   조립이 실제로 적용한 라이브 스냅샷({@code PromptLabAssembler.Result.applied()}, null = 운영 코드 경로 —
     *               극장 방·실험실 조립 실패 턴 포함)
     * @param logTag 로그 접두("V1"/"V2")
     */
    public Outcome run(String mode, PromptLabRuntime.LiveSnapshot live, boolean secret, boolean boost,
                       List<OpenAiMessage> messages, Consumer<String> onFirstScene, Consumer<String> onEventStatus,
                       Long roomId, String logTag) {
        return run(mode, live, secret, boost, messages, onFirstScene, onEventStatus, roomId, logTag, true);
    }

    /**
     * @param routable false면 LLM 라우팅(docs/74)을 보지 않고 예전 흐름만 탄다 — 극장(THEATER) 방의 난입 턴처럼 FREE 칸을 빌려 쓰지만
     *                 라우팅 범위 밖인 호출용(실험실이 그 턴을 코드 경로로 두는 것과 같은 이유).
     */
    public Outcome run(String mode, PromptLabRuntime.LiveSnapshot live, boolean secret, boolean boost,
                       List<OpenAiMessage> messages, Consumer<String> onFirstScene, Consumer<String> onEventStatus,
                       Long roomId, String logTag, boolean routable) {
        long start = System.currentTimeMillis();
        // [1단계 수리 · 하-9] 킬 스위치가 꺼져 있으면 어떤 라이브 스냅샷이 넘어와도 순수 코드 기본값(실험실 오버라이드 전부 생략)
        if (live != null && labEnabled != null && !labEnabled.getAsBoolean()) live = null;
        String slot = SlotCodeDefaults.slotOf(secret, boost);
        int versionNo = live == null ? 0 : live.versionNo();
        EffectiveSlot eff = effectiveSlot(mode, live, slot);

        // [LLM 라우팅 · docs/74] 이 호출 지점에 순위가 저장돼 있으면 그 순서대로. 없으면(기본) 아래 예전 흐름을 한 글자도 바꾸지 않고 탄다.
        java.util.List<com.spring.aichat.service.llmroute.LlmRouteConfig.Step> route = !routable || routeRuntime == null ? null
            : routeRuntime.route(com.spring.aichat.service.llmroute.LlmRouteCatalog.key(mode, slot));
        if (route != null) {
            return runRouted(route, mode, slot, versionNo, eff, secret, messages, onFirstScene, onEventStatus, roomId, logTag)
                .finish(mode, null, System.currentTimeMillis() - start);
        }

        // [docs/74 §8] 저장된 순위가 없으면 기본 1순위(Google Helium)를 먼저 시도하고, 실패하면 아래 원래 흐름을 그대로 탄다.
        //   프롬프트 실험실에서 이 칸의 모델을 직접 골랐으면 그 선택이 이긴다.
        com.spring.aichat.service.llmroute.LlmRouteConfig.Step first = !routable || routeRuntime == null || googleClient == null || !sameModels(eff, codeDefaults.forMode(mode).get(slot)) ? null
            : routeRuntime.defaultFirst(secret, boost);
        if (first == null) return runCode(mode, slot, versionNo, eff, secret, messages, onFirstScene, onEventStatus, roomId, logTag, start);
        String point = com.spring.aichat.service.llmroute.LlmRouteCatalog.key(mode, slot);
        String via = first.provider().toLowerCase(java.util.Locale.ROOT);
        com.spring.aichat.external.GoogleAiClient.Attempt g = googleStep(routeRuntime.defaultClient(), first, mode, eff, messages, onFirstScene, onEventStatus);
        if (g.succeeded()) {
            if (routeStats != null) routeStats.record(point, 1);
            return new Outcome(g.result(), Failure.NONE, slot, versionNo, via, first.model(), false, null, null, null)
                .finish(mode, null, System.currentTimeMillis() - start);
        }
        String why = g.failureReason() == null ? "error" : g.failureReason();
        if (routeStats != null) routeStats.failure(point, 1, first.provider(), why);
        log.warn("🧭 [{}-ROUTE] {} 기본 1순위 {} {} 실패({}) — 원래 경로로 | roomId={}", logTag, point, via, first.model(), why, roomId);
        // 이미 나간 first_scene·event_status는 다시 쏘지 않는다
        Outcome o = runCode(mode, slot, versionNo, eff, secret, messages, g.firstSceneEmitted() ? s -> { } : onFirstScene,
            g.eventStatusEmitted() ? s -> { } : onEventStatus, roomId, logTag, start);
        if (routeStats != null) routeStats.record(point, o.ok() ? 2 : 0);
        return o.after("route:" + via + "=" + why);
    }

    private static boolean sameModels(EffectiveSlot a, EffectiveSlot b) {
        return java.util.Objects.equals(a.openrouter().model(), b.openrouter().model())
            && java.util.Objects.equals(a.claude() == null ? null : a.claude().model(), b.claude() == null ? null : b.claude().model());
    }

    private com.spring.aichat.external.GoogleAiClient.Attempt googleStep(com.spring.aichat.external.GoogleAiClient client, com.spring.aichat.service.llmroute.LlmRouteConfig.Step step,
            String mode, EffectiveSlot eff, List<OpenAiMessage> messages, Consumer<String> onFirstScene, Consumer<String> onEventStatus) {
        OpenRouterStage or = eff.openrouter();
        int maxTokens = or.maxTokens() != null ? or.maxTokens() : SlotCodeDefaults.defaultMaxTokens(mode);
        return client.tryStream(new com.spring.aichat.external.GoogleAiClient.GoogleCall(step.model(), step.thinking(), maxTokens,
            !SlotCodeDefaults.JSON_NONE.equals(or.jsonMode())), messages, onFirstScene, onEventStatus);
    }

    /** 원래 흐름: Claude 직결 → OpenRouter. */
    private Outcome runCode(String mode, String slot, int versionNo, EffectiveSlot eff, boolean secret, List<OpenAiMessage> messages,
                            Consumer<String> onFirstScene, Consumer<String> onEventStatus, Long roomId, String logTag, long start) {
        // ── [Claude 직결 1차] 성공하면 끝. 실패·크레딧 소진·시크릿·칸에 Claude 없음이면 아래 OpenRouter 경로 ──
        // 시크릿 칸은 Claude 단계가 없다(해석기가 제거) — 여기서도 null로 고정(이중 방어, 클라이언트도 secret이면 건너뛴다)
        ClaudeCall call = secret ? null : codeDefaults.claudeCall(mode, slot, eff);
        ClaudeChatStreamClient.Attempt claudeAttempt =
            claudeStreamClient.tryStream(call, secret, messages, onFirstScene, onEventStatus);
        boolean claudeAttempted = !ClaudeChatStreamClient.wasSkipped(claudeAttempt);
        if (claudeAttempt.succeeded()) {
            return new Outcome(claudeAttempt.result(), Failure.NONE, slot, versionNo, "claude", call.model(),
                true, null, null, null).finish(mode, null, System.currentTimeMillis() - start);
        }
        // [1c] 실행 기록의 Claude 폴백 사유 — 시도 후 실패면 그 코드, 쿨다운 때문에 건너뛴 것도 칸 입장에선 폴백.
        //   키 없음·시크릿·칸에 Claude 없음은 폴백이 아니다(원래 OpenRouter 칸).
        String reason = claudeAttempt.failureReason();
        String claudeFailure = claudeAttempted ? (reason == null ? ClaudeChatStreamClient.FAIL_ERROR : reason)
            : ClaudeChatStreamClient.FAIL_COOLDOWN.equals(reason) || ClaudeChatStreamClient.FAIL_KEY_COOLDOWN.equals(reason)
                ? reason : null;
        return runOpenRouter(mode, slot, versionNo, eff, secret, messages, onFirstScene, onEventStatus, roomId, logTag,
            claudeAttempt, claudeAttempted).finish(mode, claudeFailure, System.currentTimeMillis() - start);
    }

    private Outcome runOpenRouter(String mode, String slot, int versionNo, EffectiveSlot eff, boolean secret,
                                  List<OpenAiMessage> messages, Consumer<String> onFirstScene, Consumer<String> onEventStatus,
                                  Long roomId, String logTag, ClaudeChatStreamClient.Attempt claudeAttempt,
                                  boolean claudeAttempted) {
        // Claude가 first_scene을 이미 내보낸 뒤 끊겼다면 폴백은 다시 쏘지 않는다(중복 표시 방지)
        final Consumer<String> orFirstScene = claudeAttempt.firstSceneEmitted() ? s -> { } : onFirstScene;
        final Consumer<String> orEventStatus = claudeAttempt.eventStatusEmitted() ? s -> { } : onEventStatus;
        String claudeFallback = claudeAttempted ? "claude_failed" : null;

        OpenRouterStage code = codeDefaults.forMode(mode).get(slot).openrouter();
        OpenRouterStage or = eff.openrouter();
        // 이중 방어(검증기 SECRET_SLOT_MODEL_NOT_ALLOWED와 같은 판정): 시크릿 칸의 실험실 단계는 허용 목록 모델만
        // (prompt-lab.secret-allowed-model-prefixes, 기본 google/ — 메타 라우터·Anthropic 계열 차단). 위반이면 이 턴은 코드 기본 단계.
        if (secret && !or.equals(code) && !secretPolicy().allows(or.model())) {
            log.warn("🧪 [PROMPT-LAB] {} v{} 칸 {}의 OpenRouter 모델 {}은 시크릿 허용 목록 {} 밖 — 이 턴은 코드 기본 단계",
                mode, versionNo, slot, or.model(), secretPolicy());
            or = code;
        }
        // 실험실이 바꾼 단계(코드 기본값과 다름)의 실패는 전역 서킷에 넣지 않는다(칸 설정이 전역 장치를 망가뜨리지 않는다 — docs/67 §2-4).
        boolean labStage = !or.equals(code);
        Turn t = new Turn(mode, slot, versionNo, messages, orFirstScene, orEventStatus, claudeAttempted, claudeFallback, roomId, logTag);
        Outcome o = openRouterStep(t, or, labStage, claudeFallback);
        if (!o.ok() && labStage && "4xx".equals(o.errorKind())
            && (o.failure() == Failure.FAILED || o.failure() == Failure.FALLBACK_FAILED)) {
            // 실험실 단계의 요청 오류(잘못된 모델 ID·파라미터·그 provider에 없는 모델) — 유저 턴을 실패시키지 않고 코드 기본 단계로 1회 재시도
            // (spec §0 "실험실 때문에 유저 턴 실패 금지"). 4xx는 스트림이 시작되기 전이라 first_scene 중복이 없다.
            // [1단계 수리 · 하-10] AI Studio TTFT 초과 → Vertex 재시도가 4xx로 끝난 경우(FALLBACK_FAILED)도 같다 — TTFT 초과는 첫 토큰 전이다.
            String reason = o.failure() == Failure.FALLBACK_FAILED ? "ttft_vertex+lab_4xx_code" : "lab_4xx_code";
            log.warn("🧪 [PROMPT-LAB] {} v{} 칸 {} OpenRouter 4xx(model={}, {}) — 이 턴은 코드 기본 단계로 재시도 | roomId={}",
                mode, versionNo, slot, or.model(), o.failure(), roomId);
            return openRouterStep(t, code, false, reason);
        }
        return o;
    }

    /**
     * [LLM 라우팅 · docs/74 §4] 저장된 순위대로 시도한다. 한 순위가 실패하면(오류·시간 초과·쿨다운·못 쓰는 응답) 다음 순위로.
     * <ul>
     *   <li>모델·순서는 라우팅이, 그 밖의 값(사고·effort·maxTokens·온도·패널티·JSON 모드·OpenRouter 서킷 라우팅)은 칸 실효값(프롬프트 실험실)이 정한다.</li>
     *   <li>앞 순위가 first_scene·event_status를 이미 내보낸 뒤 끊겼으면 뒤 순위는 다시 쏘지 않는다(예전 Claude→OpenRouter 폴백과 같은 규칙).</li>
     *   <li>시크릿 칸의 Claude·허용 목록 밖 OpenRouter 모델은 저장 검증이 막지만 여기서도 건너뛴다(이중 방어).</li>
     *   <li>OpenRouter 순위가 코드 기본 단계와 같으면 예전처럼 전역 서킷에 기록하고, 다르면 기록하지 않는다(실험실 단계와 같은 격리).</li>
     * </ul>
     * 결과의 {@code fallbackReason}은 실패한 앞 순위들("route:claude=timeout_connect>google=rate_limit"), 응답한 순위는 {@code provider}.
     */
    private Outcome runRouted(java.util.List<com.spring.aichat.service.llmroute.LlmRouteConfig.Step> route, String mode,
                              String slot, int versionNo, EffectiveSlot eff, boolean secret, List<OpenAiMessage> messages,
                              Consumer<String> onFirstScene, Consumer<String> onEventStatus, Long roomId, String logTag) {
        String point = com.spring.aichat.service.llmroute.LlmRouteCatalog.key(mode, slot);
        boolean[] emitted = new boolean[2];   // [0]=first_scene, [1]=event_status
        Consumer<String> fs = s -> { if (!emitted[0]) { emitted[0] = true; if (onFirstScene != null) onFirstScene.accept(s); } };
        Consumer<String> es = s -> { if (!emitted[1]) { emitted[1] = true; if (onEventStatus != null) onEventStatus.accept(s); } };
        OpenRouterStage codeOr = codeDefaults.forMode(mode).get(slot).openrouter();
        OpenRouterStage effOr = eff.openrouter();
        StringBuilder trail = new StringBuilder();
        boolean claudeAttempted = false;
        Outcome last = null;          // 마지막으로 실제 시도한 순위의 실패(건너뛴 순위 제외)
        int attempted = 0;

        for (int i = 0; i < route.size(); i++) {
            com.spring.aichat.service.llmroute.LlmRouteConfig.Step step = route.get(i);
            int rank = i + 1;
            String provider = step.provider().toLowerCase(java.util.Locale.ROOT);
            String fallbackReason = trail.length() == 0 ? null : clip80("route:" + trail);
            String failure;
            Outcome o = null;
            switch (step.provider()) {
                case com.spring.aichat.service.llmroute.LlmRouteConfig.CLAUDE -> {
                    if (secret) {
                        failure = "secret_skip";
                    } else {
                        ClaudeStage cl = eff.claude();
                        // 사고·effort·maxTokens는 모델에 묶인 값이다 — 칸의 Claude 모델과 같을 때만 칸 값을 쓰고, 다르면 코드 규칙(모델명 규칙·properties·모드 기본값)
                        boolean same = cl != null && step.model().equals(cl.model());
                        ClaudeCall call = codeDefaults.claudeCall(mode, slot, new EffectiveSlot(new ClaudeStage(step.model(),
                            same ? cl.thinking() : null, same ? cl.effort() : null, same ? cl.maxTokens() : null), effOr));
                        ClaudeChatStreamClient.Attempt a = claudeStreamClient.tryStream(call, false, messages, fs, es);
                        if (!ClaudeChatStreamClient.wasSkipped(a)) claudeAttempted = true;
                        if (!a.succeeded() && !ClaudeChatStreamClient.wasSkipped(a)) {
                            attempted++;
                            last = new Outcome(null, Failure.FAILED, slot, versionNo, provider, step.model(), true, null,
                                a.failureReason(), null);
                        }
                        if (a.succeeded())
                            o = new Outcome(a.result(), Failure.NONE, slot, versionNo, provider, step.model(), claudeAttempted,
                                fallbackReason, null, null);
                        failure = a.failureReason() == null ? ClaudeChatStreamClient.FAIL_ERROR : a.failureReason();
                    }
                }
                case com.spring.aichat.service.llmroute.LlmRouteConfig.GOOGLE -> {
                    if (googleClient == null) {
                        failure = "skipped";
                    } else {
                        com.spring.aichat.external.GoogleAiClient.Attempt a = googleStep(googleClient, step, mode, eff, messages, fs, es);
                        if (a.succeeded())
                            o = new Outcome(a.result(), Failure.NONE, slot, versionNo, provider, step.model(), claudeAttempted,
                                fallbackReason, null, null);
                        failure = a.failureReason() == null ? "error" : a.failureReason();
                        if (!a.succeeded() && !a.skipped()) {
                            attempted++;
                            last = new Outcome(null, Failure.FAILED, slot, versionNo, provider, step.model(), claudeAttempted,
                                null, clip40(failure), null);
                        }
                    }
                }
                default -> {
                    if (secret && !secretPolicy().allows(step.model())) {
                        failure = "secret_skip";
                    } else {
                        // 서킷 라우팅(google_circuit)은 요청을 AI Studio·Vertex로 고정한다 — Google 모델이 아니면 그 고정이 404를 부르므로 자동 라우팅으로
                        String routing = step.model().toLowerCase(java.util.Locale.ROOT).startsWith("google/") ? effOr.routing()
                            : PromptLabValidator.ROUTING_OPENROUTER_AUTO;
                        OpenRouterStage or = new OpenRouterStage(step.model(), effOr.temperature(), effOr.frequencyPenalty(),
                            effOr.presencePenalty(), effOr.maxTokens(), effOr.jsonMode(), effOr.reasoningEffort(), routing);
                        Turn t = new Turn(mode, slot, versionNo, messages, fs, es, claudeAttempted, fallbackReason, roomId, logTag);
                        Outcome r = openRouterStep(t, or, !or.equals(codeOr), fallbackReason);
                        if (r.ok()) o = r;
                        else { last = r; attempted++; }
                        failure = r.errorKind() == null ? "error" : r.errorKind();
                    }
                }
            }
            if (o != null) {
                if (routeStats != null) routeStats.record(point, rank);
                if (rank > 1) log.info("🧭 [{}-ROUTE] {} {}순위 {} {} 응답 | 앞 순위 실패: {} | roomId={}", logTag, point, rank,
                    provider, step.model(), trail, roomId);
                return o;
            }
            if (trail.length() > 0) trail.append('>');
            trail.append(provider).append('=').append(failure);
            if (routeStats != null) routeStats.failure(point, rank, step.provider(), failure);
            log.warn("🧭 [{}-ROUTE] {} {}순위 {} {} 실패({}) — {} | roomId={}", logTag, point, rank, provider, step.model(),
                failure, rank < route.size() ? "다음 순위로" : "남은 순위 없음", roomId);
        }
        if (routeStats != null) routeStats.record(point, 0);
        String reason = clip80("route:" + trail);
        Step0 lastStep = new Step0(route.get(route.size() - 1));
        if (last != null)
            return new Outcome(null, attempted > 1 ? Failure.FALLBACK_FAILED : Failure.FAILED, slot, versionNo,
                last.provider(), last.requestModel(), claudeAttempted, reason, last.errorKind(), last.error());
        return new Outcome(null, Failure.FAILED, slot, versionNo,
            lastStep.provider(), lastStep.model(), claudeAttempted, reason, "route_exhausted", null);
    }

    private record Step0(String provider, String model) {
        Step0(com.spring.aichat.service.llmroute.LlmRouteConfig.Step s) {
            this(s.provider().toLowerCase(java.util.Locale.ROOT), s.model());
        }
    }

    private static String clip40(String s) {
        return s.length() <= 40 ? s : s.substring(0, 40);
    }

    /** TTFT 초과 → Vertex 재시도의 사유. 라우팅 순위 흔적("route:…")이 있으면 지우지 않고 뒤에 붙인다(그 밖엔 예전 값 그대로). */
    private static String vertexReason(String fallbackReason) {
        return fallbackReason != null && fallbackReason.startsWith("route:") ? clip80(fallbackReason + "+ttft_vertex") : "ttft_vertex";
    }

    /** 실행 기록 fallback_reason 열(VARCHAR 80)에 맞춘다. */
    private static String clip80(String s) {
        return s.length() <= 80 ? s : s.substring(0, 80);
    }

    private SecretModelPolicy secretPolicy() {
        SecretModelPolicy p = codeDefaults == null ? null : codeDefaults.secretPolicy();
        return p == null ? SecretModelPolicy.DEFAULT : p;
    }

    private record Turn(String mode, String slot, int versionNo, List<OpenAiMessage> messages,
                        Consumer<String> onFirstScene, Consumer<String> onEventStatus, boolean claudeAttempted,
                        String claudeFallback, Long roomId, String logTag) {}

    /**
     * OpenRouter 단계 1회(+google_circuit이면 TTFT 초과 시 Vertex 재시도). 서킷 기록:
     * 성공(AI Studio 1차) → recordSuccess. 실패 → 코드 기본 단계면 {@link LlmCircuitBreaker#countsAsCircuitFailure}인 것만
     * recordFailure, 그 밖(4xx·실험실 단계의 모든 실패)은 recordIgnored(HALF_OPEN 프로브 슬롯만 반환).
     */
    private Outcome openRouterStep(Turn t, OpenRouterStage or, boolean labStage, String fallbackReason) {
        boolean circuit = or.routing() == null || PromptLabValidator.ROUTING_GOOGLE_CIRCUIT.equals(or.routing());

        // ━━━ [Phase 5.5-Stability] 서킷 브레이커 기반 Provider 결정 ━━━
        // decide()는 HALF_OPEN 프로브 슬롯을 점유하는 부수효과가 있다 — OpenRouter를 실제로 탈 때만, 서킷 라우팅 칸에서만 부른다.
        final LlmCircuitBreaker.ProviderDecision decision = circuit ? llmCircuitBreaker.decide() : null;
        if (decision != null) {
            log.info("🔌 [{}-CIRCUIT] Provider decision: {} | deadline={}ms | state={} | slot={} | v{} | roomId={}",
                t.logTag(), decision.provider(), decision.ttftDeadlineMs(), llmCircuitBreaker.getState(), t.slot(), t.versionNo(), t.roomId());
        } else {
            log.info("🔌 [{}-LLM] OpenRouter 자동 라우팅(서킷 미사용) | model={} | slot={} | v{} | roomId={}",
                t.logTag(), or.model(), t.slot(), t.versionNo(), t.roomId());
        }

        try {
            OpenAiChatRequest req = request(or, t.messages(),
                circuit ? LlmCircuitBreaker.providerRouting(decision.provider()) : null);
            StreamResult r = streamClient.streamCompletion(req, t.onFirstScene(), t.onEventStatus(),
                circuit ? decision.ttftDeadlineMs() : 0);
            // ✅ AI Studio 성공 → 서킷 브레이커 기록
            if (circuit && decision.isPrimary()) llmCircuitBreaker.recordSuccess(r.ttft());
            return new Outcome(r, Failure.NONE, t.slot(), t.versionNo(), "openrouter", or.model(), t.claudeAttempted(),
                fallbackReason, null, null);

        } catch (TtftTimeoutException ttftEx) {
            if (!circuit) {
                // 데드라인 0이면 나올 수 없다 — 방어적으로 일반 실패로 처리(서킷 미기록)
                log.error("[{}-LLM] stream failed | slot={} | roomId={}", t.logTag(), t.slot(), t.roomId(), ttftEx);
                return new Outcome(null, Failure.FAILED, t.slot(), t.versionNo(), "openrouter", or.model(),
                    t.claudeAttempted(), fallbackReason, "ttft", ttftEx);
            }
            // ━━━ [Stability] TTFT 데드라인 초과 → 실패 기록 + Vertex 즉시 폴백 ━━━
            if (labStage) llmCircuitBreaker.recordIgnored();
            else llmCircuitBreaker.recordFailure(ttftEx.getDeadlineMs());
            log.warn("🔄 [{}-CIRCUIT] TTFT 초과 → Vertex 폴백 | deadline={}ms | state={} | slot={} | lab={} | roomId={}",
                t.logTag(), ttftEx.getDeadlineMs(), llmCircuitBreaker.getState(), t.slot(), labStage, t.roomId());
            try {
                OpenAiChatRequest fb = request(or, t.messages(), LlmCircuitBreaker.providerRouting(LlmCircuitBreaker.PROVIDER_VERTEX));
                StreamResult r = streamClient.streamCompletion(fb, t.onFirstScene(), t.onEventStatus(), 0); // Vertex는 데드라인 없음
                log.info("✅ [{}-CIRCUIT] Vertex 폴백 성공 | TTFT={}ms | roomId={}", t.logTag(), r.ttft(), t.roomId());
                return new Outcome(r, Failure.NONE, t.slot(), t.versionNo(), "openrouter", or.model(), t.claudeAttempted(),
                    vertexReason(fallbackReason), null, null);
            } catch (Exception fbEx) {
                log.error("❌ [{}-CIRCUIT] Vertex 폴백마저 실패 | slot={} | roomId={}", t.logTag(), t.slot(), t.roomId(), fbEx);
                return new Outcome(null, Failure.FALLBACK_FAILED, t.slot(), t.versionNo(), "openrouter", or.model(),
                    t.claudeAttempted(), vertexReason(fallbackReason), LlmCircuitBreaker.failureKind(fbEx), fbEx);
            }

        } catch (Exception e) {
            // 기타 예외 — AI Studio 시도였다면 provider 건강 신호(5xx·네트워크·404·408·429)만 서킷 실패로 센다.
            // 요청 자체의 4xx(잘못된 모델 ID·파라미터)와 실험실 단계의 실패는 세지 않는다(docs/67 §2-4) — 프로브였다면 슬롯만 반환.
            if (circuit && decision.isPrimary()) {
                if (!labStage && LlmCircuitBreaker.countsAsCircuitFailure(e)) llmCircuitBreaker.recordFailure(-1);
                else llmCircuitBreaker.recordIgnored();
            }
            log.error("[{}-LLM] stream failed | provider={} | kind={} | slot={} | v{} | lab={} | roomId={}", t.logTag(),
                decision == null ? "auto" : decision.provider(), LlmCircuitBreaker.failureKind(e), t.slot(), t.versionNo(),
                labStage, t.roomId(), e);
            return new Outcome(null, Failure.FAILED, t.slot(), t.versionNo(), "openrouter", or.model(), t.claudeAttempted(),
                fallbackReason, LlmCircuitBreaker.failureKind(e), e);
        }
    }

    /**
     * 칸 실효값 — 라이브 설정이 없거나 칸 설정이 비었으면 코드 기본값 그대로(같은 인스턴스). 해석이 예외를 내면(검증기가 막지만)
     * 그 턴은 코드 기본값으로 가고 경고(분당 1회)를 남긴다.
     */
    EffectiveSlot effectiveSlot(String mode, PromptLabRuntime.LiveSnapshot live, String slot) {
        Map<String, EffectiveSlot> d = codeDefaults.forMode(mode);
        if (d == null || d.get(slot) == null) throw new IllegalArgumentException("모델 체인이 모르는 모드·칸: " + mode + "/" + slot);
        EffectiveSlot code = d.get(slot);
        if (live == null || live.config() == null || live.config().slots().isEmpty()) return code;
        try {
            EffectiveSlot e = SlotResolver.resolve(mode, live.config().slots(), d).get(slot);
            return e == null ? code : e;
        } catch (RuntimeException | StackOverflowError ex) {
            long n = resolveFailures.incrementAndGet();
            long now = System.currentTimeMillis();
            long last = lastResolveWarnAt.get();
            if (now - last >= 60_000 && lastResolveWarnAt.compareAndSet(last, now)) {
                log.warn("🧪 [PROMPT-LAB] {} v{} 칸 {} 해석 실패 — 이 턴은 코드 기본값(누적 {}회) | {}",
                    mode, live.versionNo(), slot, n, ex.toString());
            }
            return code;
        }
    }

    /** OpenRouter 요청 — 칸 값 그대로. 코드 기본값이면 예전 리터럴 {@code (model, messages, 0.8, true, 0.3, 0.15, provider, json_object, max)}와 같다. */
    static OpenAiChatRequest request(OpenRouterStage or, List<OpenAiMessage> messages, Map<String, Object> provider) {
        Map<String, String> responseFormat = SlotCodeDefaults.JSON_NONE.equals(or.jsonMode())
            ? OpenRouterStreamClient.NO_RESPONSE_FORMAT : Map.of("type", "json_object");
        Map<String, Object> reasoning = or.reasoningEffort() == null ? null : Map.of("effort", or.reasoningEffort());
        return new OpenAiChatRequest(or.model(), messages, or.temperature(), true, or.frequencyPenalty(),
            or.presencePenalty(), provider, responseFormat, or.maxTokens(), reasoning);
    }

    /** 칸 해석 실패 누적(어드민 상태용). */
    public long resolveFailureCount() {
        return resolveFailures.get();
    }

    /**
     * [프롬프트 실험실 1c · spec §7] 라이브 턴 실행 기록 — 서비스가 체인 결과와 파싱 결과를 넘긴다(LLM 실패면 {@code parsed}=null).
     * 비동기 유한 큐에 넣기만 하고, <b>어떤 예외도 던지지 않는다</b>(기록 실패가 턴 실패가 되면 안 된다).
     */
    public void record(Outcome outcome, Boolean parsed) {
        if (outcome == null) return;
        PromptLabRunRecorder r = recorder;
        if (r != null) {
            try {
                r.recordLive(outcome, parsed);
            } catch (Throwable t) {   // 기록기 결함도 턴에 새지 않는다
                log.debug("🧪 [PROMPT-LAB] 실행 기록 생략: {}", t.toString());
            }
        }
        PromptLabEarlyWatch w = earlyWatch;
        if (w != null) {
            try {
                // [1단계 수리 · 상-1] 저장 직후 칸별 조기 경보 — 메모리 카운터만(DB·네트워크 없음)
                // 실험실 단계가 4xx라 코드 단계가 구제한 턴은 실험실 설정 기준으로는 실패다(수리 리뷰 하-3 — 설정이 죽어 있어도 경보가 나게)
                boolean labRescued = outcome.fallbackReason() != null && outcome.fallbackReason().contains("lab_4xx_code");
                w.observe(outcome.mode(), outcome.versionNo(), outcome.slot(),
                    outcome.ok() && !Boolean.FALSE.equals(parsed) && !labRescued, outcome.ok() && Boolean.FALSE.equals(parsed));
            } catch (Throwable t) {
                log.debug("🧪 [PROMPT-LAB] 조기 경보 집계 생략: {}", t.toString());
            }
        }
    }
}
