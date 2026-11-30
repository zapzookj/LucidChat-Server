package com.spring.aichat.service.promptlab;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.spring.aichat.domain.promptlab.PromptLabRun;
import com.spring.aichat.dto.chat.AiJsonOutput;
import com.spring.aichat.dto.chat.AiJsonOutputV2;
import com.spring.aichat.dto.openai.OpenAiChatRequest;
import com.spring.aichat.dto.openai.OpenAiMessage;
import com.spring.aichat.external.ClaudeChatStreamClient;
import com.spring.aichat.external.ClaudeChatStreamClient.ClaudeCall;
import com.spring.aichat.dto.theater.LlmSceneBatchOutput;
import com.spring.aichat.external.LlmCircuitBreaker;
import com.spring.aichat.external.OpenRouterClient;
import com.spring.aichat.external.OpenRouterStreamClient;
import com.spring.aichat.service.theater.TheaterBatchGenerator;
import com.spring.aichat.external.OpenRouterStreamClient.HttpStatusException;
import com.spring.aichat.service.promptlab.PromptLabConfig.OpenRouterStage;
import com.spring.aichat.service.util.LlmOutputParser;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;

/**
 * [프롬프트 실험실 1c · docs/67 §2-7] 시험 호출·게이트 핑 전용 경로 — <b>운영 상태를 건드리지 않는다</b>.
 *
 * <ul>
 *   <li>폴백 없음: 고른 단계 하나만 1회 호출한다(Claude 실패해도 OpenRouter로 넘어가지 않고, AI Studio 지연에도 Vertex로 넘어가지 않는다).</li>
 *   <li>서킷 미기록: {@link LlmCircuitBreaker}를 부르지 않는다(decide·record 0회). google_circuit 칸은 AI Studio provider로 고정하고 TTFT 데드라인을 걸지 않는다.</li>
 *   <li>쿨다운 미기록: Claude는 {@link ClaudeChatStreamClient#testStream}(쿨다운을 읽지도 쓰지도 않음)만 쓴다.</li>
 *   <li>실행 기록: kind=TEST + 요청 본문(키 없음 — 키는 클라이언트 헤더에만 있다).</li>
 * </ul>
 * 시크릿 칸은 설정과 무관하게 Claude 단계를 호출하지 않는다(이중 방어).
 */
@Slf4j
@Component
public class PromptLabTester {

    public static final String STAGE_CLAUDE = "claude";
    public static final String STAGE_OPENROUTER = "openrouter";
    static final long CLAUDE_TEST_TIMEOUT_MS = 120_000;
    static final int RESPONSE_HEAD = 2_000;
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final ClaudeChatStreamClient claude;
    private final OpenRouterStreamClient openRouter;
    private final PromptLabRunRecorder recorder;
    /** 라이브 턴 파서와 같은 매퍼(스프링 공용 ObjectMapper — 모르는 필드 무시). */
    private final ObjectMapper liveMapper;
    /** [3단계] 극장 배치 호출 클라이언트(운영 배치와 같은 비스트리밍 completeJson) — null이면 극장 시험 불가. */
    private final OpenRouterClient jsonClient;

    /** 테스트용 — 라이브 파서 매퍼는 스프링 부트 기본값과 같은 설정(모르는 필드 무시)으로 만든다. */
    public PromptLabTester(ClaudeChatStreamClient claude, OpenRouterStreamClient openRouter, PromptLabRunRecorder recorder) {
        this(claude, openRouter, recorder, bootLikeMapper());
    }

