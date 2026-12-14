package com.spring.aichat.external;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.spring.aichat.config.GoogleAiStudioProperties;
import com.spring.aichat.dto.openai.OpenAiMessage;
import com.spring.aichat.external.GoogleAiClient.GoogleCall;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * [LLM 라우팅 · docs/74 §7] 실서버 호출 — 평소엔 건너뛴다. 실행: {@code GOOGLE_AI_LIVE_TEST=1} + 키({@code GOOGLE_AI_STUDIO_API_KEY}
 * 또는 개발기의 {@code GEMINI_API_KEY}). 모델은 {@code GOOGLE_AI_LIVE_MODELS}(쉼표 구분, 기본 gemini-3-flash-preview).
 */
class GoogleAiClientLiveTest {

    @Test
    void realStreamAndGenerate() {
        Assumptions.assumeTrue("1".equals(System.getenv("GOOGLE_AI_LIVE_TEST")));
        String key = System.getenv("GOOGLE_AI_STUDIO_API_KEY");
        if (key == null || key.isBlank()) key = System.getenv("GEMINI_API_KEY");
        Assumptions.assumeTrue(key != null && !key.isBlank());
        String models = System.getenv("GOOGLE_AI_LIVE_MODELS");
        GoogleAiClient client = new GoogleAiClient(new GoogleAiStudioProperties(key, null, null, null, null, null), new ObjectMapper());
        List<OpenAiMessage> messages = List.of(
            OpenAiMessage.system("너는 캐릭터 '유나'다. 한국어로 답한다."),
            OpenAiMessage.user("안녕, 오늘 뭐 했어?"),
            OpenAiMessage.assistant("{\"reasoning\":\"인사\",\"scenes\":[{\"dialogue\":\"그냥 책 읽었어.\"}]}"),
            OpenAiMessage.system("(나레이션) 창밖에 비가 내리기 시작한다."),
            OpenAiMessage.user("비 오네. 우산 있어?"),
            OpenAiMessage.system("출력은 JSON 객체 하나: {\"reasoning\": string, \"event_status\": \"NONE\", \"scenes\": [{\"dialogue\": string}]} — scenes 1~2개."));
        for (String model : (models == null || models.isBlank() ? "gemini-3-flash-preview" : models).split(",")) {
            List<String> first = new ArrayList<>();
            GoogleAiClient.Attempt a = client.tryStream(new GoogleCall(model.trim(), "low", 2048, true), messages, first::add, null);
            System.out.println("[LIVE] stream " + model + " → ok=" + a.succeeded() + " reason=" + a.failureReason()
                + (a.succeeded() ? " ttft=" + a.result().ttft() + "ms ttfs=" + a.result().ttfs() + "ms in=" + a.result().inputTokens()
                + " out=" + a.result().outputTokens() + " stop=" + a.result().stopReason() + " model=" + a.result().responseModel()
                + " text=" + a.result().fullResponse().replace("\n", " ") : ""));
            assertThat(a.succeeded()).as(model + ": " + a.failureReason()).isTrue();
            assertThat(first).hasSize(1);
            GoogleAiClient.Completion c = client.generate(new GoogleCall(model.trim(), "low", 2048, true), messages);
            System.out.println("[LIVE] generate " + model + " → " + c.latencyMs() + "ms in=" + c.inputTokens() + " out=" + c.outputTokens()
                + " thought=" + c.thoughtTokens());
            assertThat(c.text()).contains("scenes");
        }
    }
}
