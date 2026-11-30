package com.spring.aichat.service.promptlab;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.spring.aichat.config.ClaudeConsoleProperties;
import com.spring.aichat.config.OpenAiProperties;
import com.spring.aichat.exception.ExternalApiException;
import com.spring.aichat.external.ClaudeChatStreamClient;
import com.spring.aichat.external.ClaudeChatStreamClient.ClaudeCall;
import com.spring.aichat.external.LlmCircuitBreaker;
import com.spring.aichat.external.OpenRouterStreamClient;
import com.spring.aichat.service.payment.BoostModeResolver;
import com.spring.aichat.service.promptlab.PromptLabConfig.EffectiveSlot;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.io.IOException;
import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

import static com.spring.aichat.service.promptlab.ModelChainRequestIdentityTest.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * [프롬프트 실험실 1b] 모델 체인 — 칸 코드 기본값 표, 라이브 설정이 바꾸는 것, 서킷 격리(4xx는 서킷에 안 넣음).
 * 요청 바이트 동일성은 {@link ModelChainRequestIdentityTest}.
 */
class ChatModelChainTest {

    static final ObjectMapper MAPPER = new ObjectMapper();

    static PromptLabRuntime.LiveSnapshot live(String mode, String json) {
        return new PromptLabRuntime.LiveSnapshot(mode, 7, "SAVE", PromptLabJson.parse(json), "t", "r", null, List.of());
    }

    static ClaudeChatStreamClient skippingClaude() {
        ClaudeChatStreamClient claude = mock(ClaudeChatStreamClient.class);
        when(claude.tryStream(nullable(ClaudeCall.class), anyBoolean(), any(), any(), any()))
            .thenReturn(new ClaudeChatStreamClient.Attempt(null, false, false));
        return claude;
    }

    // ━━━━━━━━━━ 코드 기본값 표 ━━━━━━━━━━

    @Test
    void codeDefaults_table() {
        SlotCodeDefaults d = defaults(CLAUDE_PROD, props("http://x"));
        for (String mode : List.of(PromptLabCatalog.FREE, PromptLabCatalog.STORY)) {
            int max = PromptLabCatalog.FREE.equals(mode) ? 6144 : 8192;
            Map<String, EffectiveSlot> m = d.forMode(mode);
            assertThat(m.keySet()).containsExactly("NORMAL", "BOOST", "SECRET", "SECRET_BOOST");
            assertThat(m.get("NORMAL").claude()).isEqualTo(new PromptLabConfig.ClaudeStage("claude-sonnet-5-5", null, "low", max));
            assertThat(m.get("BOOST").claude()).isNull();          // boost-model 공란 = Claude 건너뜀
            assertThat(m.get("SECRET").claude()).isNull();
            assertThat(m.get("SECRET_BOOST").claude()).isNull();
            for (String slot : m.keySet()) {
                boolean boost = slot.contains("BOOST");
                assertThat(m.get(slot).openrouter()).isEqualTo(new PromptLabConfig.OpenRouterStage(
                    boost ? PRO : FLASH, 0.8, 0.3, 0.15, max, "object", null, "google_circuit"));
            }
            // 설정 없음 → 해석기 결과 = 코드 기본값(바이트 동일의 전제)
            assertThat(SlotResolver.resolve(mode, Map.of(), m)).isEqualTo(m);
        }
        // [3단계] 극장 배치 = completeJson 리터럴(모델 null = 리졸버 결과, 0.9, 4000, json_object, 패널티·routing 없음, 우선 해제 꺼짐)
        Map<String, PromptLabConfig.EffectiveSlot> th = d.forMode(PromptLabCatalog.THEATER_BATCH);
        assertThat(th.keySet()).containsExactly("NORMAL", "BOOST");
        for (PromptLabConfig.EffectiveSlot e : th.values()) {
            assertThat(e.claude()).isNull();
            assertThat(e.openrouter()).isEqualTo(new PromptLabConfig.OpenRouterStage(null, 0.9, null, null, 4000, "object", null, null));
            assertThat(e.characterModelOverride()).isFalse();
        }
        assertThat(SlotResolver.resolve(PromptLabCatalog.THEATER_BATCH, Map.of(), th)).isEqualTo(th);
        // 요청을 바꾸는 칸만 "바뀜" — 우선 해제가 꺼진 칸의 모델은 무시되므로 바뀜이 아니다
        assertThat(d.slotsDifferingFromCode("THEATER_BATCH",
            PromptLabJson.parse("{\"slots\":{\"NORMAL\":{\"openrouter\":{\"model\":\"openai/x\"}}}}"))).isEmpty();
        assertThat(d.slotsDifferingFromCode("THEATER_BATCH",
            PromptLabJson.parse("{\"slots\":{\"NORMAL\":{\"characterModelOverride\":true}}}"))).isEmpty();
        assertThat(d.slotsDifferingFromCode("THEATER_BATCH",
            PromptLabJson.parse("{\"slots\":{\"NORMAL\":{\"characterModelOverride\":true,\"openrouter\":{\"model\":\"openai/x\"}}}}")))
            .containsExactly("NORMAL");   // [리드 결정 중-1] BOOST는 NORMAL의 우선 해제·모델을 상속하지 않는다
        assertThat(d.slotsDifferingFromCode("THEATER_BATCH",
            PromptLabJson.parse("{\"slots\":{\"BOOST\":{\"openrouter\":{\"maxTokens\":6000}}}}"))).containsExactly("BOOST");
        var p = SlotCodeDefaults.theaterParams(SlotResolver.resolve("THEATER_BATCH",
            PromptLabJson.parse("{\"slots\":{\"NORMAL\":{\"characterModelOverride\":true,\"openrouter\":{\"model\":\"openai/x\"}},"
                + "\"BOOST\":{\"characterModelOverride\":false}}}").slots(), th).get("BOOST"), "char/model");
        assertThat(p.model()).isEqualTo("char/model");   // BOOST가 명시적으로 끄면 캐릭터 모델
        assertThat(p.maxTokens()).isEqualTo(4000);
        assertThat(p.temperature()).isEqualTo(0.9);
        assertThat(SlotCodeDefaults.slotOf(false, false)).isEqualTo("NORMAL");
        assertThat(SlotCodeDefaults.slotOf(false, true)).isEqualTo("BOOST");
        assertThat(SlotCodeDefaults.slotOf(true, false)).isEqualTo("SECRET");
        assertThat(SlotCodeDefaults.slotOf(true, true)).isEqualTo("SECRET_BOOST");

        SlotCodeDefaults withBoost = defaults(CLAUDE_BOOST, props("http://x"));
        assertThat(withBoost.forMode("FREE").get("BOOST").claude())
            .isEqualTo(new PromptLabConfig.ClaudeStage("claude-haiku-5-5", null, "medium", 6144));
    }

