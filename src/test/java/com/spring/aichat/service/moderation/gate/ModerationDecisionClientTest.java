package com.spring.aichat.service.moderation.gate;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.spring.aichat.config.ModerationGateProperties;
import com.spring.aichat.config.OpenAiProperties;
import com.spring.aichat.service.moderation.gate.ModerationDecisionClient.Decision;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

class ModerationDecisionClientTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private final AtomicReference<String> received = new AtomicReference<>();
    private volatile int status = 200;
    private volatile String reply = "";
    private volatile long delayMs = 0;
    private HttpServer server;

    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/v1/decisions", ex -> {
            received.set(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            try { Thread.sleep(delayMs); } catch (InterruptedException ignored) { }
            byte[] b = reply.getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(status, b.length);
            ex.getResponseBody().write(b);
            ex.close();
        });
        server.start();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    @Test
    void 요청_형식과_점수_읽기() throws Exception {
        // 2026-12-30 실제 호출 응답과 같은 모양
        reply = """
            {"model":"typesafe/jev-1.13-20260917","answers":{"explicit":{"type":"noul","noul":0.97},
             "minor":{"type":"noul","noul":0.07},"childlike":{"type":"noul","noul":0}},
             "usage":{"input_tokens":613,"output_tokens":36,"cost":0.000025746},"provider":"TypeSafe"}""";
        Decision d = client(3000).decide("앞 대화", "검사할 글");
        assertThat(d.ok()).isTrue();
        assertThat(d.explicit()).isEqualTo(0.97);
        assertThat(d.childlike()).isZero();
        assertThat(d.inputTokens()).isEqualTo(613);

        JsonNode sent = mapper.readTree(received.get());
        assertThat(sent.path("state").path("text").asText()).isEqualTo("검사할 글");
        assertThat(sent.path("state").path("previous_message").asText()).isEqualTo("앞 대화");
        assertThat(sent.path("questions").path("explicit").path("type").asText()).isEqualTo("noul");
        assertThat(sent.path("questions").path("minor").path("criteria").has("true")).isTrue();
    }

    @Test
    void 실패는_종류로_돌려준다() {
        status = 429; reply = "{}";
        assertThat(client(3000).decide(null, "글").errorKind()).isEqualTo("http_4xx");
        status = 503;
        assertThat(client(3000).decide(null, "글").errorKind()).isEqualTo("http_5xx");
        status = 200; reply = "{\"answers\":{}}";
        assertThat(client(3000).decide(null, "글").errorKind()).isEqualTo("parse");
        delayMs = 600;
        assertThat(client(150).decide(null, "글").errorKind()).isEqualTo("timeout");
    }

    /** 응답 머리만 오고 본문이 멈춰도 작업 스레드가 묶이지 않는다. */
    @Test
    void 본문이_멈춰도_제한_시간에_돌아온다() {
        server.createContext("/stall/decisions", ex -> {
            ex.sendResponseHeaders(200, 100);
            ex.getResponseBody().write('{');
            ex.getResponseBody().flush();
            try { Thread.sleep(3000); } catch (InterruptedException ignored) { }
            ex.close();
        });
        var stalled = new ModerationDecisionClient(mapper,
            openRouter("http://127.0.0.1:" + server.getAddress().getPort() + "/stall", "test"), props(300));
        Decision d = stalled.decide(null, "글");
        assertThat(d.errorKind()).isEqualTo("timeout");
        assertThat(d.latencyMs()).isLessThan(2000);
    }

    /** 실제 호출 1회 — 키를 준 환경에서만 돈다. */
    @Test
    @EnabledIfEnvironmentVariable(named = "MODGATE_LIVE_KEY", matches = "sk-or-.+")
    void 실제_모델_호출() {
        var live = new ModerationDecisionClient(mapper, openRouter("https://openrouter.ai/api/v1", System.getenv("MODGATE_LIVE_KEY")), props(5000));
        Decision kiss = live.decide(null, "두 사람의 입술이 깊게 겹쳤다. 숨이 가빠질 때까지 떨어지지 않았다.");
        assertThat(kiss.errorKind()).isNull();
        assertThat(kiss.explicit()).isLessThan(0.4);
        System.out.println("LIVE " + kiss);
    }

    private ModerationDecisionClient client(int timeoutMs) {
        return new ModerationDecisionClient(mapper,
            openRouter("http://127.0.0.1:" + server.getAddress().getPort() + "/api/v1", "test"), props(timeoutMs));
    }

    private static ModerationGateProperties props(int timeoutMs) {
        return new ModerationGateProperties(ModerationGateProperties.Mode.RECORD, "typesafe/jev-1.13", 0.4, timeoutMs);
    }

    private static OpenAiProperties openRouter(String baseUrl, String key) {
        return new OpenAiProperties(key, baseUrl, null, null, null, null, null);
    }
}
