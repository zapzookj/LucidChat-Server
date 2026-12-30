package com.spring.aichat.service.promptlab;

import com.fasterxml.jackson.databind.JsonNode;
import com.spring.aichat.config.OpenAiProperties;
import com.spring.aichat.domain.llmroute.LlmRouteVersion;
import com.spring.aichat.domain.llmroute.LlmRouteVersionRepository;
import com.spring.aichat.external.ClaudeChatStreamClient;
import com.spring.aichat.external.ClaudeChatStreamClient.ClaudeCall;
import com.spring.aichat.external.GoogleAiClient;
import com.spring.aichat.external.GoogleAiClient.GoogleCall;
import com.spring.aichat.external.LlmCircuitBreaker;
import com.spring.aichat.external.OpenRouterStreamClient;
import com.spring.aichat.external.OpenRouterStreamClient.StreamResult;
import com.spring.aichat.service.llmroute.LlmRouteRuntime;
import com.spring.aichat.service.llmroute.LlmRouteStats;
import com.spring.aichat.service.llmroute.LlmRouteValidator.Availability;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.Optional;

import static com.spring.aichat.service.promptlab.ModelChainRequestIdentityTest.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * [LLM 라우팅 · docs/74 §7] (1) 라우팅이 비었거나 그 호출 지점에 설정이 없으면 요청 바이트가 예전과 같다,
 * (2) 설정이 있으면 저장한 순서대로 시도하고 실패하면 다음 순위로 넘어간다.
 */
class LlmRouteChainTest {

    static LlmRouteRuntime runtime(String configJson) {
        LlmRouteVersionRepository repo = mock(LlmRouteVersionRepository.class);
        when(repo.findTopByOrderByVersionNoDesc()).thenReturn(configJson == null ? Optional.empty()
            : Optional.of(LlmRouteVersion.of(1, LlmRouteVersion.KIND_SAVE, configJson, "", "tester", "test")));
        LlmRouteRuntime rt = new LlmRouteRuntime(repo, true, () -> new Availability(true, true, true), SecretModelPolicy.DEFAULT);
        rt.reload();
        return rt;
    }

    static final String THREE = "{\"routes\":{\"FREE.NORMAL\":[{\"provider\":\"CLAUDE\",\"model\":\"claude-haiku-5-5\"},"
        + "{\"provider\":\"GOOGLE\",\"model\":\"gemini-3-flash-preview\",\"thinking\":\"medium\"},"
        + "{\"provider\":\"OPENROUTER\",\"model\":\"google/gemini-3.8-flash\"}]}}";

    static ClaudeChatStreamClient failingClaude(String reason) {
        ClaudeChatStreamClient claude = mock(ClaudeChatStreamClient.class);
        when(claude.tryStream(nullable(ClaudeCall.class), anyBoolean(), any(), any(), any()))
            .thenReturn(new ClaudeChatStreamClient.Attempt(null, false, false, reason));
        return claude;
    }

    static GoogleAiClient google(GoogleAiClient.Attempt result) {
        GoogleAiClient g = mock(GoogleAiClient.class);
        when(g.tryStream(any(GoogleCall.class), any(), any(), any())).thenReturn(result);
        return g;
    }

    static final GoogleAiClient.Attempt GOOGLE_OK = new GoogleAiClient.Attempt(
        new StreamResult("{\"scenes\":[]}", null, 10, 20), false, false, null, 200);
    static final GoogleAiClient.Attempt GOOGLE_RATE = new GoogleAiClient.Attempt(null, false, false, GoogleAiClient.FAIL_RATE, 429);

