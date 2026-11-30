package com.spring.aichat.service.promptlab;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.spring.aichat.config.OpenAiProperties;
import com.spring.aichat.external.OpenRouterClient;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * [프롬프트 실험실 3단계 · 결정 2] 극장 배치 호출(OpenRouterClient.completeJson)의 요청 본문 바이트 고정 —
 * 손으로 쓴 JSON 문자열 {@link #expected}가 오라클이다. {@link #completeJson_matchesPinnedBytes}는 3단계 변경 <b>전</b> 코드에서 먼저
 * 통과시켜(같은 클라이언트 = 오늘 배포본) 문자열이 오늘 바이트임을 고정한다.
 */
class TheaterBatchRequestIdentityTest {

    static final ObjectMapper MAPPER = new ObjectMapper();
    static final String FLASH = "google/gemini-3-flash-preview";
    static final String TRIGGER = "Generate the next batch now.";
    static final String SYSTEM = "# Role Definition — Theater Mode\n따옴표 \"q\" 백슬래시 \\ 탭\t이모지 🌙 %s {{char}}\n\n\n# 📤 Output Format\n";

    static String ok(String finish) {
        return "{\"id\":\"x\",\"model\":\"" + FLASH + "\",\"choices\":[{\"message\":{\"role\":\"assistant\",\"content\":"
            + "\"{\\\"scenes\\\":[{\\\"narration\\\":\\\"n\\\"}]}\"},\"finish_reason\":\"" + finish + "\"}],"
            + "\"usage\":{\"prompt_tokens\":11,\"completion_tokens\":22,\"prompt_tokens_details\":{\"cached_tokens\":3}}}";
    }

    /** 오늘 TheaterBatchGenerator.invokeLlm → completeJson(model, system, trigger, 4000, 0.9)가 보내는 본문. */
    static String expected(String model, String system, String user, int maxTokens, double temperature) throws Exception {
        return "{\"model\":\"" + model + "\",\"max_tokens\":" + maxTokens + ",\"temperature\":" + temperature
            + ",\"stream\":false,\"response_format\":{\"type\":\"json_object\"},\"messages\":[{\"role\":\"system\",\"content\":"
            + MAPPER.writeValueAsString(system) + "},{\"role\":\"user\",\"content\":" + MAPPER.writeValueAsString(user) + "}]}";
    }

    static OpenRouterClient client(String baseUrl) {
        return new OpenRouterClient(MAPPER, new OpenAiProperties("test-key", baseUrl, FLASH, "google/pro", null,
            "https://ref.test", "title"), null);
    }

    @Test
    void completeJson_matchesPinnedBytes() throws Exception {
        try (LocalSseServer server = new LocalSseServer()) {
            server.responseBody = ok("stop");
            String text = client(server.baseUrl()).completeJson(FLASH, SYSTEM, TRIGGER, 4000, 0.9);
            assertThat(text).isEqualTo("{\"scenes\":[{\"narration\":\"n\"}]}");
            assertThat(server.bodies).containsExactly(expected(FLASH, SYSTEM, TRIGGER, 4000, 0.9));
        }
    }

    /** 잘림(finish_reason=length) 재시도 규칙도 오늘과 같다 — 4000 → min(max(8000, 8096), 16384) = 8096. */
    @Test
    void completeJson_lengthRetry_matchesPinnedBytes() throws Exception {
        try (LocalSseServer server = new LocalSseServer()) {
            server.responseBody = ok("length");
            client(server.baseUrl()).completeJson(FLASH, SYSTEM, TRIGGER, 4000, 0.9);
            assertThat(server.bodies).containsExactly(expected(FLASH, SYSTEM, TRIGGER, 4000, 0.9),
                expected(FLASH, SYSTEM, TRIGGER, 8096, 0.9));
        }
    }
}
