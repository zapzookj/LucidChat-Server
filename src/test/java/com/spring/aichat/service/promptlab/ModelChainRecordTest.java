package com.spring.aichat.service.promptlab;

import com.spring.aichat.dto.openai.OpenAiMessage;
import com.spring.aichat.external.ClaudeChatStreamClient;
import com.spring.aichat.external.ClaudeChatStreamClient.ClaudeCall;
import com.spring.aichat.external.ClaudeCooldownKeyTestAccess;
import com.spring.aichat.external.LlmCircuitBreaker;
import com.spring.aichat.external.OpenRouterStreamClient;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;

import static com.spring.aichat.service.promptlab.ModelChainRequestIdentityTest.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * [프롬프트 실험실 1c] 체인 결과 → 실행 기록 메타: 모드·Claude 실패 사유(시도 후 실패 / 쿨다운 건너뜀만 — 키 없음·시크릿은 폴백 아님)·지연,
 * 서비스가 넘긴 파싱 결과와 함께 기록기로 간다.
 */
class ModelChainRecordTest {

    private static final List<OpenAiMessage> MSGS = List.of(OpenAiMessage.user("u"));

    private ChatModelChain chain(ClaudeChatStreamClient claude, PromptLabRunRecorder rec) throws Exception {
        OpenRouterStreamClient or = mock(OpenRouterStreamClient.class);
        when(or.streamCompletion(any(), any(), any(), anyLong()))
            .thenReturn(new OpenRouterStreamClient.StreamResult("{\"scenes\":[]}", null, 5, 6, "m", 10, 2, 3, "stop"));
        return new ChatModelChain(claude, or, new LlmCircuitBreaker(), defaults(CLAUDE_PROD, props("http://x")), rec);
    }

    @Test
    void claudeFailureReason_latency_mode_flowIntoRecord() throws Exception {
        ClaudeChatStreamClient claude = mock(ClaudeChatStreamClient.class);
        when(claude.tryStream(nullable(ClaudeCall.class), anyBoolean(), any(), any(), any()))
            .thenReturn(new ClaudeChatStreamClient.Attempt(null, false, false, ClaudeChatStreamClient.FAIL_NON_JSON));
        PromptLabRunRecorder rec = mock(PromptLabRunRecorder.class);
        ChatModelChain c = chain(claude, rec);

        ChatModelChain.Outcome o = c.run("STORY", null, false, false, MSGS, s -> { }, s -> { }, 1L, "V2");
        assertThat(o.ok()).isTrue();
        assertThat(o.mode()).isEqualTo("STORY");
        assertThat(o.claudeFailure()).isEqualTo("non_json");
        assertThat(o.fallbackReason()).isEqualTo("claude_failed");
        assertThat(o.latencyMs()).isGreaterThanOrEqualTo(0);
        assertThat(o.result().inputTokens()).isEqualTo(10);
        c.record(o, false);
        verify(rec).recordLive(o, false);
        assertThat(PromptLabRunRecorder.fallbackReason(o.claudeFailure(), o.fallbackReason())).isEqualTo("claude:non_json");

        // 시크릿 턴: Claude는 SKIPPED(사유 skipped) → 폴백 아님
        ClaudeChatStreamClient real = new ClaudeChatStreamClient(ClaudeCooldownKeyTestAccess.props());
        ChatModelChain.Outcome secret = chain(real, rec).run("FREE", null, true, false, MSGS, s -> { }, s -> { }, 1L, "V1");
        assertThat(secret.claudeFailure()).isNull();
        assertThat(secret.fallbackReason()).isNull();

        // 쿨다운 중 건너뜀 → 칸 입장에선 폴백(사유 cooldown)
        ClaudeCall code = real.codeCall(false, 6144);
        ClaudeCooldownKeyTestAccess.coolDown(real, code);
        ChatModelChain.Outcome cooled = chain(real, rec).run("FREE", null, false, false, MSGS, s -> { }, s -> { }, 1L, "V1");
        assertThat(cooled.claudeFailure()).isEqualTo(ClaudeChatStreamClient.FAIL_COOLDOWN);
        assertThat(cooled.claudeAttempted()).isFalse();
        assertThat(PromptLabRunRecorder.fallbackReason(cooled.claudeFailure(), cooled.fallbackReason())).isEqualTo("claude:cooldown");
    }
}
