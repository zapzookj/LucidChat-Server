package com.spring.aichat.external;

import com.anthropic.client.AnthropicClient;
import com.anthropic.models.messages.MessageCreateParams;
import com.anthropic.models.messages.StopReason;
import com.spring.aichat.dto.openai.OpenAiMessage;
import com.spring.aichat.external.ClaudeChatStreamClient.ClaudeCall;
import com.spring.aichat.external.ClaudeChatStreamClient.CooldownKey;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * [프롬프트 실험실 1c] Claude 시험 경로 — 쿨다운을 읽지도 쓰지도 않는다(쿨다운 중인 키도 호출하고, 실패해도 쿨다운·연속 횟수 불변).
 * 운영 경로의 실패 사유 코드(실행 기록용)와 usage 메타. 네트워크 없음(SDK 클라이언트를 목으로 바꾼다).
 */
class ClaudeTestPathTest {

    private static final List<OpenAiMessage> MSGS = List.of(OpenAiMessage.system("s"), OpenAiMessage.user("u"));

    @Test
    void testStream_ignoresAndDoesNotRecordCooldowns() {
        ClaudeChatStreamClient c = new ClaudeChatStreamClient(ClaudeCooldownKeyTest.PROPS);
        AnthropicClient sdk = mock(AnthropicClient.class, RETURNS_DEEP_STUBS);
        when(sdk.messages().createStreaming(any(MessageCreateParams.class))).thenThrow(new IllegalStateException("boom"));
        ReflectionTestUtils.setField(c, "client", sdk);

        ClaudeCall call = c.codeCall(false, 6144);
        CooldownKey key = call.cooldownKey();
        c.classifyFailure(new RuntimeException("reset"), call.model(), key);     // 운영 경로가 쌓은 30초 쿨다운
        long until = c.cooldownStatuses().get(0).skipUntilEpochMs();

        // 운영 경로: 쿨다운 중이면 호출 전에 건너뛰고 사유 "cooldown"
        ClaudeChatStreamClient.Attempt live = c.tryStream(call, false, MSGS, s -> { }, s -> { });
        assertThat(ClaudeChatStreamClient.wasSkipped(live)).isTrue();
        assertThat(live.failureReason()).isEqualTo(ClaudeChatStreamClient.FAIL_COOLDOWN);
        verify(sdk.messages(), never()).createStreaming(any(MessageCreateParams.class));

        // 시험 경로: 쿨다운 중이어도 실제로 호출하고, 실패해도 쿨다운·연속 횟수를 바꾸지 않는다
        ClaudeChatStreamClient.TestResult t = c.testStream(call, MSGS, 5_000);
        assertThat(t.completed()).isFalse();
        assertThat(t.failureReason()).isEqualTo(ClaudeChatStreamClient.FAIL_STREAM);
        verify(sdk.messages(), times(1)).createStreaming(any(MessageCreateParams.class));
        assertThat(c.cooldownStatuses()).singleElement().satisfies(s -> {
            assertThat(s.skipUntilEpochMs()).isEqualTo(until);
            assertThat(s.badRequestStreak()).isZero();
        });
        // 다른 키(실험 칸)도 시험 실패로 쿨다운이 생기지 않는다
        c.testStream(new ClaudeCall("claude-opus-5-5", null, "high", 6144), MSGS, 5_000);
        assertThat(c.cooldownStatuses()).hasSize(1);
    }

    @Test
    void failureCodes_andUnusableCodes_andUsageMeta() {
        assertThat(ClaudeChatStreamClient.failureCode(new RuntimeException("x"))).isEqualTo(ClaudeChatStreamClient.FAIL_STREAM);
        var end = new ClaudeChatStreamClient.End(StopReason.REFUSAL, "", "claude-sonnet-5-5", 1200L, 40L, 900L);
        assertThat(ClaudeChatStreamClient.unusableCode(end, "{}")).isEqualTo(ClaudeChatStreamClient.FAIL_REFUSAL);
        assertThat(ClaudeChatStreamClient.unusableCode(new ClaudeChatStreamClient.End(null, ""), "{}"))
            .isEqualTo(ClaudeChatStreamClient.FAIL_PARTIAL);
        assertThat(ClaudeChatStreamClient.unusableCode(new ClaudeChatStreamClient.End(StopReason.MAX_TOKENS, ""), "{"))
            .isEqualTo(ClaudeChatStreamClient.FAIL_MAX_TOKENS);
        assertThat(ClaudeChatStreamClient.unusableCode(new ClaudeChatStreamClient.End(StopReason.END_TURN, ""), "산문"))
            .isEqualTo(ClaudeChatStreamClient.FAIL_NON_JSON);
        assertThat(ClaudeChatStreamClient.unusableCode(new ClaudeChatStreamClient.End(StopReason.END_TURN, ""), "{\"scenes\":[]}"))
            .isNull();
        var r = new ClaudeChatStreamClient.End(StopReason.END_TURN, "", "claude-sonnet-5-5", 1200L, 40L, 900L)
            .toResult("{\"scenes\":[]}", 300, 500);
        assertThat(r.responseModel()).isEqualTo("claude-sonnet-5-5");
        assertThat(r.inputTokens()).isEqualTo(1200);
        assertThat(r.outputTokens()).isEqualTo(40);
        assertThat(r.cachedTokens()).isEqualTo(900);
        assertThat(r.stopReason()).isEqualTo("end_turn");
        // 기존 4인자 생성자 = 메타 없음
        assertThat(new OpenRouterStreamClient.StreamResult("x", null, 1, 2).inputTokens()).isNull();
    }
}