    public PromptLabTester(ClaudeChatStreamClient claude, OpenRouterStreamClient openRouter, PromptLabRunRecorder recorder,
                           ObjectMapper liveMapper) {
        this(claude, openRouter, recorder, liveMapper, null);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public PromptLabTester(ClaudeChatStreamClient claude, OpenRouterStreamClient openRouter, PromptLabRunRecorder recorder,
                           ObjectMapper liveMapper, OpenRouterClient jsonClient) {
        this.claude = claude;
        this.openRouter = openRouter;
        this.recorder = recorder;
        this.liveMapper = liveMapper == null ? bootLikeMapper() : liveMapper;
        this.jsonClient = jsonClient;
    }

    static ObjectMapper bootLikeMapper() {
        return new ObjectMapper().configure(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)
            .findAndRegisterModules();
    }

    /**
     * 한 단계 호출 결과. {@code parsed}: 채팅 응답 계약(scenes 배열 JSON)을 지키는지(느슨한 판정).
     * {@code liveParsed}·{@code sceneCount}: 라이브 턴과 같은 파서(V1 {@link AiJsonOutput} / V2 {@link AiJsonOutputV2},
     * {@link LlmOutputParser#extractJson})로 읽혔고 씬이 몇 개인지 — 자유·스토리 모드만(그 밖은 null).
     */
    public record Result(String stage, String provider, String requestModel, String responseModel, boolean ok,
                         boolean parsed, String text, String stopReason, Integer inputTokens, Integer outputTokens,
                         Integer cachedTokens, long latencyMs, long ttftMs, String errorKind, String error,
                         Boolean liveParsed, Integer sceneCount) {
        public Result(String stage, String provider, String requestModel, String responseModel, boolean ok,
                      boolean parsed, String text, String stopReason, Integer inputTokens, Integer outputTokens,
                      Integer cachedTokens, long latencyMs, long ttftMs, String errorKind, String error) {
            this(stage, provider, requestModel, responseModel, ok, parsed, text, stopReason, inputTokens, outputTokens,
                cachedTokens, latencyMs, ttftMs, errorKind, error, null, null);
        }

        /** 게이트 실제 프롬프트 시험의 통과 조건 — HTTP 성공(정상 종료) + 라이브 파서 통과 + 씬 1개 이상. */
        public boolean liveUsable() {
            return ok && Boolean.TRUE.equals(liveParsed) && sceneCount != null && sceneCount >= 1;
        }

        Result withLive(LiveParse lp) {
            return lp == null ? this : new Result(stage, provider, requestModel, responseModel, ok, parsed, text, stopReason,
                inputTokens, outputTokens, cachedTokens, latencyMs, ttftMs, errorKind, error, lp.parsed(), lp.scenes());
        }
    }

    /** 라이브 턴 파서 결과. */
    public record LiveParse(boolean parsed, int scenes, String error) {}

    /** Claude 키가 있어 운영 턴이 Claude 단계를 실제로 타는지. */
    public boolean claudeEnabled() {
        return claude != null && claude.enabled();
    }

    /**
     * [1단계 수리 · 리뷰 상-1] 라이브 턴과 같은 파싱 — V1 {@code ChatStreamService}·V2 {@code ChatStreamServiceV2}가 쓰는
     * {@code objectMapper.readValue(LlmOutputParser.extractJson(text), AiJsonOutput[V2].class)}. 자유·스토리 외 모드는 null.
     * parsed = 예외 없이 읽힘(V2는 운영도 빈 씬을 실패로 본다), scenes = 씬 수.
     */
    public LiveParse liveParse(String mode, String text) {
        boolean free = PromptLabCatalog.FREE.equals(mode), story = PromptLabCatalog.STORY.equals(mode);
        boolean theater = PromptLabCatalog.THEATER_BATCH.equals(mode);
        if (!free && !story && !theater) return null;
        if (text == null || text.isBlank()) return new LiveParse(false, 0, "빈 응답");
        if (theater) {
            // [3단계] 운영 배치와 같은 파싱 — TheaterBatchGenerator.extractJson → LlmSceneBatchOutput, validateBatch(씬 1개 이상)
            try {
                LlmSceneBatchOutput o = liveMapper.readValue(TheaterBatchGenerator.extractJson(text), LlmSceneBatchOutput.class);
                int n = o == null || o.scenes() == null ? 0 : o.scenes().size();
                return n == 0 ? new LiveParse(false, 0, "배치에 씬이 없다(운영 validateBatch 실패)") : new LiveParse(true, n, null);
            } catch (Exception e) {
                String m = e.getClass().getSimpleName() + ": " + e.getMessage();
                return new LiveParse(false, 0, m.length() > 300 ? m.substring(0, 300) : m);
            }
        }
        try {
            String json = LlmOutputParser.extractJson(text);
            int n;
            if (free) {
                AiJsonOutput o = liveMapper.readValue(json, AiJsonOutput.class);
                n = o == null || o.scenes() == null ? 0 : o.scenes().size();
            } else {
                AiJsonOutputV2 o = liveMapper.readValue(json, AiJsonOutputV2.class);
                n = o == null || o.scenes() == null ? 0 : o.scenes().size();
                if (n == 0) return new LiveParse(false, 0, "씬 없음(운영 V2는 PARSE_ERROR)");
            }
            return new LiveParse(true, n, n == 0 ? "씬 없음" : null);
        } catch (Exception e) {
            String m = e.getClass().getSimpleName() + ": " + e.getMessage();
            return new LiveParse(false, 0, m.length() > 300 ? m.substring(0, 300) : m);
        }
    }

    /**
     * Claude 단계 1회. 시크릿 칸이면 호출하지 않고 실패 결과(그 칸엔 Claude가 없다).
     *
     * @param masker 기록·응답에 남길 본문 가림(닉네임·페르소나). null이면 원문.
     */
    public Result callClaude(String mode, String slot, Integer versionNo, ClaudeCall call, boolean secretSlot,
                             List<OpenAiMessage> messages, String purpose, UnaryOperator<String> masker) {
        if (secretSlot) return failed(STAGE_CLAUDE, "claude", call == null ? null : call.model(), "secret_slot",
            "시크릿 칸은 Claude 단계를 호출하지 않는다");
        if (call == null) return failed(STAGE_CLAUDE, "claude", null, "no_claude_stage", "이 칸에는 Claude 단계가 없다");
        UnaryOperator<String> mask = masker == null ? UnaryOperator.identity() : masker;
        ClaudeChatStreamClient.TestResult t = claude.testStream(call, messages, CLAUDE_TEST_TIMEOUT_MS);
        boolean usable = t.completed() && "end_turn".equals(t.stopReason());
        boolean parsed = t.completed() && isChatJson(t.text());
        Result r = new Result(STAGE_CLAUDE, "claude", call.model(), t.responseModel(), usable, parsed,
            mask.apply(head(t.text())), t.stopReason(), t.inputTokens(), t.outputTokens(), t.cachedTokens(), t.latencyMs(),
            t.ttftMs(), t.failureReason() != null ? t.failureReason() : usable ? null : "stop:" + t.stopReason(),
            t.error() == null ? null : mask.apply(t.error())).withLive(t.completed() ? liveParse(mode, t.text()) : null);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("purpose", purpose);
        try {
            body.putAll(claude.describeRequest(call, masked(messages, mask)));   // 가림은 직렬화 전 원문에(리뷰 중-2)
        } catch (Exception e) {
            body.put("describeError", e.toString());
        }
        record(mode, slot, versionNo, r, body, mask);
        return r;
    }

    /** OpenRouter 단계 1회 — 서킷·Vertex 폴백 없음. */
    public Result callOpenRouter(String mode, String slot, Integer versionNo, OpenRouterStage stage, List<OpenAiMessage> messages,
                                 String purpose, UnaryOperator<String> masker) {
        UnaryOperator<String> mask = masker == null ? UnaryOperator.identity() : masker;
        if (stage == null || stage.model() == null || stage.model().isBlank())
            return failed(STAGE_OPENROUTER, "openrouter", null, "no_model", "OpenRouter 모델이 비었다");
        boolean circuit = stage.routing() == null || PromptLabValidator.ROUTING_GOOGLE_CIRCUIT.equals(stage.routing());
        // google_circuit 칸은 운영 1차 경로(AI Studio 고정)와 같은 provider로 — 서킷 상태는 읽지도 쓰지도 않는다
        OpenAiChatRequest req = ChatModelChain.request(stage, messages,
            circuit ? LlmCircuitBreaker.providerRouting(LlmCircuitBreaker.PROVIDER_AI_STUDIO) : null);
        long start = System.currentTimeMillis();
        Result r;
        try {
            OpenRouterStreamClient.StreamResult s = openRouter.streamCompletion(req, null, null, 0);
            long latency = System.currentTimeMillis() - start;
            // 잘림·스트림 오류로 끝났으면 성공으로 세지 않는다(Claude 쪽 end_turn 기준과 맞춘다 — 리뷰 하-5)
            boolean usable = !UNUSABLE_FINISH.contains(String.valueOf(s.stopReason()));
            r = new Result(STAGE_OPENROUTER, "openrouter", stage.model(), s.responseModel(), usable, isChatJson(s.fullResponse()),
                mask.apply(head(s.fullResponse())), s.stopReason(), s.inputTokens(), s.outputTokens(), s.cachedTokens(),
                latency, s.ttft(), usable ? null : "stop:" + s.stopReason(), null).withLive(liveParse(mode, s.fullResponse()));
        } catch (Exception e) {
            long latency = System.currentTimeMillis() - start;
            String kind = LlmCircuitBreaker.failureKind(e);
            String status = e instanceof HttpStatusException h ? "HTTP " + h.statusCode() + ": " : "";
            r = new Result(STAGE_OPENROUTER, "openrouter", stage.model(), null, false, false, "", null, null, null, null,
                latency, -1, kind, mask.apply(clip(status + e.getMessage(), 1_000)));
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("purpose", purpose);
        try {
            body.put("provider", "openrouter");
            // 가림은 직렬화 전 원문에 — JSON 이스케이프(줄바꿈·따옴표)가 끼면 정확 일치가 깨진다(리뷰 중-2)
            body.put("request", MAPPER.valueToTree(OpenRouterStreamClient.streamRequestOf(ChatModelChain.request(stage,
                masked(messages, mask), req.provider()))));
        } catch (Exception e) {
            body.put("describeError", e.toString());
        }
        record(mode, slot, versionNo, r, body, mask);
        return r;
    }

    /**
     * [3단계] 극장 배치 1회 — 운영 배치와 같은 {@link OpenRouterClient#completeJsonDetailed}(비스트리밍·json_object·잘림 1회 재시도),
     * 서킷·쿨다운과 무관(이 경로는 원래 전역 장치를 쓰지 않는다), 코드 경로 폴백 없음. 기록 kind=TEST(+ run_key).
     *
     * @param runKey 실행 기록 키(예: "test:room:12" / "gate:sample:s_act1_first_1h")
     */
    public Result callTheater(String slot, Integer versionNo, String model, String system, String user, int maxTokens,
                              double temperature, String purpose, UnaryOperator<String> masker, String runKey) {
        UnaryOperator<String> mask = masker == null ? UnaryOperator.identity() : masker;
        String mode = PromptLabCatalog.THEATER_BATCH;
        if (jsonClient == null) return failed(STAGE_OPENROUTER, "openrouter", model, "no_client", "극장 배치 클라이언트 없음");
        if (model == null || model.isBlank()) return failed(STAGE_OPENROUTER, "openrouter", null, "no_model", "모델이 비었다");
        long start = System.currentTimeMillis();
        Result r;
        try {
            OpenRouterClient.JsonCompletion c = jsonClient.completeJsonDetailed(model, system, user, maxTokens, temperature);
            boolean usable = !UNUSABLE_FINISH.contains(String.valueOf(c.finishReason()));
            String stop = c.lengthRetried() ? "length_retried:" + c.finishReason() : c.finishReason();
            r = new Result(STAGE_OPENROUTER, "openrouter", model, c.responseModel(), usable, isChatJson(c.content()),
                mask.apply(head(c.content())), stop, c.inputTokens(), c.outputTokens(), c.cachedTokens(),
                System.currentTimeMillis() - start, -1, usable ? null : "stop:" + c.finishReason(), null)
                .withLive(liveParse(mode, c.content()));
        } catch (Exception e) {
            r = new Result(STAGE_OPENROUTER, "openrouter", model, null, false, false, "", null, null, null, null,
                System.currentTimeMillis() - start, -1, TheaterBatchLab.errorKind(e), mask.apply(clip(e.getMessage(), 1_000)));
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("purpose", purpose);
        body.put("provider", "openrouter");
        Map<String, Object> req = new LinkedHashMap<>();   // completeJson 본문과 같은 모양(키 없음) — 가림은 직렬화 전 원문에
        req.put("model", model);
        req.put("max_tokens", maxTokens);
        req.put("temperature", temperature);
        req.put("stream", false);
        req.put("response_format", Map.of("type", "json_object"));
        req.put("messages", List.of(Map.of("role", "system", "content", mask.apply(system == null ? "" : system)),
            Map.of("role", "user", "content", mask.apply(user == null ? "" : user))));
        body.put("request", req);
        record(mode, slot, versionNo, r, body, mask, runKey);
        return r;
    }

    private void record(String mode, String slot, Integer versionNo, Result r, Map<String, Object> body, UnaryOperator<String> mask) {
        record(mode, slot, versionNo, r, body, mask, null);
    }

    private void record(String mode, String slot, Integer versionNo, Result r, Map<String, Object> body, UnaryOperator<String> mask,
                        String runKey) {
        try {
            String json = mask.apply(MAPPER.writeValueAsString(body));
            recorder.enqueue(new PromptLabRunRecorder.RunRow(LocalDateTime.now(), mode, slot, versionNo,
                PromptLabRun.KIND_TEST, r.provider(), r.requestModel(), r.responseModel(), false, null, r.inputTokens(),
                r.outputTokens(), r.cachedTokens(), r.latencyMs(), r.stopReason(), r.ok(), r.errorKind(), json, runKey));
        } catch (Exception e) {
            log.debug("🧪 [PROMPT-LAB] 시험 호출 기록 생략: {}", e.toString());
        }
    }

    /** OpenRouter finish_reason 중 응답을 못 쓰는 것. */
    static final java.util.Set<String> UNUSABLE_FINISH = java.util.Set.of("length", "error", "content_filter");

    /** 메시지 본문을 가린 사본(기록용). */
    static List<OpenAiMessage> masked(List<OpenAiMessage> messages, UnaryOperator<String> mask) {
        if (messages == null) return List.of();
        return messages.stream().map(m -> new OpenAiMessage(m.role(), mask.apply(m.content()), m.cache_control())).toList();
    }

    private static Result failed(String stage, String provider, String model, String kind, String error) {
        return new Result(stage, provider, model, null, false, false, "", null, null, null, null, 0, -1, kind, error);
    }

    /** 채팅 응답 계약(V1·V2 공통): scenes 배열을 가진 JSON 객체. */
    public static boolean isChatJson(String text) {
        if (text == null || text.isBlank()) return false;
        try {
            JsonNode root = MAPPER.readTree(LlmOutputParser.extractJson(text));
            return root != null && root.isObject() && root.path("scenes").isArray();
        } catch (Exception e) {
            return false;
        }
    }

    static String head(String s) {
        return clip(s == null ? "" : s, RESPONSE_HEAD);
    }

    private static String clip(String s, int max) {
        return s == null || s.length() <= max ? s : s.substring(0, max);
    }
}
