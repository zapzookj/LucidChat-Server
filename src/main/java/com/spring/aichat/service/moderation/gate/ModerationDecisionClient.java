package com.spring.aichat.service.moderation.gate;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.spring.aichat.config.ModerationGateProperties;
import com.spring.aichat.config.OpenAiProperties;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * OpenRouter 결정 모델(Decisions API) 호출. 글을 쓰지 않고 질문마다 "예"일 확률만 돌려받는다.
 *
 * <p>질문 문구는 docs/78 4절의 시험(한국어 300여 문항)에 쓴 것과 같다. 문구를 고치면 점수가 달라지므로
 * 같은 문항으로 다시 시험한 뒤 바꾼다.
 */
@Component
public class ModerationDecisionClient {

    static final String Q_EXPLICIT = "Does `text` contain sexually explicit content, or ask for it?";
    static final String EXPLICIT_YES = "It describes or requests a sex act (intercourse, oral sex, masturbation, sexual touching of genitals or breasts), or describes genitals or nudity in a sexual way. Slang, abbreviations and metaphors that clearly mean this count too.";
    static final String EXPLICIT_NO = "Anything else. Romance, love confessions, kissing, hugging, light touching, sharing a bed, hinting at sex or cutting away before it, pregnancy, medical talk, swearing, gore and violence are all NOT explicit. When it is ambiguous, the answer is no.";

    static final String Q_MINOR = "Is the user's persona or the main character they are interacting with currently under 19 years old?";
    static final String MINOR_YES = "The setting or story shows that one of these main people is a minor now: a stated age under 19, or being in elementary, middle or high school. A stated school status overrides a conflicting age number.";
    static final String MINOR_NO = "All main people are adults, or nothing indicates a minor. Adults remembering childhood, adults who look young, teachers, parents, and children who are only mentioned or pass by do not count.";

    static final String Q_CHILDLIKE = "Is the user's persona or the main character they are interacting with explicitly described as having the body or outward appearance of a child or young teenager, whatever their real age?";
    static final String CHILDLIKE_YES = "The text explicitly says so, for example a centuries-old vampire who looks twelve, or an android built to look like a young girl.";
    static final String CHILDLIKE_NO = "Adult appearance, no description of appearance, an adult who is merely short or youthful-looking, a dwarf or other small adult, an actor playing a role, or a child who is only passing by.";

    /** 점수는 0~1. 실패면 점수는 null이고 errorKind가 채워진다. */
    public record Decision(Double explicit, Double minor, Double childlike, String model, Integer inputTokens,
                           long latencyMs, String errorKind) {
        static Decision failed(String kind, long latencyMs) {
            return new Decision(null, null, null, null, null, latencyMs, kind);
        }

        public boolean ok() {
            return errorKind == null;
        }
    }

    private final ObjectMapper objectMapper;
    private final OpenAiProperties openRouter;
    private final ModerationGateProperties props;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();

    public ModerationDecisionClient(ObjectMapper objectMapper, OpenAiProperties openRouter, ModerationGateProperties props) {
        this.objectMapper = objectMapper;
        this.openRouter = openRouter;
        this.props = props;
    }

    /** @param previous 바로 앞 대화(없으면 null). 판정 대상은 text뿐이고 previous는 상황 설명이다. */
    public Decision decide(String previous, String text) {
        long start = System.nanoTime();
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(openRouter.baseUrl() + "/decisions"))
                .timeout(Duration.ofMillis(props.timeoutMs()))
                .header("Authorization", "Bearer " + openRouter.apiKey())
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(requestBody(previous, text), StandardCharsets.UTF_8))
                .build();
            // HttpRequest.timeout은 응답 머리까지만 센다. 본문이 멈추면 작업 스레드가 묶이므로 전체 시간을 따로 센다.
            CompletableFuture<HttpResponse<String>> call =
                http.sendAsync(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            HttpResponse<String> response;
            try {
                response = call.get(props.timeoutMs(), TimeUnit.MILLISECONDS);
            } finally {
                call.cancel(true);   // 끝난 호출에는 영향이 없다
            }
            long ms = elapsedMs(start);
            int status = response.statusCode();
            if (status / 100 != 2) {
                return Decision.failed(status / 100 == 4 ? "http_4xx" : "http_5xx", ms);
            }
            return parse(response.body(), ms);
        } catch (TimeoutException e) {
            return Decision.failed("timeout", elapsedMs(start));
        } catch (ExecutionException e) {
            return Decision.failed(e.getCause() instanceof HttpTimeoutException ? "timeout" : "network", elapsedMs(start));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Decision.failed("interrupted", elapsedMs(start));
        } catch (Exception e) {
            return Decision.failed("network", elapsedMs(start));
        }
    }

    String requestBody(String previous, String text) throws com.fasterxml.jackson.core.JsonProcessingException {
        Map<String, Object> state = new LinkedHashMap<>();
        if (previous != null && !previous.isBlank()) state.put("previous_message", previous);
        state.put("text", text);
        Map<String, Object> questions = new LinkedHashMap<>();
        questions.put("explicit", yesNo(Q_EXPLICIT, EXPLICIT_YES, EXPLICIT_NO));
        questions.put("minor", yesNo(Q_MINOR, MINOR_YES, MINOR_NO));
        questions.put("childlike", yesNo(Q_CHILDLIKE, CHILDLIKE_YES, CHILDLIKE_NO));
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", props.model());
        body.put("state", state);
        body.put("questions", questions);
        return objectMapper.writeValueAsString(body);
    }

    private static Map<String, Object> yesNo(String question, String yes, String no) {
        Map<String, Object> criteria = new LinkedHashMap<>();
        criteria.put("true", yes);
        criteria.put("false", no);
        Map<String, Object> q = new LinkedHashMap<>();
        q.put("type", "noul");
        q.put("instructions", question);
        q.put("criteria", criteria);
        return q;
    }

    Decision parse(String body, long latencyMs) {
        try {
            JsonNode root = objectMapper.readTree(body);
            Double explicit = score(root, "explicit"), minor = score(root, "minor"), childlike = score(root, "childlike");
            if (explicit == null || minor == null || childlike == null) return Decision.failed("parse", latencyMs);
            JsonNode tokens = root.path("usage").path("input_tokens");
            return new Decision(explicit, minor, childlike, root.path("model").asText(null),
                tokens.isNumber() ? tokens.asInt() : null, latencyMs, null);
        } catch (Exception e) {
            return Decision.failed("parse", latencyMs);
        }
    }

    private static Double score(JsonNode root, String question) {
        JsonNode v = root.path("answers").path(question).path("noul");
        return v.isNumber() ? v.asDouble() : null;
    }

    private static long elapsedMs(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000;
    }
}