    /** 빈 라우팅·다른 호출 지점만 설정된 라우팅·킬 스위치: 8칸 모두 예전 바이트, Google은 한 번도 안 불린다. */
    @Test
    void noRouteForPoint_sendsTodaysBytes() throws Exception {
        LlmRouteVersionRepository repo = mock(LlmRouteVersionRepository.class);
        LlmRouteRuntime killed = new LlmRouteRuntime(repo, false, () -> new Availability(true, true, true), null);
        for (LlmRouteRuntime rt : new LlmRouteRuntime[]{runtime(null), runtime("{\"routes\":{}}"), killed, runtime(THREE)}) {
            try (LocalSseServer server = new LocalSseServer()) {
                OpenAiProperties oprops = props(server.baseUrl());
                ClaudeChatStreamClient claude = mock(ClaudeChatStreamClient.class);
                when(claude.tryStream(nullable(ClaudeCall.class), anyBoolean(), any(), any(), any()))
                    .thenReturn(new ClaudeChatStreamClient.Attempt(null, false, false));
                GoogleAiClient g = google(GOOGLE_OK);
                ChatModelChain chain = new ChatModelChain(claude, new OpenRouterStreamClient(oprops, MAPPER),
                    new LlmCircuitBreaker(), defaults(CLAUDE_PROD, oprops));
                chain.routing(rt, g, new LlmRouteStats());
                boolean routed = rt.route("FREE.NORMAL") != null;
                for (String mode : List.of(PromptLabCatalog.FREE, PromptLabCatalog.STORY)) {
                    int max = PromptLabCatalog.FREE.equals(mode) ? 6144 : 8192;
                    for (boolean secret : new boolean[]{false, true}) {
                        for (boolean boost : new boolean[]{false, true}) {
                            if (routed && PromptLabCatalog.FREE.equals(mode) && !secret && !boost) continue;   // 설정된 그 칸만 제외
                            server.bodies.clear();
                            ChatModelChain.Outcome o = chain.run(mode, null, secret, boost, MESSAGES, s -> { }, s -> { }, 1L, "T");
                            assertThat(o.ok()).isTrue();
                            assertThat(server.bodies).as("%s secret=%s boost=%s", mode, secret, boost)
                                .containsExactly(expected(boost ? PRO : FLASH, LlmCircuitBreaker.PROVIDER_AI_STUDIO, max));
                        }
                    }
                }
                verifyNoInteractions(g);
            }
        }
    }

    static LlmRouteRuntime googleFirst(String saved, GoogleAiClient g) {
        LlmRouteRuntime rt = runtime(saved);
        when(g.enabled()).thenReturn(true);
        rt.setGoogleFirst(new com.spring.aichat.service.llmroute.GoogleFirst(
            new com.spring.aichat.config.GoogleFirstProperties(true, true, null, null, "medium", null, null, null), g, true));
        return rt;
    }

    /** [docs/74 §8] 저장된 순위가 없으면 Helium이 1순위 — 답하면 끝. 시크릿 칸은 부르지 않고, 저장된 순위가 있으면 그쪽이 이긴다. */
    @Test
    void googleFirst_answersNormalAndBoost_neverSecret() throws Exception {
        try (LocalSseServer server = new LocalSseServer()) {
            OpenAiProperties oprops = props(server.baseUrl());
            ClaudeChatStreamClient claude = failingClaude(ClaudeChatStreamClient.FAIL_CREDIT);
            GoogleAiClient g = google(GOOGLE_OK);
            ChatModelChain chain = new ChatModelChain(claude, new OpenRouterStreamClient(oprops, MAPPER), new LlmCircuitBreaker(),
                defaults(CLAUDE_PROD, oprops));
            chain.routing(googleFirst(null, g), g, new LlmRouteStats());
            for (boolean boost : new boolean[]{false, true}) {
                ChatModelChain.Outcome o = chain.run(PromptLabCatalog.STORY, null, false, boost, MESSAGES, s -> { }, s -> { }, 1L, "T");
                assertThat(o.provider()).isEqualTo("google");
                assertThat(o.fallbackReason()).isNull();
                verify(g).tryStream(eq(new GoogleCall("gemini-helium", boost ? "medium" : "low", 8192, true)), same(MESSAGES), any(), any());
            }
            verifyNoInteractions(claude);
            assertThat(server.bodies).isEmpty();

            clearInvocations(g);
            for (boolean boost : new boolean[]{false, true})
                assertThat(chain.run(PromptLabCatalog.FREE, null, true, boost, MESSAGES, s -> { }, s -> { }, 1L, "T").provider()).isEqualTo("openrouter");
            chain.run(PromptLabCatalog.FREE, null, false, false, MESSAGES, s -> { }, s -> { }, 1L, "T", false);   // 라우팅 밖 턴
            verify(g, never()).tryStream(any(), any(), any(), any());

            chain.routing(googleFirst(THREE, g), g, new LlmRouteStats());
            chain.run(PromptLabCatalog.FREE, null, false, false, MESSAGES, s -> { }, s -> { }, 1L, "T");
            verify(g).tryStream(eq(new GoogleCall("gemini-3-flash-preview", "medium", 6144, true)), any(), any(), any());
        }
    }