    @Test
    void claudeCall_fillsMissingFieldsWithCodeRules() {
        SlotCodeDefaults d = defaults(CLAUDE_BOOST, props("http://x"));
        // 코드상 Claude가 없던 칸에 model만 적어 추가 → 사고 = 모델명 규칙, effort = 부스트 칸이면 boost-effort, maxTokens = 모드값
        EffectiveSlot onlyModel = new EffectiveSlot(new PromptLabConfig.ClaudeStage("claude-opus-5-5", null, null, null), null);
        assertThat(d.claudeCall("STORY", "BOOST", onlyModel)).isEqualTo(new ClaudeCall("claude-opus-5-5", "adaptive", "medium", 8192));
        assertThat(d.claudeCall("FREE", "NORMAL", onlyModel)).isEqualTo(new ClaudeCall("claude-opus-5-5", "adaptive", "low", 6144));
        assertThat(d.claudeCall("FREE", "NORMAL", new EffectiveSlot(null, null))).isNull();
    }

    // ━━━━━━━━━━ 라이브 설정이 바꾸는 것 ━━━━━━━━━━

    @Test
    void liveConfig_openrouterAuto_noProviderNoCircuit_reasoningAndNoJsonMode() throws Exception {
        try (LocalSseServer server = new LocalSseServer()) {
            OpenAiProperties op = props(server.baseUrl());
            LlmCircuitBreaker breaker = spy(new LlmCircuitBreaker());
            ChatModelChain chain = new ChatModelChain(skippingClaude(), new OpenRouterStreamClient(op, MAPPER), breaker,
                defaults(CLAUDE_PROD, op));
            var snap = live("FREE", """
                {"slots":{"NORMAL":{"openrouter":{"model":"anthropic/claude-x","temperature":1.0,"maxTokens":5000,
                  "jsonMode":"none","reasoningEffort":"low","routing":"openrouter_auto"}}}}""");

            ChatModelChain.Outcome o = chain.run("FREE", snap, false, false, MESSAGES, s -> { }, s -> { }, 1L, "T");
            assertThat(o.ok()).isTrue();
            assertThat(o.versionNo()).isEqualTo(7);
            JsonNode body = MAPPER.readTree(server.bodies.get(0));
            assertThat(body.get("model").asText()).isEqualTo("anthropic/claude-x");
            assertThat(body.get("temperature").asDouble()).isEqualTo(1.0);
            assertThat(body.get("max_tokens").asInt()).isEqualTo(5000);
            assertThat(body.has("provider")).isFalse();
            assertThat(body.has("response_format")).isFalse();
            assertThat(body.get("reasoning").toString()).isEqualTo("{\"effort\":\"low\"}");
            assertThat(body.get("frequency_penalty").asDouble()).isEqualTo(0.3);   // 안 바꾼 필드는 코드값
            verify(breaker, never()).decide();
            verify(breaker, never()).recordSuccess(anyLong());

            // 기본 상속(1a 규칙): 코드가 칸마다 같게 두던 필드는 일반 칸 변경을 따라간다 — 모델은 시크릿만, 나머지(라우팅·reasoning 등)는 네 칸 모두.
            // 단 시크릿 칸에 anthropic/* 모델이 번지면 런타임이 그 턴을 코드 기본 단계로 보낸다(이중 방어 — 검증기도 SECRET_SLOT_ANTHROPIC으로 거부).
            server.bodies.clear();
            chain.run("FREE", snap, true, false, MESSAGES, s -> { }, s -> { }, 1L, "T");
            assertThat(server.bodies).containsExactly(expected(FLASH, LlmCircuitBreaker.PROVIDER_AI_STUDIO, 6144));
            assertThat(PromptLabValidator.validate("FREE", snap.config(), defaults(CLAUDE_PROD, op).forMode("FREE")).errors())
                .extracting(PromptLabValidator.Issue::code).contains(PromptLabValidator.SECRET_SLOT_MODEL);
            server.bodies.clear();
            chain.run("FREE", snap, false, true, MESSAGES, s -> { }, s -> { }, 1L, "T");
            JsonNode boost = MAPPER.readTree(server.bodies.get(0));
            assertThat(boost.get("model").asText()).isEqualTo(PRO);               // 코드가 다르게 두는 필드 → 코드값
            assertThat(boost.has("provider")).isFalse();
            assertThat(boost.get("reasoning").toString()).isEqualTo("{\"effort\":\"low\"}");
            assertThat(boost.get("max_tokens").asInt()).isEqualTo(5000);
            verify(breaker, times(1)).decide();   // 서킷은 시크릿 턴(코드 기본 단계로 바뀜)에서만
        }
    }

