package com.spring.aichat.service.story.sim;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.spring.aichat.config.*;
import com.spring.aichat.external.GoogleAiClient;
import com.spring.aichat.service.llmroute.GoogleFirst;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** [docs/74 §8] 만약에 보조 호출: Helium 먼저. 시크릿 방에서 나온 기록은 Google 직결로 보내지 않는다. */
class StorySimLlmRoutingTest {

    @Test
    void 시크릿이면_Google을_부르지_않는다() {
        GoogleAiClient g = mock(GoogleAiClient.class);
        when(g.enabled()).thenReturn(true);
        when(g.streamText(any(), any(), any(), any())).thenReturn(new GoogleAiClient.Completion("{\"line\":\"안녕\"}", "STOP", "gemini-helium", 1, 1, 0, 0, 1));
        StorySimProperties props = new StorySimProperties(true, null, null, null, null, null);
        StorySimLlmClient c = new StorySimLlmClient(new ClaudeConsoleProperties("", null, null, null, null, null, null, null), props, new ObjectMapper(),
            new GoogleFirst(new GoogleFirstProperties(true, true, null, null, null, null, null, null), g, true));
        assertThat(c.callJson("대역", "s", "u", "say", Map.of("line", Map.of("type", "string")), List.of("line"), true)).isEmpty();
        verify(g, never()).streamText(any(), any(), any(), any());
        assertThat(c.callJson("대역", "s", "u", "say", Map.of("line", Map.of("type", "string")), List.of("line"), false).orElseThrow()).containsEntry("line", "안녕");
    }
}