    /** 실험실에서 모델을 직접 골랐으면 그 선택이 이긴다. 온도만 바꾼 설정은 1순위를 건드리지 않는다. */
    @Test
    void googleFirst_yieldsToLabModel() throws Exception {
        try (LocalSseServer server = new LocalSseServer()) {
            OpenAiProperties oprops = props(server.baseUrl());
            GoogleAiClient g = google(GOOGLE_OK);
            ChatModelChain chain = new ChatModelChain(failingClaude(ClaudeChatStreamClient.FAIL_CREDIT), new OpenRouterStreamClient(oprops, MAPPER),
                new LlmCircuitBreaker(), defaults(CLAUDE_PROD, oprops));
            chain.routing(googleFirst(null, g), g, new LlmRouteStats());
            assertThat(chain.run(PromptLabCatalog.FREE, ChatModelChainTest.live(PromptLabCatalog.FREE,
                "{\"slots\":{\"NORMAL\":{\"openrouter\":{\"model\":\"x/y\"}}}}"), false, false, MESSAGES, s -> { }, s -> { }, 1L, "T").provider()).isEqualTo("openrouter");
            verify(g, never()).tryStream(any(), any(), any(), any());
            assertThat(chain.run(PromptLabCatalog.FREE, ChatModelChainTest.live(PromptLabCatalog.FREE,
                "{\"slots\":{\"NORMAL\":{\"openrouter\":{\"temperature\":0.5}}}}"), false, false, MESSAGES, s -> { }, s -> { }, 1L, "T").provider()).isEqualTo("google");
        }
    }

    /** 1순위가 첫 장면을 내보낸 뒤 끊겨도 원래 경로가 예전 바이트로 이어받고, 첫 장면은 다시 나가지 않는다. */
    @Test
    void googleFirst_failure_runsOriginalPath() throws Exception {
        try (LocalSseServer server = new LocalSseServer()) {
            OpenAiProperties oprops = props(server.baseUrl());
            ClaudeChatStreamClient claude = failingClaude(ClaudeChatStreamClient.FAIL_CREDIT);
            GoogleAiClient g = google(new GoogleAiClient.Attempt(null, true, false, GoogleAiClient.FAIL_PARTIAL, null));
            LlmRouteStats stats = new LlmRouteStats();
            ChatModelChain chain = new ChatModelChain(claude, new OpenRouterStreamClient(oprops, MAPPER), new LlmCircuitBreaker(),
                defaults(CLAUDE_PROD, oprops));
            chain.routing(googleFirst(null, g), g, stats);
            List<String> scenes = new java.util.ArrayList<>();
            ChatModelChain.Outcome o = chain.run(PromptLabCatalog.FREE, null, false, false, MESSAGES, scenes::add, s -> { }, 1L, "T");
            assertThat(o.ok()).isTrue();
            assertThat(o.provider()).isEqualTo("openrouter");
            assertThat(o.fallbackReason()).startsWith("route:google=partial>");
            assertThat(scenes).isEmpty();
            verify(claude).tryStream(any(ClaudeCall.class), eq(false), same(MESSAGES), any(), any());
            assertThat(server.bodies).containsExactly(expected(FLASH, LlmCircuitBreaker.PROVIDER_AI_STUDIO, 6144));
            assertThat(stats.snapshot().get("FREE.NORMAL").rank2()).isEqualTo(1);
        }
    }