    /** 부스트 칸만 바꾸면 일반·시크릿은 그대로 코드값(오늘 바이트). */
    @Test
    void liveConfig_boostOnly_leavesOtherSlotsAtTodaysBytes() throws Exception {
        try (LocalSseServer server = new LocalSseServer()) {
            OpenAiProperties op = props(server.baseUrl());
            ChatModelChain chain = new ChatModelChain(skippingClaude(), new OpenRouterStreamClient(op, MAPPER),
                new LlmCircuitBreaker(), defaults(CLAUDE_PROD, op));
            var snap = live("STORY", "{\"slots\":{\"BOOST\":{\"openrouter\":{\"model\":\"google/gemini-9-pro\",\"temperature\":0.5}}}}");
            chain.run("STORY", snap, false, false, MESSAGES, s -> { }, s -> { }, 1L, "T");
            chain.run("STORY", snap, true, false, MESSAGES, s -> { }, s -> { }, 1L, "T");
            assertThat(server.bodies).containsExactly(
                expected(FLASH, LlmCircuitBreaker.PROVIDER_AI_STUDIO, 8192),
                expected(FLASH, LlmCircuitBreaker.PROVIDER_AI_STUDIO, 8192));
            server.bodies.clear();
            chain.run("STORY", snap, true, true, MESSAGES, s -> { }, s -> { }, 1L, "T");   // SECRET_BOOST ← BOOST
            JsonNode sb = MAPPER.readTree(server.bodies.get(0));
            assertThat(sb.get("model").asText()).isEqualTo("google/gemini-9-pro");
            assertThat(sb.get("temperature").asDouble()).isEqualTo(0.5);
        }
    }

