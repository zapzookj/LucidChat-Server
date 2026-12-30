package com.spring.aichat.external;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.spring.aichat.config.GoogleFirstProperties;
import com.spring.aichat.external.GoogleAiClient.Completion;
import com.spring.aichat.external.GoogleAiClient.GoogleApiException;
import com.spring.aichat.external.OpenRouterClient.JsonCompletion;
import com.spring.aichat.service.llmroute.GoogleFirst;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** [docs/74 §8] 무거운 JSON 작업: Neon 먼저, 못 쓰면 원래 OpenRouter 호출 그대로. 시크릿과 꺼짐은 원래 호출만. */
class HeavyJsonClientTest {

    final OpenRouterClient or = mock(OpenRouterClient.class);
    final GoogleAiClient google = mock(GoogleAiClient.class);

    HeavyJsonClient client(boolean on) {
        when(google.enabled()).thenReturn(true);
        return new HeavyJsonClient(or, new GoogleFirst(new GoogleFirstProperties(on, on, null, null, null, null, null, null), google, true), new ObjectMapper());
    }

    @BeforeEach
    void original() {
        when(or.completeJsonDetailed("m", "s", "u", 4000, 0.9))
            .thenReturn(new JsonCompletion("{\"from\":\"or\"}", "stop", "x/y", 1, 1, 0, false, 4000, 1, "openrouter"));
    }

    void answers(String text) {
        when(google.generate(any(), any(), anyLong(), anyBoolean())).thenReturn(new Completion(text, "STOP", "gemini-4-neon", 1, 2, 0, 1, 5));
    }

    @Test
    void neonFirst() {
        answers("{\"from\":\"google\"}");
        JsonCompletion c = client(true).completeJsonDetailed("m", "s", "u", 4000, 0.9, false, null);
        assertThat(c.content()).contains("google");
        assertThat(c.provider()).isEqualTo("google");
        verify(google).generate(argThat(k -> k.model().equals("gemini-4-neon") && k.json()), any(), eq(60_000L), eq(true));
        verifyNoInteractions(or);
    }

    @Test
    void fallsBackOnErrorAndOnNonJson() {
        when(google.generate(any(), any(), anyLong(), anyBoolean())).thenThrow(new GoogleApiException(429, "rate_limit", ""));
        assertThat(client(true).completeJson("m", "s", "u", 4000, 0.9)).contains("or");
        reset(google);
        answers("미안하지만 쓸 수 없어요");
        assertThat(client(true).completeJson("m", "s", "u", 4000, 0.9)).contains("or");
    }

    /** 형식은 맞는데 알맹이가 빈 응답(장면 0개)도 원래 경로로 간다. */
    @Test
    void fallsBackWhenListIsEmpty() {
        answers("{\"scenes\":[]}");
        assertThat(client(true).completeJsonDetailed("m", "s", "u", 4000, 0.9, false, "scenes").provider()).isEqualTo("openrouter");
        answers("{\"scenes\":[{}]}");
        assertThat(client(true).completeJsonDetailed("m", "s", "u", 4000, 0.9, false, "scenes").provider()).isEqualTo("google");
    }

    @Test
    void secretAndOff_useOriginalOnly() {
        assertThat(client(true).completeJson("m", "s", "u", 4000, 0.9, true)).contains("or");
        assertThat(client(false).completeJson("m", "s", "u", 4000, 0.9)).contains("or");
        verify(google, never()).generate(any(), any(), anyLong(), anyBoolean());
    }
}
