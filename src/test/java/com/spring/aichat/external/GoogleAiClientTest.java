package com.spring.aichat.external;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.spring.aichat.config.GoogleAiStudioProperties;
import com.spring.aichat.dto.openai.OpenAiMessage;
import com.spring.aichat.external.GoogleAiClient.GoogleCall;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * [LLM 라우팅 · docs/74 §3] Google AI Studio 직결 클라이언트. 로컬 서버의 응답 본문은 <b>2026-12-15 실서버 캡처</b>다
 * (src/test/resources/google-ai — 스트림·일반 응답, 오류 본문은 아래 상수. 키는 들어 있지 않다).
 */
class GoogleAiClientTest {

    static final ObjectMapper MAPPER = new ObjectMapper();
    /** 실측: 잘못된 키 = HTTP 400(401 아님). */
    static final String INVALID_KEY = "{\"error\":{\"code\":400,\"message\":\"API key not valid. Please pass a valid API key.\","
        + "\"status\":\"INVALID_ARGUMENT\",\"details\":[{\"@type\":\"type.googleapis.com/google.rpc.ErrorInfo\","
        + "\"reason\":\"API_KEY_INVALID\",\"domain\":\"googleapis.com\"}]}}";
    /** 실측: 패널티 필드를 보냈을 때. */
    static final String PENALTY_400 = "{\"error\":{\"code\":400,\"message\":\"Penalty is not enabled for this model\",\"status\":\"INVALID_ARGUMENT\"}}";
    static final String NOT_FOUND = "{\"error\":{\"code\":404,\"message\":\"models/gemini-no-such is not found for API version v1beta\",\"status\":\"NOT_FOUND\"}}";

    static final List<OpenAiMessage> MESSAGES = List.of(
        OpenAiMessage.systemCached("STATIC", Map.of("type", "ephemeral")),
        OpenAiMessage.user("안녕"),
        OpenAiMessage.assistant("{\"scenes\":[]}"),
        OpenAiMessage.system("나레이션"),
        OpenAiMessage.user("오늘 날씨"),
        OpenAiMessage.system("OUTPUT"));