    @Test
    void liveConfig_claudeStage_passedExplicitly_secretStillSkips() throws Exception {
        OpenRouterStreamClient or = mock(OpenRouterStreamClient.class);
        when(or.streamCompletion(any(), any(), any(), anyLong()))
            .thenReturn(new OpenRouterStreamClient.StreamResult("{\"scenes\":[]}", null, 1, 1));
        ClaudeChatStreamClient claude = skippingClaude();
        ChatModelChain chain = new ChatModelChain(claude, or, new LlmCircuitBreaker(), defaults(CLAUDE_PROD, props("http://x")));
        var snap = live("STORY", """
            {"slots":{"NORMAL":{"claude":{"model":"claude-opus-5-5","effort":"medium"}},
                      "BOOST":{"claude":{"model":"claude-sonnet-5-5","thinking":"adaptive","effort":"high","maxTokens":4000}}}}""");

        ArgumentCaptor<ClaudeCall> call = ArgumentCaptor.forClass(ClaudeCall.class);
        chain.run("STORY", snap, false, false, MESSAGES, s -> { }, s -> { }, 1L, "T");
        chain.run("STORY", snap, false, true, MESSAGES, s -> { }, s -> { }, 1L, "T");
        chain.run("STORY", snap, true, false, MESSAGES, s -> { }, s -> { }, 1L, "T");
        chain.run("STORY", snap, true, true, MESSAGES, s -> { }, s -> { }, 1L, "T");
        ArgumentCaptor<Boolean> secret = ArgumentCaptor.forClass(Boolean.class);
        verify(claude, times(4)).tryStream(call.capture(), secret.capture(), any(), any(), any());
        assertThat(call.getAllValues()).containsExactly(
            new ClaudeCall("claude-opus-5-5", "adaptive", "medium", 8192),      // 사고·maxTokens는 코드값 상속
            new ClaudeCall("claude-sonnet-5-5", "adaptive", "high", 4000),
            null, null);                                                      // 시크릿 칸은 상속 결과에서도 Claude 없음
        assertThat(secret.getAllValues()).containsExactly(false, false, true, true);
    }

    @Test
    void claudeSuccess_skipsOpenRouterAndCircuit() throws Exception {
        OpenRouterStreamClient or = mock(OpenRouterStreamClient.class);
        ClaudeChatStreamClient claude = mock(ClaudeChatStreamClient.class);
        var ok = new OpenRouterStreamClient.StreamResult("{\"scenes\":[]}", null, 1, 1);
        when(claude.tryStream(nullable(ClaudeCall.class), anyBoolean(), any(), any(), any()))
            .thenReturn(new ClaudeChatStreamClient.Attempt(ok, true, false));
        LlmCircuitBreaker breaker = spy(new LlmCircuitBreaker());
        ChatModelChain chain = new ChatModelChain(claude, or, breaker, defaults(CLAUDE_PROD, props("http://x")));
        ChatModelChain.Outcome o = chain.run("FREE", null, false, false, MESSAGES, s -> { }, s -> { }, 1L, "T");
        assertThat(o.result()).isSameAs(ok);
        assertThat(o.provider()).isEqualTo("claude");
        verifyNoInteractions(or);
        verify(breaker, never()).decide();
    }

    @Test
    void unresolvableLiveSlots_fallBackToCodeDefaults() {
        SlotCodeDefaults d = defaults(CLAUDE_PROD, props("http://x"));
        ChatModelChain chain = new ChatModelChain(skippingClaude(), mock(OpenRouterStreamClient.class), new LlmCircuitBreaker(), d);
        // 순환 상속 — 검증기가 막지만, 런타임에 들어와도 그 턴은 코드 기본값
        var snap = live("FREE", "{\"slots\":{\"BOOST\":{\"inherit\":\"SECRET_BOOST\"},\"SECRET_BOOST\":{\"inherit\":\"BOOST\"}}}");
        assertThat(chain.effectiveSlot("FREE", snap, "BOOST")).isSameAs(d.forMode("FREE").get("BOOST"));
        assertThat(chain.resolveFailureCount()).isEqualTo(1);
        assertThat(chain.effectiveSlot("FREE", null, "NORMAL")).isSameAs(d.forMode("FREE").get("NORMAL"));
    }

    // ━━━━━━━━━━ 서킷 격리 (docs/67 §2-4) ━━━━━━━━━━

