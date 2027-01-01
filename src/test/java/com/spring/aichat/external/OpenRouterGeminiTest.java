package com.spring.aichat.external;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.spring.aichat.config.GoogleAiStudioProperties;
import com.spring.aichat.dto.openai.OpenAiMessage;
import com.spring.aichat.external.GoogleAiClient.GoogleApiException;
import com.spring.aichat.external.GoogleAiClient.GoogleCall;
import com.spring.aichat.external.GoogleAiClient.TextCall;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** [docs/74 §9] 같은 호출이 OpenRouter 형식으로 나가고, 돌아온 것이 직결과 같은 모양으로 읽히는지. */
class OpenRouterGeminiTest {

    private static final ObjectMapper OM = new ObjectMapper();
    private HttpServer server;
    private GoogleAiClient client;
    private volatile String reply, sent, path, auth;

    @BeforeEach
    void up() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", ex -> {
            path = ex.getRequestURI().toString();
            auth = ex.getRequestHeaders().getFirst("Authorization");
            sent = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            byte[] b = reply.getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, b.length);
            ex.getResponseBody().write(b);
            ex.close();
        });
        server.start();
        client = new GoogleAiClient(new GoogleAiStudioProperties("k", "http://127.0.0.1:" + server.getAddress().getPort(), null, null, null, null), OM, true);
    }

    @AfterEach
    void down() { server.stop(0); }

    @Test
    void textStream() throws Exception {
        reply = """
            : OPENROUTER PROCESSING

            data: {"model":"google/gemini-helium","choices":[{"delta":{"role":"assistant","content":"비가 "},"finish_reason":null}]}

            data: {"model":"google/gemini-helium","choices":[{"delta":{"content":"온다"},"finish_reason":"stop","native_finish_reason":"STOP"}]}

            data: {"model":"google/gemini-helium","choices":[],"usage":{"prompt_tokens":10,"completion_tokens":7,"prompt_tokens_details":{"cached_tokens":4},"completion_tokens_details":{"reasoning_tokens":5}}}

            data: [DONE]

            """;
        StringBuilder got = new StringBuilder();
        var c = client.streamText(new TextCall("gemini-helium", "low", 900, Map.of("type", "object"), 5000, 5000, 9000),
            List.of("규칙", "인물"), List.of(OpenAiMessage.user("안녕"), OpenAiMessage.assistant("응"), OpenAiMessage.user("비?")), got::append);
        assertThat(got.toString()).isEqualTo("비가 온다");
        assertThat(List.of(c.inputTokens(), c.outputTokens(), c.cachedTokens(), c.thoughtTokens())).containsExactly(10, 7, 4, 5);
        assertThat(path).isEqualTo("/chat/completions");
        assertThat(auth).isEqualTo("Bearer k");
        JsonNode b = OM.readTree(sent);
        assertThat(b.path("model").asText()).isEqualTo("google/gemini-helium");
        assertThat(b.path("max_tokens").asInt()).isEqualTo(900);
        assertThat(b.path("reasoning").path("effort").asText()).isEqualTo("low");
        assertThat(b.path("response_format").path("json_schema").path("schema").path("type").asText()).isEqualTo("object");
        assertThat(b.path("messages").findValuesAsText("role")).containsExactly("system", "user", "assistant", "user");
        assertThat(b.path("messages").path(0).path("content").size()).isEqualTo(2);
    }

    @Test
    void errorsInside200_andCutAndBlocked() {
        TextCall call = new TextCall("gemini-helium", "low", 900, null, 5000, 5000, 9000);
        List<OpenAiMessage> u = List.of(OpenAiMessage.user("u"));
        reply = "data: {\"error\":{\"code\":429,\"message\":\"slow\"},\"choices\":[{\"delta\":{\"content\":\"\"},\"finish_reason\":\"error\"}]}\n\n";
        assertThatThrownBy(() -> client.streamText(call, List.of("s"), u, d -> { }))
            .isInstanceOfSatisfying(GoogleApiException.class, e -> assertThat(e.kind()).isEqualTo(GoogleAiClient.FAIL_RATE));
        reply = "data: {\"choices\":[{\"delta\":{\"content\":\"a\"},\"finish_reason\":\"length\"}]}\n\n";
        assertThatThrownBy(() -> client.streamText(call, List.of("s"), u, d -> { }))
            .isInstanceOfSatisfying(GoogleApiException.class, e -> assertThat(e.kind()).isEqualTo(GoogleAiClient.FAIL_MAX_TOKENS));
        reply = "{\"choices\":[{\"message\":{\"content\":null},\"finish_reason\":\"content_filter\",\"native_finish_reason\":\"PROHIBITED_CONTENT\"}]}";
        assertThatThrownBy(() -> client.generate(new GoogleCall("gemini-helium", "low", 100, true), u))
            .isInstanceOfSatisfying(GoogleApiException.class, e -> assertThat(e.kind()).isEqualTo("blocked:PROHIBITED_CONTENT"));
    }

    /** 도구를 부른 다음 턴에 원래 id와 사고 서명이 그대로 돌아가야 한다. */
    @Test
    void toolCallKeepsSignature() throws Exception {
        JsonNode g = OpenRouterGemini.response(OM.readTree("""
            {"choices":[{"finish_reason":"tool_calls","message":{"content":"","tool_calls":[{"id":"tool_0_find","type":"function",
            "function":{"name":"find","arguments":"{\\"q\\":\\"비\\"}"}}],"reasoning_details":[{"type":"reasoning.encrypted","data":"SIG","id":"tool_0_find"}]}}]}"""));
        JsonNode part = g.path("candidates").path(0).path("content").path("parts").path(0);
        assertThat(part.path("functionCall").path("args").path("q").asText()).isEqualTo("비");
        var body = OM.createObjectNode();
        var contents = body.putArray("contents");
        var call = contents.addObject().put("role", "model").putArray("parts").addObject();
        call.putObject("functionCall").put("id", "toolu_g_1").put("name", "find").putObject("args").put("q", "비");
        call.put("thoughtSignature", part.path("thoughtSignature").asText());
        contents.addObject().put("role", "user").putArray("parts").addObject().putObject("functionResponse")
            .put("id", "toolu_g_1").put("name", "find").putObject("response").put("result", "있음");
        JsonNode m = OpenRouterGemini.request("gemini-helium", body, false).path("messages");
        assertThat(m.path(0).path("tool_calls").path(0).path("id").asText()).isEqualTo("tool_0_find");
        assertThat(m.path(0).path("reasoning_details").path(0).path("data").asText()).isEqualTo("SIG");
        assertThat(m.path(1).path("tool_call_id").asText()).isEqualTo("tool_0_find");
        assertThat(m.path(1).path("content").asText()).isEqualTo("있음");
    }
}
