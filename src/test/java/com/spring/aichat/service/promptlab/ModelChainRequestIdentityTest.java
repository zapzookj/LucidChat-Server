package com.spring.aichat.service.promptlab;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.spring.aichat.config.ClaudeConsoleProperties;
import com.spring.aichat.config.OpenAiProperties;
import com.spring.aichat.dto.openai.OpenAiChatRequest;
import com.spring.aichat.dto.openai.OpenAiMessage;
import com.spring.aichat.external.ClaudeChatStreamClient;
import com.spring.aichat.external.ClaudeChatStreamClient.ClaudeCall;
import com.spring.aichat.external.LlmCircuitBreaker;
import com.spring.aichat.external.OpenRouterStreamClient;
import com.spring.aichat.service.payment.BoostModeResolver;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * [프롬프트 실험실 1b] 설정이 없을 때 OpenRouter 요청 본문이 오늘과 바이트 동일한지 — 실제 클라이언트가 로컬 서버로 보낸 바이트로 판정한다.
 *
 * <p>기준(오라클)은 DTO 클래스와 무관한 손으로 쓴 JSON 문자열 {@link #expected}다. {@link #legacyConstruction_matchesPinnedBytes}는
 * 1b 변경 <b>전</b> 코드에서 먼저 돌려 통과시킨 것으로(같은 생성 식 = 오늘 서비스의 리터럴), 문자열이 오늘 바이트임을 고정한다.
 */
class ModelChainRequestIdentityTest {

    static final String FLASH = "google/gemini-3-flash-preview";
    static final String PRO = "google/gemini-3.1-pro-preview";
    static final ObjectMapper MAPPER = new ObjectMapper();

    static final List<OpenAiMessage> MESSAGES = List.of(
        OpenAiMessage.systemCached("STATIC ⟦CHAR⟧", Map.of("type", "ephemeral")),
        OpenAiMessage.user("안녕"),
        OpenAiMessage.assistant("{\"scenes\":[]}"),
        OpenAiMessage.system("OUTPUT"));

    static OpenAiProperties props(String baseUrl) {
        return new OpenAiProperties("test-key", baseUrl, FLASH, PRO, null, "https://ref.test", "title");
    }

    /** 오늘 서비스가 보내는 본문(V1 ChatStreamService:1082 / V2 ChatStreamServiceV2:678 리터럴 + 클라이언트 재조립)을 손으로 쓴 것. */
    static String expected(String model, String provider, int maxTokens) throws Exception {
        return "{\"model\":\"" + model + "\",\"messages\":" + MAPPER.writeValueAsString(MESSAGES)
            + ",\"temperature\":0.8,\"stream\":true,\"frequency_penalty\":0.3,\"presence_penalty\":0.15,"
            + "\"provider\":{\"order\":[\"" + provider + "\"],\"allow_fallbacks\":false},"
            + "\"response_format\":{\"type\":\"json_object\"},\"max_tokens\":" + maxTokens + "}";
    }

    static final ClaudeConsoleProperties CLAUDE_PROD = new ClaudeConsoleProperties("", null, null, null, null, null, null, null);
    static final ClaudeConsoleProperties CLAUDE_BOOST = new ClaudeConsoleProperties("", "claude-sonnet-5-5", "claude-haiku-5-5", "low", "medium", null, null, null);

    static SlotCodeDefaults defaults(ClaudeConsoleProperties c, OpenAiProperties o) {
        return new SlotCodeDefaults(c, new BoostModeResolver(o));
    }

    /** 체인 4토글 × 2모드: 라이브 설정 없음 → 실제 클라이언트가 보낸 바이트 = 오늘 리터럴. Claude에 넘긴 값 = 예전 tryStream(boost, secret, …, max)이 쓰던 값. */
    @Test
    void chain_noLiveConfig_sendsTodaysBytes_allTogglesBothModes() throws Exception {
        for (ClaudeConsoleProperties cprops : new ClaudeConsoleProperties[]{CLAUDE_PROD, CLAUDE_BOOST}) {
            try (LocalSseServer server = new LocalSseServer()) {
                OpenAiProperties oprops = props(server.baseUrl());
                OpenRouterStreamClient client = new OpenRouterStreamClient(oprops, MAPPER);
                ClaudeChatStreamClient claude = mock(ClaudeChatStreamClient.class);
                when(claude.tryStream(nullable(ClaudeCall.class), anyBoolean(), any(), any(), any()))
                    .thenReturn(new ClaudeChatStreamClient.Attempt(null, false, false));
                ClaudeChatStreamClient realClaude = new ClaudeChatStreamClient(cprops);   // 키 없음 — codeCall 계산 전용
                LlmCircuitBreaker breaker = new LlmCircuitBreaker();
                ChatModelChain chain = new ChatModelChain(claude, client, breaker, defaults(cprops, oprops));

                for (String mode : List.of(PromptLabCatalog.FREE, PromptLabCatalog.STORY)) {
                    int max = PromptLabCatalog.FREE.equals(mode) ? 6144 : 8192;
                    for (boolean secret : new boolean[]{false, true}) {
                        for (boolean boost : new boolean[]{false, true}) {
                            server.bodies.clear();
                            clearInvocations(claude);
                            ChatModelChain.Outcome o = chain.run(mode, null, secret, boost, MESSAGES, s -> { }, s -> { }, 1L, "T");
                            assertThat(o.ok()).isTrue();
                            assertThat(o.versionNo()).isZero();
                            assertThat(server.bodies).as("%s secret=%s boost=%s", mode, secret, boost)
                                .containsExactly(expected(boost ? PRO : FLASH, LlmCircuitBreaker.PROVIDER_AI_STUDIO, max));

                            ArgumentCaptor<ClaudeCall> call = ArgumentCaptor.forClass(ClaudeCall.class);
                            verify(claude).tryStream(call.capture(), eq(secret), same(MESSAGES), any(), any());
                            // 예전 tryStream(boost, secret, messages, max, …): 시크릿이면 SKIPPED, 아니면 codeCall(boost, max)
                            assertThat(call.getValue()).isEqualTo(secret ? null : realClaude.codeCall(boost, max));
                        }
                    }
                }
                assertThat(breaker.getState()).isEqualTo(LlmCircuitBreaker.State.CLOSED);
            }
        }
    }

    /** TTFT 초과 → Vertex 재시도 본문도 오늘과 같다(데드라인 0). */
    @Test
    void chain_noLiveConfig_vertexRetryBytes() throws Exception {
        for (String mode : List.of(PromptLabCatalog.FREE, PromptLabCatalog.STORY)) {
            int max = PromptLabCatalog.FREE.equals(mode) ? 6144 : 8192;
            for (boolean boost : new boolean[]{false, true}) {
                OpenRouterStreamClient client = mock(OpenRouterStreamClient.class);
                List<OpenAiChatRequest> sent = new java.util.ArrayList<>();
                List<Long> deadlines = new java.util.ArrayList<>();
                when(client.streamCompletion(any(), any(), any(), anyLong())).thenAnswer(inv -> {
                    sent.add(inv.getArgument(0));
                    deadlines.add(inv.getArgument(3));
                    if (sent.size() == 1) throw new LlmCircuitBreaker.TtftTimeoutException(inv.getArgument(3));
                    return new OpenRouterStreamClient.StreamResult("{\"scenes\":[]}", null, 10, 20);
                });
                ClaudeChatStreamClient claude = mock(ClaudeChatStreamClient.class);
                when(claude.tryStream(nullable(ClaudeCall.class), anyBoolean(), any(), any(), any()))
                    .thenReturn(new ClaudeChatStreamClient.Attempt(null, false, false));
                LlmCircuitBreaker breaker = new LlmCircuitBreaker();
                ChatModelChain chain = new ChatModelChain(claude, client, breaker, defaults(CLAUDE_PROD, props("http://x")));
                ChatModelChain.Outcome o = chain.run(mode, null, false, boost, MESSAGES, s -> { }, s -> { }, 1L, "T");
                assertThat(o.ok()).isTrue();
                assertThat(o.fallbackReason()).isEqualTo("ttft_vertex");
                assertThat(deadlines).containsExactly(LlmCircuitBreaker.TTFT_DEADLINE_CLOSED_MS, 0L);
                String model = boost ? PRO : FLASH;
                assertThat(MAPPER.writeValueAsString(OpenRouterStreamClient.streamRequestOf(sent.get(0))))
                    .isEqualTo(expected(model, LlmCircuitBreaker.PROVIDER_AI_STUDIO, max));
                assertThat(MAPPER.writeValueAsString(OpenRouterStreamClient.streamRequestOf(sent.get(1))))
                    .isEqualTo(expected(model, LlmCircuitBreaker.PROVIDER_VERTEX, max));
                assertThat(breaker.getConsecutiveFailures()).isEqualTo(1);   // TTFT는 예전처럼 센다
            }
        }
    }

    /** 1b 이전 코드에서 먼저 통과시킨 고정 검사 — 예전 생성 식 그대로가 손으로 쓴 문자열과 같다. */
    @Test
    void legacyConstruction_matchesPinnedBytes() throws Exception {
        try (LocalSseServer server = new LocalSseServer()) {
            OpenRouterStreamClient client = new OpenRouterStreamClient(props(server.baseUrl()), MAPPER);
            for (int max : new int[]{6144, 8192}) {
                for (String model : List.of(FLASH, PRO)) {
                    for (String provider : List.of(LlmCircuitBreaker.PROVIDER_AI_STUDIO, LlmCircuitBreaker.PROVIDER_VERTEX)) {
                        server.bodies.clear();
                        OpenAiChatRequest req = new OpenAiChatRequest(
                            model, MESSAGES, 0.8, true, 0.3, 0.15, LlmCircuitBreaker.providerRouting(provider),
                            Map.of("type", "json_object"), max);
                        client.streamCompletion(req, s -> { }, s -> { }, 0);
                        assertThat(server.bodies).containsExactly(expected(model, provider, max));
                    }
                }
            }
        }
    }
}