    /** 1순위 Claude 실패 → 2순위 Google 실패 → 3순위 OpenRouter가 응답. 순서·모델·사유·집계. */
    @Test
    void fallsThroughRanksInOrder() throws Exception {
        try (LocalSseServer server = new LocalSseServer()) {
            OpenAiProperties oprops = props(server.baseUrl());
            ClaudeChatStreamClient claude = failingClaude(ClaudeChatStreamClient.FAIL_OVERLOADED);
            GoogleAiClient g = google(GOOGLE_RATE);
            LlmRouteStats stats = new LlmRouteStats();
            LlmCircuitBreaker breaker = new LlmCircuitBreaker();
            ChatModelChain chain = new ChatModelChain(claude, new OpenRouterStreamClient(oprops, MAPPER), breaker,
                defaults(CLAUDE_PROD, oprops));
            chain.routing(runtime(THREE), g, stats);

            ChatModelChain.Outcome o = chain.run(PromptLabCatalog.FREE, null, false, false, MESSAGES, s -> { }, s -> { }, 1L, "T");

            assertThat(o.ok()).isTrue();
            assertThat(o.provider()).isEqualTo("openrouter");
            assertThat(o.requestModel()).isEqualTo("google/gemini-3.8-flash");
            assertThat(o.fallbackReason()).isEqualTo("route:claude=overloaded>google=rate_limit");
            ArgumentCaptor<ClaudeCall> cc = ArgumentCaptor.forClass(ClaudeCall.class);
            verify(claude).tryStream(cc.capture(), eq(false), same(MESSAGES), any(), any());
            assertThat(cc.getValue().model()).isEqualTo("claude-haiku-5-5");
            assertThat(cc.getValue().thinking()).isEqualTo("disabled");   // 칸 모델(Sonnet)과 다르므로 모델명 규칙
            assertThat(cc.getValue().maxTokens()).isEqualTo(6144);
            ArgumentCaptor<GoogleCall> gc = ArgumentCaptor.forClass(GoogleCall.class);
            verify(g).tryStream(gc.capture(), same(MESSAGES), any(), any());
            assertThat(gc.getValue()).isEqualTo(new GoogleCall("gemini-3-flash-preview", "medium", 6144, true));
            JsonNode sent = MAPPER.readTree(server.bodies.get(0));
            assertThat(server.bodies).hasSize(1);
            assertThat(sent.get("model").asText()).isEqualTo("google/gemini-3.8-flash");
            assertThat(sent.get("temperature").asDouble()).isEqualTo(0.8);   // 모델 밖의 값은 칸 실효값 그대로
            assertThat(sent.get("max_tokens").asInt()).isEqualTo(6144);
            LlmRouteStats.Row row = stats.snapshot().get("FREE.NORMAL");
            assertThat(List.of(row.calls(), row.rank1(), row.rank2(), row.rank3(), row.failed())).containsExactly(1L, 0L, 0L, 1L, 0L);
            // 코드 기본 단계와 다른 OpenRouter 모델의 결과는 전역 서킷을 건드리지 않는다
            assertThat(breaker.getState()).isEqualTo(LlmCircuitBreaker.State.CLOSED);
        }
    }

    @Test
    void secondRankAnswers_laterRanksNotCalled() throws Exception {
        try (LocalSseServer server = new LocalSseServer()) {
            OpenAiProperties oprops = props(server.baseUrl());
            LlmRouteStats stats = new LlmRouteStats();
            ChatModelChain chain = new ChatModelChain(failingClaude(ClaudeChatStreamClient.FAIL_TIMEOUT_CONNECT),
                new OpenRouterStreamClient(oprops, MAPPER), new LlmCircuitBreaker(), defaults(CLAUDE_PROD, oprops));
            chain.routing(runtime(THREE), google(GOOGLE_OK), stats);
            ChatModelChain.Outcome o = chain.run(PromptLabCatalog.FREE, null, false, false, MESSAGES, s -> { }, s -> { }, 1L, "T");
            assertThat(o.ok()).isTrue();
            assertThat(o.provider()).isEqualTo("google");
            assertThat(o.fallbackReason()).isEqualTo("route:claude=timeout_connect");
            assertThat(server.bodies).isEmpty();
            assertThat(stats.snapshot().get("FREE.NORMAL").rank2()).isEqualTo(1);
        }
    }