    @Test
    void circuitFailureClassification() {
        assertThat(LlmCircuitBreaker.countsAsCircuitFailure(new LlmCircuitBreaker.TtftTimeoutException(2000))).isTrue();
        for (int s : new int[]{400, 401, 402, 403, 413, 422})
            assertThat(LlmCircuitBreaker.countsAsCircuitFailure(new OpenRouterStreamClient.HttpStatusException(s, "x"))).as("%d", s).isFalse();
        for (int s : new int[]{404, 408, 429, 500, 502, 503, 504})
            assertThat(LlmCircuitBreaker.countsAsCircuitFailure(new OpenRouterStreamClient.HttpStatusException(s, "x"))).as("%d", s).isTrue();
        assertThat(LlmCircuitBreaker.countsAsCircuitFailure(new ExternalApiException("OpenRouter 연결 실패: reset"))).isTrue();
        assertThat(LlmCircuitBreaker.countsAsCircuitFailure(new IOException("broken pipe"))).isTrue();
        assertThat(LlmCircuitBreaker.countsAsCircuitFailure(
            new RuntimeException(new OpenRouterStreamClient.HttpStatusException(400, "x")))).isFalse();
        assertThat(LlmCircuitBreaker.failureKind(new OpenRouterStreamClient.HttpStatusException(404, "x"))).isEqualTo("4xx");
        assertThat(LlmCircuitBreaker.failureKind(new OpenRouterStreamClient.HttpStatusException(503, "x"))).isEqualTo("5xx");
        assertThat(LlmCircuitBreaker.failureKind(new LlmCircuitBreaker.TtftTimeoutException(1))).isEqualTo("ttft");
        assertThat(LlmCircuitBreaker.failureKind(new ExternalApiException("x"))).isEqualTo("network");
        // 원인 순환(a→b→a)에서도 끝난다
        RuntimeException a = new RuntimeException("a");
        RuntimeException b = new RuntimeException("b", a);
        a.initCause(b);
        assertThat(LlmCircuitBreaker.countsAsCircuitFailure(a)).isTrue();
    }

    /** 실제 클라이언트·로컬 서버: 4xx는 몇 번이 와도 서킷 CLOSED, 5xx·429는 예전처럼 3회에 OPEN. */
    @Test
    void http4xx_doesNotTripBreaker_5xxAnd429Do() throws Exception {
        try (LocalSseServer server = new LocalSseServer()) {
            OpenAiProperties op = props(server.baseUrl());
            OpenRouterStreamClient client = new OpenRouterStreamClient(op, MAPPER);
            for (int status : new int[]{400, 403, 422}) {
                LlmCircuitBreaker breaker = new LlmCircuitBreaker();
                ChatModelChain chain = new ChatModelChain(skippingClaude(), client, breaker, defaults(CLAUDE_PROD, op));
                server.status = status;
                server.responseBody = "{\"error\":{\"message\":\"bad model\"}}";
                for (int i = 0; i < 5; i++) {
                    ChatModelChain.Outcome o = chain.run("FREE", null, false, false, MESSAGES, s -> { }, s -> { }, 1L, "T");
                    assertThat(o.failure()).isEqualTo(ChatModelChain.Failure.FAILED);
                    assertThat(o.errorKind()).isEqualTo("4xx");
                }
                assertThat(breaker.getState()).as("%d", status).isEqualTo(LlmCircuitBreaker.State.CLOSED);
                assertThat(breaker.getConsecutiveFailures()).isZero();
            }
            for (int status : new int[]{500, 502, 429}) {
                LlmCircuitBreaker breaker = new LlmCircuitBreaker();
                ChatModelChain chain = new ChatModelChain(skippingClaude(), client, breaker, defaults(CLAUDE_PROD, op));
                server.status = status;
                for (int i = 0; i < 3; i++) chain.run("STORY", null, false, true, MESSAGES, s -> { }, s -> { }, 1L, "T");
                assertThat(breaker.getState()).as("%d", status).isEqualTo(LlmCircuitBreaker.State.OPEN);
            }
        }
    }