    HttpServer server;
    volatile int status = 200;
    volatile String body = "";
    final List<String> paths = new ArrayList<>();
    final List<String> keys = new ArrayList<>();
    final List<String> bodies = new ArrayList<>();
    GoogleAiClient client;

    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", ex -> {
            paths.add(ex.getRequestURI().toString());
            keys.add(ex.getRequestHeaders().getFirst("x-goog-api-key"));
            bodies.add(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] out = body.getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "text/event-stream");
            ex.sendResponseHeaders(status, out.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(out);
            }
        });
        server.start();
        client = new GoogleAiClient(new GoogleAiStudioProperties("k-test", "http://127.0.0.1:" + server.getAddress().getPort(),
            2000L, 2000L, 600L, 30L), MAPPER);
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    static String resource(String name) throws Exception {
        try (var in = GoogleAiClientTest.class.getResourceAsStream("/google-ai/" + name)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test
    void buildBody_followsMeasuredContract() throws Exception {
        JsonNode b = MAPPER.valueToTree(GoogleAiClient.buildBody(new GoogleCall("gemini-3-flash-preview", null, 6144, true), MESSAGES));
        // 앞·뒤 system → systemInstruction, 중간 system → 표식 붙은 user 턴(뒤 user와 병합), assistant → model
        assertThat(b.at("/systemInstruction/parts/0/text").asText()).isEqualTo("STATIC");
        assertThat(b.at("/systemInstruction/parts/1/text").asText()).isEqualTo("OUTPUT");
        assertThat(b.get("contents")).hasSize(3);
        assertThat(b.at("/contents/0/role").asText()).isEqualTo("user");
        assertThat(b.at("/contents/1/role").asText()).isEqualTo("model");
        assertThat(b.at("/contents/2/role").asText()).isEqualTo("user");
        assertThat(b.at("/contents/2/parts/0/text").asText()).contains("<system_note>").contains("나레이션").endsWith("오늘 날씨");
        JsonNode gen = b.get("generationConfig");
        assertThat(gen.get("maxOutputTokens").asInt()).isEqualTo(6144 + 4096);
        assertThat(gen.get("responseMimeType").asText()).isEqualTo("application/json");
        assertThat(gen.at("/thinkingConfig/thinkingLevel").asText()).isEqualTo("LOW");   // 사고 수준 항상 명시
        // 실측 400·문서 권고: 패널티·온도는 보내지 않는다
        assertThat(gen.has("temperature")).isFalse();
        assertThat(gen.has("frequencyPenalty")).isFalse();
        assertThat(gen.has("presencePenalty")).isFalse();
        assertThat(b.get("safetySettings")).hasSize(4);
        assertThat(b.at("/safetySettings/2/threshold").asText()).isEqualTo("OFF");
        // JSON 모드 끔
        assertThat(MAPPER.valueToTree(GoogleAiClient.buildBody(new GoogleCall("m", "high", 10, false), MESSAGES))
            .at("/generationConfig").has("responseMimeType")).isFalse();
    }

    @Test
    void stream_realCapture_parsesTextUsageAndCallbacks() throws Exception {
        body = resource("stream-gemini-3-flash-preview.sse");
        List<String> first = new ArrayList<>();
        GoogleAiClient.Attempt a = client.tryStream(new GoogleCall("gemini-3-flash-preview", "low", 1024, true), MESSAGES,
            first::add, null);
        assertThat(a.succeeded()).isTrue();
        assertThat(paths).containsExactly("/models/gemini-3-flash-preview:streamGenerateContent?alt=sse");
        assertThat(keys).containsExactly("k-test");   // 키는 헤더로만 — URL에 없다
        JsonNode parsed = MAPPER.readTree(a.result().fullResponse());
        assertThat(parsed.path("scenes").isArray()).isTrue();
        assertThat(first).hasSize(1);
        assertThat(a.firstSceneEmitted()).isTrue();
        assertThat(a.result().stopReason()).isEqualTo("STOP");
        assertThat(a.result().responseModel()).isEqualTo("gemini-3-flash-preview");
        assertThat(a.result().inputTokens()).isEqualTo(76);
        assertThat(a.result().outputTokens()).isEqualTo(72 + 221);   // 보이는 출력 + 사고(과금 기준)
    }

    @Test
    void generate_realCapture() throws Exception {
        body = resource("generate-gemini-3.8-flash.json");
        GoogleAiClient.Completion c = client.generate(new GoogleCall("gemini-3.8-flash", "low", 1024, true), MESSAGES);
        assertThat(paths).containsExactly("/models/gemini-3.8-flash:generateContent");
        assertThat(MAPPER.readTree(c.text()).path("scenes").isArray()).isTrue();
        assertThat(c.finishReason()).isEqualTo("STOP");
        assertThat(c.inputTokens()).isEqualTo(76);
    }

    @Test
    void invalidKey_is400_classifiedAsAuth_andKeyCooldownSkipsNextCall() {
        status = 400;
        body = INVALID_KEY;
        GoogleAiClient.Attempt a = client.tryStream(new GoogleCall("gemini-3-flash-preview", null, 10, true), MESSAGES, null, null);
        assertThat(a.failureReason()).isEqualTo(GoogleAiClient.FAIL_AUTH);
        GoogleAiClient.Attempt b = client.tryStream(new GoogleCall("gemini-3.8-flash", null, 10, true), MESSAGES, null, null);
        assertThat(b.failureReason()).isEqualTo(GoogleAiClient.FAIL_KEY_COOLDOWN);
        assertThat(paths).hasSize(1);   // 두 번째는 호출하지 않았다
        client.resetCooldowns();
        // 시험 호출(useCooldown=false)은 쿨다운을 쓰지도 읽지도 않는다
        client.tryStream(new GoogleCall("gemini-3-flash-preview", null, 10, true), MESSAGES, null, null, false, false);
        status = 200;
        body = "data: {\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"{\\\"scenes\\\":[]}\"}]},\"finishReason\":\"STOP\"}]}\n\n";
        assertThat(client.tryStream(new GoogleCall("gemini-3-flash-preview", null, 10, true), MESSAGES, null, null).succeeded()).isTrue();
    }

    @Test
    void badRequestAndNotFound_are4xx_threeInARowCoolsModelDown() {
        status = 404;
        body = NOT_FOUND;
        GoogleCall call = new GoogleCall("gemini-no-such", null, 10, true);
        for (int i = 0; i < 3; i++)
            assertThat(client.tryStream(call, MESSAGES, null, null).failureReason()).isEqualTo(GoogleAiClient.FAIL_4XX);
        assertThat(client.tryStream(call, MESSAGES, null, null).failureReason()).isEqualTo(GoogleAiClient.FAIL_COOLDOWN);
        status = 400;
        body = PENALTY_400;
        assertThat(client.tryStream(new GoogleCall("other", null, 10, true), MESSAGES, null, null).failureReason())
            .isEqualTo(GoogleAiClient.FAIL_4XX);
        assertThatThrownBy(() -> client.generate(new GoogleCall("other", null, 10, true), MESSAGES))
            .isInstanceOf(GoogleAiClient.GoogleApiException.class);
    }

    @Test
    void unusableResponses_fallThrough() {
        // [확인필요: 실응답 미관측] 차단·잘림 본문은 문서 스키마 기준의 합성이다
        body = "data: {\"promptFeedback\":{\"blockReason\":\"PROHIBITED_CONTENT\"}}\n\n";
        assertThat(client.tryStream(new GoogleCall("m1", null, 10, true), MESSAGES, null, null).failureReason())
            .isEqualTo("blocked:PROHIBITED_CONTENT");
        body = "data: {\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"{\\\"scenes\\\":[\"}]},\"finishReason\":\"MAX_TOKENS\"}]}\n\n";
        assertThat(client.tryStream(new GoogleCall("m2", null, 10, true), MESSAGES, null, null).failureReason())
            .isEqualTo(GoogleAiClient.FAIL_MAX_TOKENS);
        body = "data: {\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"산문 응답\"}]},\"finishReason\":\"STOP\"}]}\n\n";
        assertThat(client.tryStream(new GoogleCall("m3", null, 10, true), MESSAGES, null, null).failureReason())
            .isEqualTo(GoogleAiClient.FAIL_NON_JSON);
        body = "data: {\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"{\\\"scenes\\\":[]}\"}]}}]}\n\n";   // finishReason 없이 끝남
        assertThat(client.tryStream(new GoogleCall("m4", null, 10, true), MESSAGES, null, null).failureReason())
            .isEqualTo(GoogleAiClient.FAIL_PARTIAL);
    }

    @Test
    void disabledWithoutKey() {
        GoogleAiClient off = new GoogleAiClient(new GoogleAiStudioProperties("", null, null, null, null, null), MAPPER);
        assertThat(off.enabled()).isFalse();
        assertThat(off.tryStream(new GoogleCall("m", null, 10, true), MESSAGES, null, null).skipped()).isTrue();
    }
}