    @Test
    void allRanksFail_turnFails() throws Exception {
        try (LocalSseServer server = new LocalSseServer()) {
            server.status = 503;
            server.responseBody = "{\"error\":\"down\"}";
            OpenAiProperties oprops = props(server.baseUrl());
            LlmRouteStats stats = new LlmRouteStats();
            ChatModelChain chain = new ChatModelChain(failingClaude(ClaudeChatStreamClient.FAIL_CREDIT),
                new OpenRouterStreamClient(oprops, MAPPER), new LlmCircuitBreaker(), defaults(CLAUDE_PROD, oprops));
            chain.routing(runtime(THREE), google(GOOGLE_RATE), stats);
            ChatModelChain.Outcome o = chain.run(PromptLabCatalog.FREE, null, false, false, MESSAGES, s -> { }, s -> { }, 1L, "T");
            assertThat(o.ok()).isFalse();
            assertThat(o.failure()).isEqualTo(ChatModelChain.Failure.FALLBACK_FAILED);
            assertThat(o.fallbackReason()).isEqualTo("route:claude=credit>google=rate_limit>openrouter=5xx");
            assertThat(stats.snapshot().get("FREE.NORMAL").failed()).isEqualTo(1);
        }
    }

    /** 앞 순위가 first_scene을 내보낸 뒤 끊기면 뒤 순위는 다시 쏘지 않는다. */
    @Test
    void firstSceneNotEmittedTwice() throws Exception {
        try (LocalSseServer server = new LocalSseServer()) {
            server.responseBody = "data: {\"choices\":[{\"delta\":{\"content\":\"{\\\"scenes\\\":[{\\\"dialogue\\\":\\\"b\\\"}]}\"}}]}\n\ndata: [DONE]\n\n";
            OpenAiProperties oprops = props(server.baseUrl());
            GoogleAiClient g = mock(GoogleAiClient.class);
            when(g.tryStream(any(GoogleCall.class), any(), any(), any())).thenAnswer(inv -> {
                java.util.function.Consumer<String> fs = inv.getArgument(2);
                fs.accept("{\"dialogue\":\"a\"}");
                return new GoogleAiClient.Attempt(null, true, false, GoogleAiClient.FAIL_PARTIAL, null);
            });
            ChatModelChain chain = new ChatModelChain(mock(ClaudeChatStreamClient.class), new OpenRouterStreamClient(oprops, MAPPER),
                new LlmCircuitBreaker(), defaults(CLAUDE_PROD, oprops));
            chain.routing(runtime("{\"routes\":{\"STORY.SECRET\":[{\"provider\":\"GOOGLE\",\"model\":\"gemini-3-flash-preview\"},"
                + "{\"provider\":\"OPENROUTER\",\"model\":\"google/gemini-3-flash-preview\"}]}}"), g, new LlmRouteStats());
            List<String> scenes = new java.util.ArrayList<>();
            ChatModelChain.Outcome o = chain.run(PromptLabCatalog.STORY, null, true, false, MESSAGES, scenes::add, s -> { }, 1L, "T");
            assertThat(o.ok()).isTrue();
            assertThat(o.provider()).isEqualTo("openrouter");
            assertThat(scenes).containsExactly("{\"dialogue\":\"a\"}");
        }
    }

    /** 극장 방의 난입 턴(routable=false)은 FREE 칸을 빌려 쓰지만 라우팅을 보지 않는다 — 예전 바이트. */
    @Test
    void notRoutable_ignoresRoute() throws Exception {
        try (LocalSseServer server = new LocalSseServer()) {
            OpenAiProperties oprops = props(server.baseUrl());
            ClaudeChatStreamClient claude = mock(ClaudeChatStreamClient.class);
            when(claude.tryStream(nullable(ClaudeCall.class), anyBoolean(), any(), any(), any()))
                .thenReturn(new ClaudeChatStreamClient.Attempt(null, false, false));
            GoogleAiClient g = google(GOOGLE_OK);
            ChatModelChain chain = new ChatModelChain(claude, new OpenRouterStreamClient(oprops, MAPPER),
                new LlmCircuitBreaker(), defaults(CLAUDE_PROD, oprops));
            chain.routing(runtime(THREE), g, new LlmRouteStats());
            ChatModelChain.Outcome o = chain.run(PromptLabCatalog.FREE, null, false, false, MESSAGES, s -> { }, s -> { }, 1L, "T", false);
            assertThat(o.ok()).isTrue();
            assertThat(server.bodies).containsExactly(expected(FLASH, LlmCircuitBreaker.PROVIDER_AI_STUDIO, 6144));
            verifyNoInteractions(g);
        }
    }

