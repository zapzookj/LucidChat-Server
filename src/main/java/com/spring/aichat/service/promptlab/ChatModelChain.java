package com.spring.aichat.service.promptlab;

import com.spring.aichat.dto.openai.OpenAiChatRequest;
import com.spring.aichat.dto.openai.OpenAiMessage;
import com.spring.aichat.external.ClaudeChatStreamClient;
import com.spring.aichat.external.ClaudeChatStreamClient.ClaudeCall;
import com.spring.aichat.external.LlmCircuitBreaker;
import com.spring.aichat.external.LlmCircuitBreaker.TtftTimeoutException;
import com.spring.aichat.external.OpenRouterStreamClient;
import com.spring.aichat.external.OpenRouterStreamClient.StreamResult;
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
                          PromptLabRunRecorder recorder, PromptLabEarlyWatch earlyWatch, PromptLabRuntime runtime) {
        this(claudeStreamClient, streamClient, llmCircuitBreaker, codeDefaults, recorder, earlyWatch,
            runtime == null ? null : (java.util.function.BooleanSupplier) runtime::isEnabled);
    }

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
        long start = System.currentTimeMillis();
        // [1단계 수리 · 하-9] 킬 스위치가 꺼져 있으면 어떤 라이브 스냅샷이 넘어와도 순수 코드 기본값(실험실 오버라이드 전부 생략)
        if (live != null && labEnabled != null && !labEnabled.getAsBoolean()) live = null;
        String slot = SlotCodeDefaults.slotOf(secret, boost);
        int versionNo = live == null ? 0 : live.versionNo();
        EffectiveSlot eff = effectiveSlot(mode, live, slot);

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
                    "ttft_vertex", null, null);
            } catch (Exception fbEx) {
                log.error("❌ [{}-CIRCUIT] Vertex 폴백마저 실패 | slot={} | roomId={}", t.logTag(), t.slot(), t.roomId(), fbEx);
                return new Outcome(null, Failure.FALLBACK_FAILED, t.slot(), t.versionNo(), "openrouter", or.model(),
                    t.claudeAttempted(), "ttft_vertex", LlmCircuitBreaker.failureKind(fbEx), fbEx);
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