    /** HALF_OPEN 프로브가 4xx로 끝나면 서킷 판정 없이 프로브 슬롯만 반환 — 다음 요청이 다시 프로브한다(30초 교착 없음). */
    @Test
    void halfOpenProbe_4xx_releasesProbeWithoutVerdict() throws Exception {
        LlmCircuitBreaker breaker = new LlmCircuitBreaker();
        for (int i = 0; i < 3; i++) breaker.recordFailure(2000);
        assertThat(breaker.getState()).isEqualTo(LlmCircuitBreaker.State.OPEN);
        Field opened = LlmCircuitBreaker.class.getDeclaredField("circuitOpenedAt");
        opened.setAccessible(true);
        ((AtomicLong) opened.get(breaker)).set(System.currentTimeMillis() - 6 * 60_000L);

        OpenRouterStreamClient or = mock(OpenRouterStreamClient.class);
        when(or.streamCompletion(any(), any(), any(), anyLong()))
            .thenThrow(new OpenRouterStreamClient.HttpStatusException(400, "bad"));
        ChatModelChain chain = new ChatModelChain(skippingClaude(), or, breaker, defaults(CLAUDE_PROD, props("http://x")));
        chain.run("FREE", null, false, false, MESSAGES, s -> { }, s -> { }, 1L, "T");
        assertThat(breaker.getState()).isEqualTo(LlmCircuitBreaker.State.HALF_OPEN);
        LlmCircuitBreaker.ProviderDecision next = breaker.decide();
        assertThat(next.isPrimary()).isTrue();      // 프로브 슬롯이 풀려 있어 다시 AI Studio 프로브
        assertThat(next.ttftDeadlineMs()).isEqualTo(LlmCircuitBreaker.TTFT_DEADLINE_HALF_OPEN_MS);
    }

    /** 실험실 OpenRouter 단계의 4xx → 유저 턴 실패 대신 코드 기본 단계로 1회 재시도(오늘 바이트), 서킷은 그대로. */
    @Test
    void labStage4xx_retriesOnceWithCodeStage() throws Exception {
        try (LocalSseServer server = new LocalSseServer()) {
            OpenAiProperties op = props(server.baseUrl());
            LlmCircuitBreaker breaker = new LlmCircuitBreaker();
            OpenRouterStreamClient real = new OpenRouterStreamClient(op, MAPPER);
            OpenRouterStreamClient client = spy(real);
            java.util.concurrent.atomic.AtomicInteger n = new java.util.concurrent.atomic.AtomicInteger();
            doAnswer(inv -> {
                if (n.getAndIncrement() == 0) throw new OpenRouterStreamClient.HttpStatusException(400, "not a valid model ID");
                return inv.callRealMethod();
            }).when(client).streamCompletion(any(), any(), any(), anyLong());
            ChatModelChain chain = new ChatModelChain(skippingClaude(), client, breaker, defaults(CLAUDE_PROD, op));
            var snap = live("FREE", "{\"slots\":{\"NORMAL\":{\"openrouter\":{\"model\":\"google/gemini-typo\"}}}}");

            ChatModelChain.Outcome o = chain.run("FREE", snap, false, false, MESSAGES, s -> { }, s -> { }, 1L, "T");
            assertThat(o.ok()).isTrue();
            assertThat(o.fallbackReason()).isEqualTo("lab_4xx_code");
            assertThat(o.requestModel()).isEqualTo(FLASH);
            assertThat(server.bodies).containsExactly(expected(FLASH, LlmCircuitBreaker.PROVIDER_AI_STUDIO, 6144));
            assertThat(breaker.getConsecutiveFailures()).isZero();

            // 코드 기본 단계 자체의 4xx는 재시도하지 않는다(실패 → 보상)
            n.set(0);
            ChatModelChain.Outcome code = chain.run("FREE", null, false, false, MESSAGES, s -> { }, s -> { }, 1L, "T");
            assertThat(code.failure()).isEqualTo(ChatModelChain.Failure.FAILED);
            assertThat(code.errorKind()).isEqualTo("4xx");
        }
    }

    /** 실험실 단계의 TTFT 초과·5xx는 전역 서킷에 넣지 않는다(Vertex 재시도는 그대로). 코드 단계는 예전처럼 센다. */
    @Test
    void labStageFailures_doNotTouchBreaker() throws Exception {
        OpenRouterStreamClient or = mock(OpenRouterStreamClient.class);
        when(or.streamCompletion(any(), any(), any(), anyLong()))
            .thenThrow(new LlmCircuitBreaker.TtftTimeoutException(2000))
            .thenReturn(new OpenRouterStreamClient.StreamResult("{\"scenes\":[]}", null, 1, 1))
            .thenThrow(new OpenRouterStreamClient.HttpStatusException(503, "down"))
            .thenThrow(new LlmCircuitBreaker.TtftTimeoutException(2000))
            .thenReturn(new OpenRouterStreamClient.StreamResult("{\"scenes\":[]}", null, 1, 1));
        LlmCircuitBreaker breaker = new LlmCircuitBreaker();
        ChatModelChain chain = new ChatModelChain(skippingClaude(), or, breaker, defaults(CLAUDE_PROD, props("http://x")));
        var snap = live("FREE", "{\"slots\":{\"NORMAL\":{\"openrouter\":{\"reasoningEffort\":\"low\"}}}}");

        assertThat(chain.run("FREE", snap, false, false, MESSAGES, s -> { }, s -> { }, 1L, "T").fallbackReason()).isEqualTo("ttft_vertex");
        assertThat(chain.run("FREE", snap, false, false, MESSAGES, s -> { }, s -> { }, 1L, "T").errorKind()).isEqualTo("5xx");
        assertThat(breaker.getConsecutiveFailures()).isZero();
        chain.run("FREE", null, false, false, MESSAGES, s -> { }, s -> { }, 1L, "T");   // 코드 단계 TTFT → 센다
        assertThat(breaker.getConsecutiveFailures()).isEqualTo(1);
    }