    /** Google 모델이 아닌 OpenRouter 순위는 AI Studio 고정(provider.only)을 싣지 않는다 — 실으면 404. */
    @Test
    void nonGoogleOpenRouterModel_notPinnedToAiStudio() throws Exception {
        try (LocalSseServer server = new LocalSseServer()) {
            OpenAiProperties oprops = props(server.baseUrl());
            ChatModelChain chain = new ChatModelChain(mock(ClaudeChatStreamClient.class), new OpenRouterStreamClient(oprops, MAPPER),
                new LlmCircuitBreaker(), defaults(CLAUDE_PROD, oprops));
            chain.routing(runtime("{\"routes\":{\"FREE.NORMAL\":[{\"provider\":\"OPENROUTER\",\"model\":\"anthropic/claude-sonnet-5.5\"}]}}"),
                google(GOOGLE_OK), new LlmRouteStats());
            ChatModelChain.Outcome o = chain.run(PromptLabCatalog.FREE, null, false, false, MESSAGES, s -> { }, s -> { }, 1L, "T");
            assertThat(o.ok()).isTrue();
            JsonNode sent = MAPPER.readTree(server.bodies.get(0));
            assertThat(sent.get("model").asText()).isEqualTo("anthropic/claude-sonnet-5.5");
            assertThat(sent.has("provider")).as(server.bodies.get(0)).isFalse();
        }
    }

    /** 전부 실패했을 때 결과는 마지막으로 실제 시도한 순위의 것이다(뒤 순위가 Google이면 Google). 한 순위뿐이면 FAILED. */
    @Test
    void allFail_reportsLastAttemptedRank() throws Exception {
        try (LocalSseServer server = new LocalSseServer()) {
            server.status = 503;
            server.responseBody = "{\"error\":\"down\"}";
            OpenAiProperties oprops = props(server.baseUrl());
            ChatModelChain chain = new ChatModelChain(mock(ClaudeChatStreamClient.class), new OpenRouterStreamClient(oprops, MAPPER),
                new LlmCircuitBreaker(), defaults(CLAUDE_PROD, oprops));
            chain.routing(runtime("{\"routes\":{\"FREE.NORMAL\":[{\"provider\":\"OPENROUTER\",\"model\":\"google/gemini-3.8-flash\"},"
                + "{\"provider\":\"GOOGLE\",\"model\":\"gemini-3.8-flash\"}],"
                + "\"FREE.BOOST\":[{\"provider\":\"GOOGLE\",\"model\":\"gemini-3.1-pro-preview\"}]}}"), google(GOOGLE_RATE), new LlmRouteStats());
            ChatModelChain.Outcome o = chain.run(PromptLabCatalog.FREE, null, false, false, MESSAGES, s -> { }, s -> { }, 1L, "T");
            assertThat(o.ok()).isFalse();
            assertThat(o.provider()).isEqualTo("google");
            assertThat(o.requestModel()).isEqualTo("gemini-3.8-flash");
            assertThat(o.failure()).isEqualTo(ChatModelChain.Failure.FALLBACK_FAILED);
            ChatModelChain.Outcome one = chain.run(PromptLabCatalog.FREE, null, false, true, MESSAGES, s -> { }, s -> { }, 1L, "T");
            assertThat(one.ok()).isFalse();
            assertThat(one.failure()).isEqualTo(ChatModelChain.Failure.FAILED);
            assertThat(one.provider()).isEqualTo("google");
        }
    }
}
