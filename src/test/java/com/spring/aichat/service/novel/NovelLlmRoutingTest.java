package com.spring.aichat.service.novel;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.spring.aichat.config.*;
import com.spring.aichat.external.GoogleAiClient;
import com.spring.aichat.external.GoogleAiClient.*;
import com.spring.aichat.service.llmroute.GoogleFirst;
import com.spring.aichat.service.novel.NovelLlmClient.*;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** [docs/74 §8] 작품 모드: 짜기 = Neon, 장면·판정 = Helium. Claude 키가 없어도 돌고, 실패의 까닭은 Google 쪽 것이 남는다. */
class NovelLlmRoutingTest {

    final GoogleAiClient google = mock(GoogleAiClient.class);
    final NovelProperties props = new NovelProperties(true, null, null, null, null, null, null, null, null, null, null, null, null, null);

    NovelLlmClient client() {
        when(google.enabled()).thenReturn(true);
        return new NovelLlmClient(new ClaudeConsoleProperties("", null, null, null, null, null, null, null), props, new ObjectMapper(),
            new GoogleFirst(new GoogleFirstProperties(true, true, null, null, null, "gemini-4-neon", null, null), google, true));
    }

    @SuppressWarnings("unchecked")
    void stream(String text, GoogleApiException fail) {
        when(google.streamText(any(), any(), any(), any())).thenAnswer(i -> {
            if (text != null) ((Consumer<String>) i.getArgument(3)).accept(text);
            if (fail != null) throw fail;
            return new Completion(text, "STOP", "g", 1, 1, 0, 0, 1);
        });
    }

    @Test
    void 짜기는_Neon_판정은_Helium() {
        stream("{\"a\":1}", null);
        NovelLlmClient c = client();
        assertTrue(c.available());
        assertEquals(1, c.json("설계", props.planModel(), "high", 96000, "s", "u", Map.of("type", "object"), Map.class, null).get("a"));
        verify(google).streamText(argThat(k -> k.model().equals("gemini-4-neon") && k.maxOutputTokens() == 65536 && k.thinking().equals("high") && k.schema() != null), any(), any(), any());
        c.json("장면 끝", props.judgeModel(), "low", 8000, "s", "u", Map.of("type", "object"), Map.class, null);
        c.scene(props.sceneModel(), "low", 6000, List.of("s"), List.of(new Turn(true, "안녕")), d -> { });
        verify(google, times(2)).streamText(argThat(k -> k != null && k.model().equals("gemini-helium")), any(), any(), any());
    }

    @Test
    void 나간_글_뒤에_끊기면_다시_부르지_않는다() {
        stream("첫 줄", new GoogleApiException(null, GoogleAiClient.FAIL_RATE, ""));
        List<String> out = new ArrayList<>();
        NovelLlmException e = assertThrows(NovelLlmException.class, () -> client().scene(props.sceneModel(), "low", 6000, List.of("s"), List.of(new Turn(true, "안녕")), out::add));
        assertEquals("DOWN", e.code());
        assertEquals(List.of("첫 줄"), out);
        verify(google, times(1)).streamText(any(), any(), any(), any());
    }

    @Test
    void 막힌_글은_거절로_받는_쪽이_멈추면_멈춤으로() {
        stream(null, new GoogleApiException(200, GoogleAiClient.FAIL_BLOCKED + ":SAFETY", ""));
        assertEquals("REFUSED", assertThrows(NovelLlmException.class, () -> client().json("설계", props.planModel(), "high", 100, "s", "u", Map.of(), Map.class, null)).code());
        reset(google);
        stream(null, new GoogleApiException(200, GoogleAiClient.FAIL_BLOCKED + ":OTHER", ""));   // 내용 때문이 아닌 중단은 다시 해 볼 수 있다
        assertEquals("CUT", assertThrows(NovelLlmException.class, () -> client().json("결말", props.planModel(), "high", 100, "s", "u", Map.of(), Map.class, null)).code());
        reset(google);
        stream("{", null);
        assertEquals("STOPPED", assertThrows(NovelLlmException.class, () -> client().json("쓰기", props.planModel(), "low", 100, "s", "u", Map.of(), Map.class,
            t -> { throw new NovelLlmException("STOPPED", "", null); })).code());
    }
}