    @Test
    void fallbackFailure_reportsFallbackFailed() throws Exception {
        OpenRouterStreamClient or = mock(OpenRouterStreamClient.class);
        when(or.streamCompletion(any(), any(), any(), anyLong()))
            .thenThrow(new LlmCircuitBreaker.TtftTimeoutException(2000))
            .thenThrow(new OpenRouterStreamClient.HttpStatusException(503, "down"));
        ChatModelChain chain = new ChatModelChain(skippingClaude(), or, new LlmCircuitBreaker(), defaults(CLAUDE_PROD, props("http://x")));
        ChatModelChain.Outcome o = chain.run("FREE", null, false, false, MESSAGES, s -> { }, s -> { }, 1L, "T");
        assertThat(o.failure()).isEqualTo(ChatModelChain.Failure.FALLBACK_FAILED);
        assertThat(o.errorKind()).isEqualTo("5xx");
    }
    // ━━━━━━━━━━ [1단계 수리] 킬 스위치 · 시크릿 허용 목록(런타임) · Vertex 4xx 강등 ━━━━━━━━━━

    /** 킬 스위치(prompt-lab.runtime.enabled=false): 라이브 스냅샷이 넘어와도 순수 코드 기본값 = 오늘 바이트, 버전 0. */
    @Test
    void killSwitch_ignoresLiveSnapshot_sendsTodaysBytes() throws Exception {
        try (LocalSseServer server = new LocalSseServer()) {
            OpenAiProperties op = props(server.baseUrl());
            java.util.concurrent.atomic.AtomicBoolean enabled = new java.util.concurrent.atomic.AtomicBoolean(false);
            ClaudeChatStreamClient claude = skippingClaude();
            ChatModelChain chain = new ChatModelChain(claude, new OpenRouterStreamClient(op, MAPPER), new LlmCircuitBreaker(),
                defaults(CLAUDE_PROD, op), null, null, enabled::get);
            var snap = live("FREE", "{\"slots\":{\"NORMAL\":{\"claude\":{\"effort\":\"high\"},\"openrouter\":{\"temperature\":0.2,\"maxTokens\":3000}}}}");
            ChatModelChain.Outcome o = chain.run("FREE", snap, false, false, MESSAGES, s -> { }, s -> { }, 1L, "T");
            assertThat(o.versionNo()).isZero();
            assertThat(server.bodies).containsExactly(expected(FLASH, LlmCircuitBreaker.PROVIDER_AI_STUDIO, 6144));
            verify(claude).tryStream(eq(new ClaudeCall("claude-sonnet-5-5", "adaptive", "low", 6144)), eq(false), any(), any(), any());
            // 켜면 라이브 칸 값
            enabled.set(true);
            server.bodies.clear();
            assertThat(chain.run("FREE", snap, false, false, MESSAGES, s -> { }, s -> { }, 1L, "T").versionNo()).isEqualTo(7);
            assertThat(MAPPER.readTree(server.bodies.get(0)).get("max_tokens").asInt()).isEqualTo(3000);
        }
    }

