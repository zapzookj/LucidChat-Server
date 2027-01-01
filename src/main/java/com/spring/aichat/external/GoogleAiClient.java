package com.spring.aichat.external;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.spring.aichat.config.GoogleAiStudioProperties;
import com.spring.aichat.dto.openai.OpenAiMessage;
import com.spring.aichat.external.OpenRouterStreamClient.StreamResult;
import com.spring.aichat.service.stream.SceneStreamExtractor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * [LLM 라우팅 · docs/74] Google AI Studio(Gemini API 직결) 클라이언트 — SDK 없이 REST.
 *
 * <p><b>요청·응답 형식은 2026-12-15 실서버 실측으로 고정했다</b>(docs/74 §3 — 모델 gemini-3-flash-preview·3.1-pro-preview·3.8-flash):
 * <ul>
 *   <li>{@code POST {base}/models/{model}:streamGenerateContent?alt=sse}(스트림) · {@code :generateContent}(일반), 키는 헤더 {@code x-goog-api-key}
 *       (URL 쿼리에 넣지 않는다 — 접근 로그에 남는다).</li>
 *   <li>스트림은 {@code data: {GenerateContentResponse}} 줄의 나열이고 <b>[DONE] 표식 없이 끝난다</b>. 마지막 청크에 {@code finishReason}이 온다.
 *       {@code usageMetadata}는 모든 청크에 누적값으로 온다(마지막 값을 쓴다). 사고 토큰은 {@code thoughtsTokenCount}로 따로 —
 *       {@code candidatesTokenCount}에는 들어 있지 않다(76+72+221=369 실측).</li>
 *   <li>{@code frequencyPenalty}·{@code presencePenalty}를 보내면 <b>400 "Penalty is not enabled for this model"</b> → 보내지 않는다.</li>
 *   <li>{@code temperature}는 보내지 않는다 — 공식 문서: 3.6 Flash 이후는 무시(곧 400), 그 전 Gemini 3은 기본값 유지 권고(docs/61 "온도 권고 위반" 대응).</li>
 *   <li>사고 수준은 <b>항상 명시</b>한다({@code generationConfig.thinkingConfig.thinkingLevel}, docs/61 "사고 수준 미지정" 대응).
 *       Gemini 3 이후는 사고를 끌 수 없다. {@code maxOutputTokens}는 사고 토큰을 포함하므로 여유분을 더한다.</li>
 *   <li>JSON 모드 = {@code responseMimeType: "application/json"}(스키마 없이 동작 확인).</li>
 *   <li>같은 role이 연속된 {@code contents}도 200으로 받지만, Claude 경로와 같은 변환({@link ClaudeChatStreamClient#convert})을 써서 병합해 보낸다.</li>
 *   <li>오류 본문 {@code {"error":{"code","message","status","details":[{"reason"}]}}}. <b>잘못된 키는 401이 아니라 400</b>
 *       ({@code status=INVALID_ARGUMENT, details[].reason=API_KEY_INVALID}), 없는 모델은 404 {@code NOT_FOUND}.</li>
 * </ul>
 * [확인필요: 실응답 미관측] 안전 차단({@code promptFeedback.blockReason}·{@code finishReason=SAFETY|PROHIBITED_CONTENT})과 429·5xx 본문은
 * 문서 스키마만 보고 구현했다 — 어떤 값이 오든 "STOP이 아닌 종료 = 못 쓰는 응답"으로 처리해 다음 순위로 넘긴다.
 *
 * <p>{@link #tryStream}은 <b>절대 던지지 않는다</b>(Claude 클라이언트와 같은 계약). 콜백은 호출 스레드에서 실행한다.
 */
@Slf4j
@Component
public class GoogleAiClient {

    /** 사고 토큰이 maxOutputTokens를 같이 쓴다 — 잘림 방지 여유분(Claude 경로와 같은 값). */
    static final int THINKING_TOKEN_HEADROOM = 4096;
    private static final int BAD_REQUEST_STREAK_LIMIT = 3;

    public static final Set<String> THINKING_LEVELS = Set.of("minimal", "low", "medium", "high", "xhigh");
    public static final String DEFAULT_THINKING = "low";

    public static final String FAIL_SKIPPED = "skipped";
    public static final String FAIL_COOLDOWN = "cooldown";
    public static final String FAIL_KEY_COOLDOWN = "key_cooldown";
    public static final String FAIL_TIMEOUT_FIRST = "timeout_first_text";
    public static final String FAIL_TIMEOUT_IDLE = "timeout_idle";
    public static final String FAIL_AUTH = "auth";
    public static final String FAIL_RATE = "rate_limit";
    public static final String FAIL_4XX = "4xx";
    public static final String FAIL_5XX = "5xx";
    public static final String FAIL_NETWORK = "network";
    public static final String FAIL_BLOCKED = "blocked";
    public static final String FAIL_MAX_TOKENS = "max_tokens";
    public static final String FAIL_PARTIAL = "partial";
    public static final String FAIL_EMPTY = "empty";
    public static final String FAIL_NON_JSON = "non_json";
    public static final String FAIL_ERROR = "error";

    /**
     * 1회 호출 파라미터. {@code maxTokens}는 호출부 값(여유분 전). {@code thinking}: minimal|low|medium|high|xhigh(null = low, 모델마다 받는 수준이 다르다 — Neon은 minimal을 400으로 거절).
     * {@code json}: true면 JSON 모드.
     */
    public record GoogleCall(String model, String thinking, int maxTokens, boolean json) {
        public GoogleCall {
            if (thinking == null || thinking.isBlank()) thinking = DEFAULT_THINKING;
        }
    }

    /** 스트림 시도 결과. 성공이면 {@code result}, 아니면 null + {@code failureReason}(위 FAIL_* — 차단이면 "blocked:SAFETY" 꼴). */
    public record Attempt(StreamResult result, boolean firstSceneEmitted, boolean eventStatusEmitted, String failureReason,
                          Integer httpStatus) {
        public boolean succeeded() {
            return result != null;
        }

        /** 시도조차 하지 않았는지(키 없음·쿨다운·요청 조립 실패). */
        public boolean skipped() {
            return FAIL_SKIPPED.equals(failureReason) || FAIL_COOLDOWN.equals(failureReason)
                || FAIL_KEY_COOLDOWN.equals(failureReason);
        }
    }

    /** 일반(비스트림) 호출 결과. */
    public record Completion(String text, String finishReason, String responseModel, Integer inputTokens,
                             Integer outputTokens, Integer cachedTokens, Integer thoughtTokens, long latencyMs) {}

    /** 일반 호출 실패 — HTTP 상태(없으면 null)와 분류 코드를 싣는다. */
    public static class GoogleApiException extends RuntimeException {
        private final Integer status;
        private final String kind;

        public GoogleApiException(Integer status, String kind, String message) {
            super(message);
            this.status = status;
            this.kind = kind;
        }

        public Integer status() { return status; }
        public String kind() { return kind; }
    }

    private final GoogleAiStudioProperties props;
    private final ObjectMapper mapper;
    private final HttpClient http;
    private final ScheduledExecutorService watchdog;
    /** 켜져 있으면 같은 호출을 OpenRouter로 보낸다(docs/74 §9) — 형식만 {@link OpenRouterGemini}가 옮기고 나머지 동작은 같다. */
    private final boolean openRouter;

    private final AtomicLong keySkipUntil = new AtomicLong(0);
    private final ConcurrentHashMap<String, AtomicLong> modelSkipUntil = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, AtomicInteger> badRequestStreak = new ConcurrentHashMap<>();

    @Autowired
    public GoogleAiClient(GoogleAiStudioProperties props, ObjectMapper mapper) {
        this(props, mapper, false);
    }

    /** @param openRouter true면 {@code props}의 키·주소가 OpenRouter 것이다 */
    public GoogleAiClient(GoogleAiStudioProperties props, ObjectMapper mapper, boolean openRouter) {
        this.openRouter = openRouter;
        this.props = props;
        this.mapper = mapper;
        this.http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
        this.watchdog = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "google-ai-watchdog");
            t.setDaemon(true);
            return t;
        });
        if (openRouter) log.info("🔵 [GOOGLE-AI] OpenRouter 경유 {}", props.enabled() ? "활성" : "비활성(OPENROUTER_API_KEY 없음)");
        else log.info("🔵 [GOOGLE-AI] {}", props.enabled() ? "직결 경로 활성(GOOGLE_AI_STUDIO_API_KEY 있음)"
            : "GOOGLE_AI_STUDIO_API_KEY 없음 — 직결 경로 비활성");
    }

    public boolean enabled() {
        return props.enabled();
    }

    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
    //  요청 조립 (순수 함수 — 테스트 대상)
    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━

    /**
     * OpenAI 형식 메시지 → generateContent 요청 본문. 변환 규칙은 Claude 경로와 같다({@link ClaudeChatStreamClient#convert}):
     * 맨 앞·맨 뒤 system 묶음 → {@code systemInstruction}(parts 여러 개), 중간 system → 표식 붙인 user 턴, 같은 role 연속 병합,
     * 대화는 user로 시작·종료. assistant → role "model".
     */
    static Map<String, Object> buildBody(GoogleCall call, List<OpenAiMessage> messages) {
        ClaudeChatStreamClient.Converted c = ClaudeChatStreamClient.convert(messages);
        Map<String, Object> body = new LinkedHashMap<>();
        if (!c.system().isEmpty()) {
            List<Map<String, Object>> parts = new ArrayList<>();
            for (String s : c.system()) parts.add(Map.of("text", s));
            body.put("systemInstruction", Map.of("parts", parts));
        }
        List<Map<String, Object>> contents = new ArrayList<>();
        for (ClaudeChatStreamClient.Turn t : c.turns()) {
            Map<String, Object> turn = new LinkedHashMap<>();
            turn.put("role", "assistant".equals(t.role()) ? "model" : "user");
            turn.put("parts", List.of(Map.of("text", t.content())));
            contents.add(turn);
        }
        body.put("contents", contents);

        Map<String, Object> gen = new LinkedHashMap<>();
        gen.put("maxOutputTokens", call.maxTokens() + THINKING_TOKEN_HEADROOM);
        if (call.json()) gen.put("responseMimeType", "application/json");
        gen.put("thinkingConfig", Map.of("thinkingLevel", call.thinking().toUpperCase(java.util.Locale.ROOT)));
        body.put("generationConfig", gen);
        body.put("safetySettings", SAFETY_OFF);
        return body;
    }

    /**
     * 조정 가능한 4개 범주를 OFF로 명시한다(2.5 이후 기본값도 Off — 문서. 명시는 기본값이 바뀌어도 동작이 안 바뀌게 하려는 것).
     * 아동 안전 등 내장 보호는 조정 대상이 아니며 항상 걸린다.
     */
    public static final List<Map<String, String>> SAFETY_OFF = List.of(
        Map.of("category", "HARM_CATEGORY_HARASSMENT", "threshold", "OFF"),
        Map.of("category", "HARM_CATEGORY_HATE_SPEECH", "threshold", "OFF"),
        Map.of("category", "HARM_CATEGORY_SEXUALLY_EXPLICIT", "threshold", "OFF"),
        Map.of("category", "HARM_CATEGORY_DANGEROUS_CONTENT", "threshold", "OFF"));

    private HttpRequest request(String model, boolean stream, String json) {
        return request(model, stream, json, stream ? 300_000 : 120_000);
    }

    private HttpRequest request(String model, boolean stream, String json, long timeoutMs) {
        if (openRouter) {
            String body;
            try {
                body = OpenRouterGemini.request(model, mapper.readTree(json), stream).toString();
            } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
                throw new IllegalArgumentException("요청 변환 실패", e);
            }
            return HttpRequest.newBuilder().uri(URI.create(props.baseUrl() + "/chat/completions"))
                .header("Authorization", "Bearer " + props.apiKey())
                .header("Content-Type", "application/json")
                .timeout(Duration.ofMillis(timeoutMs))
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                .build();
        }
        String url = props.baseUrl() + "/models/" + model + (stream ? ":streamGenerateContent?alt=sse" : ":generateContent");
        return HttpRequest.newBuilder().uri(URI.create(url))
            .header("x-goog-api-key", props.apiKey())
            .header("Content-Type", "application/json")
            .timeout(Duration.ofMillis(timeoutMs))
            .POST(HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8))
            .build();
    }

    /** 받은 JSON을 Gemini 모양으로. OpenRouter는 200 안에도 오류를 담아 보낸다 — HTTP 오류와 같이 다룬다. */
    private JsonNode shape(JsonNode n, String model, boolean useCooldown) {
        if (!openRouter) return n;
        JsonNode err = n.hasNonNull("error") ? n.path("error") : n.path("choices").path(0).path("error");
        if (err.isObject()) {
            int code = err.path("code").asInt(502);
            String body = Map.of("error", err).toString();
            try { body = mapper.writeValueAsString(Map.of("error", err)); } catch (Exception ignored) { }
            throw new GoogleApiException(code, classifyHttp(code, body, model, useCooldown), errorMessage(body));
        }
        return OpenRouterGemini.response(n);
    }

    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
    //  스트림 (채팅 턴)
    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━

    /** 채팅 턴 스트림 — 응답은 채팅 계약(scenes 배열을 가진 JSON)이어야 성공이다. */
    public Attempt tryStream(GoogleCall call, List<OpenAiMessage> messages,
                             Consumer<String> onFirstScene, Consumer<String> onEventStatus) {
        return tryStream(call, messages, onFirstScene, onEventStatus, true, true);
    }

    /**
     * @param requireChatJson 끝까지 받은 응답이 채팅 JSON 계약을 지켰는지까지 본다(시험·핑은 false)
     * @param useCooldown     쿨다운을 읽고 쓴다(어드민 시험·핑은 false — 운영 상태를 건드리지 않는다)
     */
    public Attempt tryStream(GoogleCall call, List<OpenAiMessage> messages, Consumer<String> onFirstScene,
                             Consumer<String> onEventStatus, boolean requireChatJson, boolean useCooldown) {
        if (!props.enabled() || call == null || call.model() == null || call.model().isBlank()) return skipped(FAIL_SKIPPED);
        String model = call.model();
        long start = System.currentTimeMillis();
        if (useCooldown) {
            if (start < keySkipUntil.get()) return skipped(FAIL_KEY_COOLDOWN);
            AtomicLong until = modelSkipUntil.get(model);
            if (until != null && start < until.get()) return skipped(FAIL_COOLDOWN);
        }
        String json;
        try {
            json = mapper.writeValueAsString(buildBody(call, messages));
        } catch (Exception e) {
            log.error("🔵 [GOOGLE-AI] 요청 조립 실패 | model={}", model, e);
            return skipped(FAIL_SKIPPED);
        }

        StringBuilder buffer = new StringBuilder(4096);
        SceneStreamExtractor extractor = new SceneStreamExtractor();
        Meta meta = new Meta();
        boolean firstSceneEmitted = false, eventStatusEmitted = false;
        long ttft = -1, ttfs = -1;

        AtomicBoolean timedOut = new AtomicBoolean(false);
        AtomicLong lastActivity = new AtomicLong(-1);   // -1 = 아직 텍스트 없음
        AtomicReference<InputStream> streamRef = new AtomicReference<>();
        CompletableFuture<HttpResponse<InputStream>> future;
        try {
            future = http.sendAsync(request(model, true, json), HttpResponse.BodyHandlers.ofInputStream());
        } catch (RuntimeException e) {   // 잘못된 모델 문자열(URI)·헤더 값 — 던지지 않는다
            log.warn("🔵 [GOOGLE-AI] 요청 생성 실패 | model={} | {}", model, e.getClass().getSimpleName());
            return new Attempt(null, false, false, FAIL_4XX, null);
        }
        ScheduledFuture<?> guard = watchdog.scheduleAtFixedRate(() -> {
            long now = System.currentTimeMillis();
            long last = lastActivity.get();
            boolean over = last < 0 ? now - start > props.firstTextDeadlineMs() : now - last > props.idleTimeoutMs();
            if (over && timedOut.compareAndSet(false, true)) {
                future.cancel(true);
                InputStream s = streamRef.get();
                if (s != null) try { s.close(); } catch (Exception ignored) { }
            }
        }, 250, 250, TimeUnit.MILLISECONDS);

        try {
            HttpResponse<InputStream> response;
            try {
                response = future.join();
            } catch (CancellationException | CompletionException e) {
                if (timedOut.get()) return timeout(model, useCooldown, false, firstSceneEmitted, eventStatusEmitted);
                if (useCooldown) modelCooldown(model, props.errorCooldownSec());
                log.warn("🔵 [GOOGLE-AI] 연결 실패 | model={} | {}", model, String.valueOf(e.getCause() == null ? e : e.getCause()));
                return new Attempt(null, false, false, FAIL_NETWORK, null);
            }
            streamRef.set(response.body());   // 워치독이 오류 본문 읽기·스트림 읽기 어느 쪽이든 끊을 수 있게 먼저 건다
            if (response.statusCode() != 200) {
                String errBody;
                try (InputStream eb = response.body()) {
                    errBody = new String(eb.readAllBytes(), StandardCharsets.UTF_8);
                }
                return new Attempt(null, false, false, classifyHttp(response.statusCode(), errBody, model, useCooldown),
                    response.statusCode());
            }
            if (timedOut.get()) {
                try { response.body().close(); } catch (Exception ignored) { }   // 안 닫으면 서버가 계속 생성한다(과금)
                return timeout(model, useCooldown, false, false, false);
            }

            try (BufferedReader reader = new BufferedReader(new InputStreamReader(response.body(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    if (!line.startsWith("data:")) continue;
                    String data = line.substring(5).trim();
                    if (data.isEmpty()) continue;
                    JsonNode chunk;
                    try {
                        chunk = mapper.readTree(data);
                    } catch (Exception e) {
                        continue;
                    }
                    chunk = shape(chunk, model, useCooldown);
                    meta.observe(chunk);
                    String token = visibleText(chunk);
                    if (token.isEmpty()) continue;
                    long now = System.currentTimeMillis();
                    lastActivity.set(now);
                    if (ttft < 0) {
                        ttft = now - start;
                        log.info("🔵 [GOOGLE-AI] TTFT: {}ms | model={}", ttft, model);
                    }
                    buffer.append(token);
                    String bufferStr = buffer.toString();
                    if (!extractor.isEventStatusExtracted() && onEventStatus != null) {
                        String eventStatus = extractor.tryExtractEventStatus(bufferStr);
                        if (eventStatus != null) {
                            eventStatusEmitted = true;
                            try { onEventStatus.accept(eventStatus); }
                            catch (Exception cbErr) { log.warn("🔵 [GOOGLE-AI] onEventStatus callback failed", cbErr); }
                        }
                    }
                    if (!extractor.isFirstSceneExtracted()) {
                        String firstScene = extractor.tryExtractFirstScene(bufferStr);
                        if (firstScene != null) {
                            ttfs = now - start;
                            firstSceneEmitted = true;
                            if (onFirstScene != null) {
                                try { onFirstScene.accept(firstScene); }
                                catch (Exception cbErr) { log.warn("🔵 [GOOGLE-AI] onFirstScene callback failed", cbErr); }
                            }
                        }
                    }
                }
            }
            if (timedOut.get()) return timeout(model, useCooldown, ttft >= 0, firstSceneEmitted, eventStatusEmitted);

            AtomicInteger streak = badRequestStreak.get(model);
            if (streak != null) streak.set(0);
            String text = buffer.toString();
            String problem = unusable(meta, text, requireChatJson);
            if (problem != null) {
                log.warn("🔵 [GOOGLE-AI] 못 쓰는 응답({}) | model={} | finish={} | block={} | chars={}",
                    problem, model, meta.finishReason, meta.blockReason, text.length());
                return new Attempt(null, firstSceneEmitted, eventStatusEmitted, problem, 200);
            }
            log.info("🔵 [GOOGLE-AI] Complete | ttft={}ms | ttfs={}ms | chars={} | model={} | in={} out={} thought={}",
                ttft, ttfs, text.length(), model, meta.inputTokens, meta.outputTokens, meta.thoughtTokens);
            return new Attempt(new StreamResult(text, null, ttft, ttfs, meta.model == null ? model : meta.model,
                meta.inputTokens, meta.billedOutput(), meta.cachedTokens, meta.finishReason),
                firstSceneEmitted, eventStatusEmitted, null, 200);
        } catch (GoogleApiException e) {   // 스트림 안에 담겨 온 오류 — 쿨다운은 분류할 때 걸었다
            return new Attempt(null, firstSceneEmitted, eventStatusEmitted, ttft >= 0 ? FAIL_PARTIAL : e.kind(), e.status());
        } catch (Exception e) {
            if (timedOut.get()) return timeout(model, useCooldown, ttft >= 0, firstSceneEmitted, eventStatusEmitted);
            if (useCooldown) modelCooldown(model, props.errorCooldownSec());
            log.warn("🔵 [GOOGLE-AI] 스트림 중 오류 | model={} | {}", model, e.toString());
            return new Attempt(null, firstSceneEmitted, eventStatusEmitted, ttft >= 0 ? FAIL_PARTIAL : FAIL_NETWORK, null);
        } finally {
            guard.cancel(false);
        }
    }

    private Attempt timeout(String model, boolean useCooldown, boolean afterText, boolean fs, boolean es) {
        if (useCooldown) modelCooldown(model, props.errorCooldownSec());
        log.warn("🔵 [GOOGLE-AI] {} — 다음 순위로 | model={}", afterText ? "청크 간 무응답" : "첫 텍스트 데드라인 초과", model);
        return new Attempt(null, fs, es, afterText ? FAIL_TIMEOUT_IDLE : FAIL_TIMEOUT_FIRST, null);
    }

    private static Attempt skipped(String reason) {
        return new Attempt(null, false, false, reason, null);
    }

    /** 끝까지 받은 응답을 못 쓰는 이유 코드. 쓸 수 있으면 null. */
    static String unusable(Meta meta, String text, boolean requireChatJson) {
        if (meta.blockReason != null) return FAIL_BLOCKED + ":" + meta.blockReason;
        String fr = meta.finishReason;
        if (fr == null) return FAIL_PARTIAL;
        if ("MAX_TOKENS".equals(fr)) return FAIL_MAX_TOKENS;
        if (!"STOP".equals(fr)) return FAIL_BLOCKED + ":" + fr;
        if (text.isBlank()) return FAIL_EMPTY;
        if (requireChatJson && !ClaudeChatStreamClient.isChatJson(text)) return FAIL_NON_JSON;
        return null;
    }

    /** 청크의 보이는 텍스트(사고 요약 part 제외). */
    static String visibleText(JsonNode chunk) {
        JsonNode parts = chunk.path("candidates").path(0).path("content").path("parts");
        if (!parts.isArray()) return "";
        StringBuilder sb = new StringBuilder();
        for (JsonNode p : parts) {
            if (p.path("thought").asBoolean(false)) continue;
            JsonNode t = p.get("text");
            if (t != null && t.isTextual()) sb.append(t.asText());
        }
        return sb.toString();
    }

    /** 응답 메타(마지막 값). 어떤 형태든 예외를 던지지 않는다. */
    static final class Meta {
        String model;
        String finishReason;
        String blockReason;
        Integer inputTokens;
        Integer outputTokens;
        Integer cachedTokens;
        Integer thoughtTokens;

        void observe(JsonNode root) {
            if (root == null || !root.isObject()) return;
            try {
                JsonNode mv = root.get("modelVersion");
                if (mv != null && mv.isTextual() && !mv.asText().isBlank()) model = clip(mv.asText(), 100);
                JsonNode fr = root.path("candidates").path(0).get("finishReason");
                if (fr != null && fr.isTextual()) finishReason = clip(fr.asText(), 40);
                JsonNode br = root.path("promptFeedback").get("blockReason");
                if (br != null && br.isTextual()) blockReason = clip(br.asText(), 30);
                JsonNode u = root.get("usageMetadata");
                if (u != null && u.isObject()) {
                    inputTokens = intOrNull(u.get("promptTokenCount"));
                    outputTokens = intOrNull(u.get("candidatesTokenCount"));
                    cachedTokens = intOrNull(u.get("cachedContentTokenCount"));
                    thoughtTokens = intOrNull(u.get("thoughtsTokenCount"));
                }
            } catch (RuntimeException ignored) {
                // 메타는 부가 정보
            }
        }

        /** 과금 기준 출력 토큰 = 보이는 출력 + 사고(문서: 응답 가격은 둘의 합). 다른 경로의 output_tokens와 뜻을 맞춘다. */
        Integer billedOutput() {
            if (outputTokens == null && thoughtTokens == null) return null;
            return (outputTokens == null ? 0 : outputTokens) + (thoughtTokens == null ? 0 : thoughtTokens);
        }

        private static Integer intOrNull(JsonNode n) {
            return n != null && n.canConvertToInt() ? n.intValue() : null;
        }

        private static String clip(String s, int max) {
            return s.length() > max ? s.substring(0, max) : s;
        }
    }

    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
    //  일반 호출 (핑·보조 호출)
    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━

    /** 비스트림 1회 — 재시도·쿨다운 없음(호출부가 정한다). 실패는 {@link GoogleApiException}. */
    public Completion generate(GoogleCall call, List<OpenAiMessage> messages) {
        return generate(call, messages, 120_000, false);
    }

    /** @param useCooldown true면 채팅과 같은 쿨다운을 읽고 쓴다(운영 호출 — 장애 중에 매번 시간 초과를 기다리지 않게) */
    public Completion generate(GoogleCall call, List<OpenAiMessage> messages, long timeoutMs, boolean useCooldown) {
        long start = System.currentTimeMillis();
        JsonNode root = generateRaw(call.model(), buildBody(call, messages), timeoutMs, useCooldown);
        try {
            Meta meta = new Meta();
            meta.observe(root);
            String text = visibleText(root);
            String problem = unusable(meta, text, false);
            if (problem != null) throw new GoogleApiException(200, problem, "못 쓰는 응답: " + problem);
            return new Completion(text, meta.finishReason, meta.model == null ? call.model() : meta.model, meta.inputTokens,
                meta.billedOutput(), meta.cachedTokens, meta.thoughtTokens, System.currentTimeMillis() - start);
        } catch (GoogleApiException e) {
            throw e;
        } catch (Exception e) {
            throw new GoogleApiException(200, FAIL_ERROR, "응답 해석 실패: " + e);
        }
    }

    /** 비스트림 1회, 요청 본문을 호출부가 만든다(도구 호출·스키마). 응답 JSON 전체를 돌려준다. */
    public JsonNode generateRaw(String model, Object body, long timeoutMs, boolean useCooldown) {
        requireOpen(model, useCooldown);
        HttpResponse<String> res;
        try {
            res = http.send(request(model, false, mapper.writeValueAsString(body), timeoutMs),
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            throw new GoogleApiException(null, FAIL_ERROR, "interrupted");
        } catch (java.net.http.HttpTimeoutException e) {
            if (useCooldown) modelCooldown(model, props.errorCooldownSec());
            throw new GoogleApiException(null, FAIL_TIMEOUT_FIRST, e.toString());
        } catch (Exception e) {
            if (useCooldown) modelCooldown(model, props.errorCooldownSec());
            throw new GoogleApiException(null, FAIL_NETWORK, e.toString());
        }
        if (res.statusCode() != 200) throw new GoogleApiException(res.statusCode(),
            classifyHttp(res.statusCode(), res.body(), model, useCooldown), errorMessage(res.body()));
        if (useCooldown) resetStreak(model);
        try {
            return shape(mapper.readTree(res.body()), model, useCooldown);
        } catch (GoogleApiException e) {
            throw e;
        } catch (Exception e) {
            throw new GoogleApiException(200, FAIL_ERROR, "응답 해석 실패: " + e);
        }
    }

    private void requireOpen(String model, boolean useCooldown) {
        if (!props.enabled()) throw new GoogleApiException(null, FAIL_SKIPPED, openRouter ? "OPENROUTER_API_KEY 없음" : "GOOGLE_AI_STUDIO_API_KEY 없음");
        if (!useCooldown) return;
        long now = System.currentTimeMillis();
        if (now < keySkipUntil.get()) throw new GoogleApiException(null, FAIL_KEY_COOLDOWN, "키 문제로 쉬는 중");
        AtomicLong until = modelSkipUntil.get(model);
        if (until != null && now < until.get()) throw new GoogleApiException(null, FAIL_COOLDOWN, "장애로 쉬는 중");
    }

    private void resetStreak(String model) {
        AtomicInteger streak = badRequestStreak.get(model);
        if (streak != null) streak.set(0);
    }

    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
    //  글 스트림 (작품 모드 — 채팅 계약 없음)
    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━

    /**
     * @param maxOutputTokens 사고를 포함한 한도 그대로(여유분을 더하지 않는다)
     * @param schema          JSON 스키마(null = 자유 글)
     * @param firstTextMs     연결 + 사고 + 첫 글자까지의 상한. 사고하는 동안에는 글자가 오지 않는다
     * @param idleMs          첫 글자 뒤 무응답 상한
     * @param totalMs         전체 상한
     */
    public record TextCall(String model, String thinking, int maxOutputTokens, Map<String, Object> schema,
                           long firstTextMs, long idleMs, long totalMs) {}

    static Map<String, Object> buildTextBody(TextCall call, List<String> system, List<OpenAiMessage> turns) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("systemInstruction", Map.of("parts", system.stream().map(s -> Map.of("text", s)).toList()));
        body.put("contents", turns.stream().map(t -> Map.of("role", "assistant".equals(t.role()) ? "model" : "user",
            "parts", List.of(Map.of("text", t.content())))).toList());
        Map<String, Object> gen = new LinkedHashMap<>();
        gen.put("maxOutputTokens", call.maxOutputTokens());
        if (call.schema() != null) {
            gen.put("responseMimeType", "application/json");
            gen.put("responseJsonSchema", call.schema());
        }
        gen.put("thinkingConfig", Map.of("thinkingLevel", call.thinking().toUpperCase(java.util.Locale.ROOT)));
        body.put("generationConfig", gen);
        body.put("safetySettings", SAFETY_OFF);
        return body;
    }

    /**
     * 글 스트림 1회 — 쿨다운을 읽지도 쓰지도 않는다(여기서 실패해도 채팅 경로가 꺼지지 않게). 실패는 {@link GoogleApiException}.
     * {@code onDelta}가 던진 예외는 그대로 나간다(공급자 실패로 바꾸지 않는다).
     */
    public Completion streamText(TextCall call, List<String> system, List<OpenAiMessage> turns, Consumer<String> onDelta) {
        requireOpen(call.model(), false);
        long start = System.currentTimeMillis();
        AtomicLong last = new AtomicLong(-1);
        AtomicBoolean timedOut = new AtomicBoolean(false);
        AtomicReference<InputStream> streamRef = new AtomicReference<>();
        CompletableFuture<HttpResponse<InputStream>> future;
        try {
            String json = mapper.writeValueAsString(buildTextBody(call, system, turns));
            future = http.sendAsync(request(call.model(), true, json, call.totalMs()), HttpResponse.BodyHandlers.ofInputStream());
        } catch (Exception e) {
            throw new GoogleApiException(null, FAIL_4XX, "요청 조립 실패: " + e.getClass().getSimpleName());
        }
        ScheduledFuture<?> guard = watchdog.scheduleAtFixedRate(() -> {
            long now = System.currentTimeMillis(), l = last.get();
            boolean over = now - start > call.totalMs() || (l < 0 ? now - start > call.firstTextMs() : now - l > call.idleMs());
            if (over && timedOut.compareAndSet(false, true)) {
                future.cancel(true);
                InputStream s = streamRef.get();
                if (s != null) try { s.close(); } catch (Exception ignored) { }
            }
        }, 250, 250, TimeUnit.MILLISECONDS);
        Meta meta = new Meta();
        StringBuilder all = new StringBuilder();
        try {
            HttpResponse<InputStream> res = future.join();
            streamRef.set(res.body());
            if (timedOut.get()) res.body().close();
            if (res.statusCode() != 200) {
                String err;
                try (InputStream b = res.body()) { err = new String(b.readAllBytes(), StandardCharsets.UTF_8); }
                throw new GoogleApiException(res.statusCode(), classifyHttp(res.statusCode(), err, call.model(), false), errorMessage(err));
            }
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(res.body(), StandardCharsets.UTF_8))) {
                for (String line; (line = reader.readLine()) != null; ) {
                    if (!line.startsWith("data:")) continue;
                    String data = line.substring(5).trim();
                    if (data.isEmpty() || "[DONE]".equals(data)) continue;
                    JsonNode chunk = shape(mapper.readTree(data), call.model(), false);
                    meta.observe(chunk);
                    String token = visibleText(chunk);
                    if (token.isEmpty()) continue;
                    last.set(System.currentTimeMillis());
                    all.append(token);
                    try {
                        onDelta.accept(token);
                    } catch (RuntimeException e) {
                        throw new CallbackException(e);
                    }
                }
            }
        } catch (CallbackException e) {
            throw e.original;
        } catch (GoogleApiException e) {
            throw e;
        } catch (Exception e) {
            if (timedOut.get()) throw new GoogleApiException(null, last.get() < 0 ? FAIL_TIMEOUT_FIRST : FAIL_TIMEOUT_IDLE, "시간 초과");
            throw new GoogleApiException(null, last.get() < 0 ? FAIL_NETWORK : FAIL_PARTIAL, String.valueOf(e.getCause() == null ? e : e.getCause()));
        } finally {
            guard.cancel(false);
        }
        if (timedOut.get()) throw new GoogleApiException(null, FAIL_TIMEOUT_IDLE, "시간 초과");
        String problem = unusable(meta, all.toString(), false);
        if (problem != null) throw new GoogleApiException(200, problem, "못 쓰는 응답: " + problem);
        return new Completion(all.toString(), meta.finishReason, meta.model == null ? call.model() : meta.model, meta.inputTokens,
            meta.billedOutput(), meta.cachedTokens, meta.thoughtTokens, System.currentTimeMillis() - start);
    }

    private static final class CallbackException extends RuntimeException {
        final RuntimeException original;

        CallbackException(RuntimeException original) {
            super(original);
            this.original = original;
        }
    }

    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
    //  오류 분류·쿨다운
    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━

    /**
     * HTTP 오류 → 실패 코드(+ 쿨다운). 키 문제(실측: 잘못된 키 = 400 + reason API_KEY_INVALID, 문서: 401·403)는 키 단위로 길게,
     * 429·5xx는 모델 단위로 짧게, 그 밖의 4xx(없는 모델 404·잘못된 파라미터 400)는 연속 3회면 그 모델을 길게 끈다.
     */
    String classifyHttp(int status, String body, String model, boolean useCooldown) {
        String reason = errorReason(body);
        boolean keyProblem = status == 401 || status == 403 || status == 402
            || (reason != null && reason.startsWith("API_KEY_"));
        log.warn("🔵 [GOOGLE-AI] HTTP {} | model={} | {}", status, model, clip(errorMessage(body), 200));
        if (keyProblem) {
            if (useCooldown) keySkipUntil.set(System.currentTimeMillis() + props.keyCooldownSec() * 1000);
            return FAIL_AUTH;
        }
        if (status == 429) {
            if (useCooldown) modelCooldown(model, props.errorCooldownSec());
            return FAIL_RATE;
        }
        if (status >= 500) {
            if (useCooldown) modelCooldown(model, props.errorCooldownSec());
            return FAIL_5XX;
        }
        if (useCooldown) {
            int n = badRequestStreak.computeIfAbsent(model, k -> new AtomicInteger()).incrementAndGet();
            if (n >= BAD_REQUEST_STREAK_LIMIT) {
                modelCooldown(model, props.keyCooldownSec());
                log.error("🔵 [GOOGLE-AI] 요청 오류 {}회 연속 — {}초 동안 이 모델을 건너뜀(설정 확인) | model={}", n,
                    props.keyCooldownSec(), model);
            }
        }
        return FAIL_4XX;
    }

    private void modelCooldown(String model, long seconds) {
        modelSkipUntil.computeIfAbsent(model, k -> new AtomicLong()).set(System.currentTimeMillis() + seconds * 1000);
    }

    /** 저장·되돌리기 때 바뀐 모델의 쿨다운을 지운다(잘못된 설정이 남긴 차단이 새 설정을 막지 않게). 키 차단도 같이 푼다. */
    public void resetCooldowns() {
        keySkipUntil.set(0);
        modelSkipUntil.clear();
        badRequestStreak.clear();
    }

    /** 어드민 상태용: 남은 차단 시간(ms). */
    public Map<String, Long> cooldownStatus() {
        long now = System.currentTimeMillis();
        Map<String, Long> m = new LinkedHashMap<>();
        if (keySkipUntil.get() > now) m.put("(key)", keySkipUntil.get() - now);
        modelSkipUntil.forEach((k, v) -> { if (v.get() > now) m.put(k, v.get() - now); });
        return m;
    }

    private String errorReason(String body) {
        try {
            for (JsonNode d : mapper.readTree(body).path("error").path("details")) {
                JsonNode r = d.get("reason");
                if (r != null && r.isTextual()) return r.asText();
            }
        } catch (Exception ignored) { }
        return null;
    }

    private String errorMessage(String body) {
        try {
            JsonNode e = mapper.readTree(body).path("error");
            if (e.isObject()) return e.path("status").asText("") + ": " + e.path("message").asText("");
        } catch (Exception ignored) { }
        return clip(String.valueOf(body), 300);
    }

    private static String clip(String s, int max) {
        return s.length() > max ? s.substring(0, max) : s;
    }
}