    /** 시크릿 칸 실험실 단계가 허용 목록 밖(메타 라우터)이면 그 턴은 코드 기본 단계 — 검증기를 우회한 설정이 들어와도(이중 방어). */
    @Test
    void secretSlot_modelOutsideAllowlist_usesCodeStage_metaRouterIncluded() throws Exception {
        try (LocalSseServer server = new LocalSseServer()) {
            OpenAiProperties op = props(server.baseUrl());
            ChatModelChain chain = new ChatModelChain(skippingClaude(), new OpenRouterStreamClient(op, MAPPER),
                new LlmCircuitBreaker(), defaults(CLAUDE_PROD, op));
            var auto = live("STORY", "{\"slots\":{\"SECRET\":{\"openrouter\":{\"model\":\"openrouter/auto\",\"routing\":\"openrouter_auto\"}}}}");
            chain.run("STORY", auto, true, false, MESSAGES, s -> { }, s -> { }, 1L, "T");
            assertThat(server.bodies).containsExactly(expected(FLASH, LlmCircuitBreaker.PROVIDER_AI_STUDIO, 8192));
            // 허용 목록 안(google/)이면 실험실 값 그대로
            server.bodies.clear();
            var google = live("STORY", "{\"slots\":{\"SECRET\":{\"openrouter\":{\"model\":\"google/gemini-9\",\"routing\":\"openrouter_auto\"}}}}");
            chain.run("STORY", google, true, false, MESSAGES, s -> { }, s -> { }, 1L, "T");
            assertThat(MAPPER.readTree(server.bodies.get(0)).get("model").asText()).isEqualTo("google/gemini-9");
            // 설정값 허용 목록이 비면 시크릿 칸 실험실 모델은 모두 코드 기본 단계
            server.bodies.clear();
            SlotCodeDefaults none = new SlotCodeDefaults(CLAUDE_PROD, new BoostModeResolver(op), "");
            new ChatModelChain(skippingClaude(), new OpenRouterStreamClient(op, MAPPER), new LlmCircuitBreaker(), none)
                .run("STORY", google, true, false, MESSAGES, s -> { }, s -> { }, 1L, "T");
            assertThat(server.bodies).containsExactly(expected(FLASH, LlmCircuitBreaker.PROVIDER_AI_STUDIO, 8192));
        }
    }

    /** 실험실 단계: AI Studio TTFT 초과 → Vertex 재시도가 4xx로 끝나도 코드 기본 단계로 1회 더(리뷰 하-10). 코드 단계는 예전처럼 실패. */
    @Test
    void labStage_vertexRetry4xx_retriesOnceWithCodeStage() throws Exception {
        OpenRouterStreamClient or = mock(OpenRouterStreamClient.class);
        var ok = new OpenRouterStreamClient.StreamResult("{\"scenes\":[]}", null, 1, 1);
        when(or.streamCompletion(any(), any(), any(), anyLong()))
            .thenThrow(new LlmCircuitBreaker.TtftTimeoutException(2000))
            .thenThrow(new OpenRouterStreamClient.HttpStatusException(404, "No endpoints found"))
            .thenReturn(ok);
        ChatModelChain chain = new ChatModelChain(skippingClaude(), or, new LlmCircuitBreaker(), defaults(CLAUDE_PROD, props("http://x")));
        var snap = live("FREE", "{\"slots\":{\"NORMAL\":{\"openrouter\":{\"model\":\"google/gemini-preview-x\",\"reasoningEffort\":\"low\"}}}}");
        ChatModelChain.Outcome o = chain.run("FREE", snap, false, false, MESSAGES, s -> { }, s -> { }, 1L, "T");
        assertThat(o.ok()).isTrue();
        assertThat(o.fallbackReason()).isEqualTo("ttft_vertex+lab_4xx_code");
        assertThat(o.requestModel()).isEqualTo(FLASH);
        ArgumentCaptor<com.spring.aichat.dto.openai.OpenAiChatRequest> reqs = ArgumentCaptor.forClass(com.spring.aichat.dto.openai.OpenAiChatRequest.class);
        verify(or, times(3)).streamCompletion(reqs.capture(), any(), any(), anyLong());
        assertThat(reqs.getAllValues()).extracting(com.spring.aichat.dto.openai.OpenAiChatRequest::model)
            .containsExactly("google/gemini-preview-x", "google/gemini-preview-x", FLASH);

        // 코드 기본 단계의 Vertex 4xx는 예전처럼 FALLBACK_FAILED(재시도 없음)
        OpenRouterStreamClient or2 = mock(OpenRouterStreamClient.class);
        when(or2.streamCompletion(any(), any(), any(), anyLong()))
            .thenThrow(new LlmCircuitBreaker.TtftTimeoutException(2000))
            .thenThrow(new OpenRouterStreamClient.HttpStatusException(404, "No endpoints found"));
        ChatModelChain code = new ChatModelChain(skippingClaude(), or2, new LlmCircuitBreaker(), defaults(CLAUDE_PROD, props("http://x")));
        assertThat(code.run("FREE", null, false, false, MESSAGES, s -> { }, s -> { }, 1L, "T").failure())
            .isEqualTo(ChatModelChain.Failure.FALLBACK_FAILED);
        verify(or2, times(2)).streamCompletion(any(), any(), any(), anyLong());
    }
}
