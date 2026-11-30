package com.spring.aichat.external;

import com.anthropic.errors.AnthropicServiceException;
import com.spring.aichat.config.ClaudeConsoleProperties;
import com.spring.aichat.dto.openai.OpenAiMessage;
import com.spring.aichat.external.ClaudeChatStreamClient.ClaudeCall;
import com.spring.aichat.external.ClaudeChatStreamClient.CooldownKey;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * [프롬프트 실험실 1b · docs/67 §2-4] Claude 쿨다운 키 = (모델, 사고·effort). 예전 슬롯 0/1 대신.
 * 네트워크 없음 — 키는 가짜(클라이언트 객체만 만든다), 쿨다운 중인 키는 호출 전에 SKIPPED.
 */
class ClaudeCooldownKeyTest {

    static final ClaudeConsoleProperties PROPS =
        new ClaudeConsoleProperties("not-a-real-key", "claude-sonnet-5-5", "claude-haiku-5-5", "low", "medium", null, null, null);

    @Test
    void codePath_keysMatchOldSlots() {
        ClaudeChatStreamClient c = new ClaudeChatStreamClient(PROPS);
        // 예전 슬롯 0(일반)은 V1(6144)·V2(8192)가 공유했다 — maxTokens는 키에 없다
        assertThat(c.codeCall(false, 6144).cooldownKey()).isEqualTo(c.codeCall(false, 8192).cooldownKey());
        // 예전 슬롯 1(부스트)은 별도 — 부스트 모델이 다르면 키도 다르다
        assertThat(c.codeCall(true, 6144).cooldownKey()).isNotEqualTo(c.codeCall(false, 6144).cooldownKey());
        assertThat(c.codeCall(false, 6144).cooldownKey().toString()).isEqualTo("claude-sonnet-5-5#thinking=adaptive,effort=low");
        // 운영 현행(부스트 공란): 부스트는 Claude 호출이 없다
        assertThat(new ClaudeChatStreamClient(new ClaudeConsoleProperties("k", null, null, null, null, null, null, null))
            .codeCall(true, 6144)).isNull();
    }

    @Test
    void cooldown_isPerModelAndParams_andResettable() {
        ClaudeChatStreamClient c = new ClaudeChatStreamClient(PROPS);
        CooldownKey normal = c.codeCall(false, 6144).cooldownKey();
        CooldownKey otherModel = new ClaudeCall("claude-opus-5-5", null, "low", 6144).cooldownKey();
        CooldownKey otherEffort = new ClaudeCall("claude-sonnet-5-5", null, "high", 6144).cooldownKey();
        long now = System.currentTimeMillis();

        c.classifyFailure(new RuntimeException("connection reset"), "claude-sonnet-5-5", normal);   // 30초 오류 쿨다운
        assertThat(c.isCoolingDown(normal, now)).isTrue();
        assertThat(c.isCoolingDown(otherModel, now)).isFalse();
        assertThat(c.isCoolingDown(otherEffort, now)).isFalse();
        assertThat(c.cooldownStatuses()).singleElement().satisfies(s -> {
            assertThat(s.key()).isEqualTo(normal.toString());
            assertThat(s.remainingMs()).isBetween(25_000L, 30_000L);
        });

        // 쿨다운 중인 키는 네트워크 전에 건너뛴다(같은 모델이라도 effort가 다른 칸은 영향 없음 — 여기선 호출하지 않는다)
        ClaudeChatStreamClient.Attempt a = c.tryStream(c.codeCall(false, 8192), false,
            List.of(OpenAiMessage.user("x")), s -> { }, s -> { });
        assertThat(ClaudeChatStreamClient.wasSkipped(a)).isTrue();

        // 시크릿·칸에 Claude 없음도 건너뜀(실제 클라이언트의 SKIPPED 동일성 확인)
        assertThat(ClaudeChatStreamClient.wasSkipped(c.tryStream(new ClaudeCall("claude-opus-5-5", null, "low", 1), true,
            List.of(OpenAiMessage.user("x")), s -> { }, s -> { }))).isTrue();
        assertThat(ClaudeChatStreamClient.wasSkipped(c.tryStream(null, false,
            List.of(OpenAiMessage.user("x")), s -> { }, s -> { }))).isTrue();
        assertThat(ClaudeChatStreamClient.wasSkipped(new ClaudeChatStreamClient.Attempt(null, false, false))).isFalse();

        c.resetCooldowns(List.of(normal));
        assertThat(c.isCoolingDown(normal, System.currentTimeMillis())).isFalse();
        assertThat(c.cooldownStatuses()).isEmpty();
    }

    @Test
    void badRequestStreak_isPerKey_thirdInARowCoolsLong() {
        ClaudeChatStreamClient c = new ClaudeChatStreamClient(PROPS);
        CooldownKey a = new ClaudeCall("claude-bad-id", null, "low", 6144).cooldownKey();
        CooldownKey b = c.codeCall(false, 6144).cooldownKey();
        AnthropicServiceException bad = mock(AnthropicServiceException.class);
        when(bad.statusCode()).thenReturn(404);
        when(bad.getMessage()).thenReturn("model not found");

        c.classifyFailure(bad, "claude-bad-id", a);
        c.classifyFailure(bad, "claude-bad-id", a);
        c.classifyFailure(bad, "claude-sonnet-5-5", b);   // 다른 키의 오류는 a의 연속 횟수에 안 섞인다
        long now = System.currentTimeMillis();
        assertThat(c.isCoolingDown(a, now)).isFalse();
        c.classifyFailure(bad, "claude-bad-id", a);       // a 3연속 → 600초
        assertThat(c.isCoolingDown(a, System.currentTimeMillis())).isTrue();
        assertThat(c.isCoolingDown(b, System.currentTimeMillis())).isFalse();
        assertThat(c.cooldownStatuses()).filteredOn(s -> s.key().equals(a.toString())).singleElement()
            .satisfies(s -> assertThat(s.remainingMs()).isGreaterThan(590_000L));
        assertThat(c.cooldownStatuses()).filteredOn(s -> s.key().equals(b.toString())).singleElement()
            .satisfies(s -> assertThat(s.badRequestStreak()).isEqualTo(1));
    }
    /** [프롬프트 실험실 1단계 수리 · 리뷰 하-6] 실험실 칸 키의 401·403은 그 키만 막는다 — 코드 기본 키의 401·403·크레딧은 예전처럼 키 단위. */
    @Test
    void authFailure_onLabKey_coolsOnlyThatKey_onCodeKey_blocksWholeApiKey() {
        AnthropicServiceException forbidden = mock(AnthropicServiceException.class);
        when(forbidden.statusCode()).thenReturn(403);
        when(forbidden.getMessage()).thenReturn("permission_error: model not available for this organization");

        ClaudeChatStreamClient c = new ClaudeChatStreamClient(PROPS);
        CooldownKey lab = new ClaudeCall("claude-opus-9", null, "high", 6144).cooldownKey();
        CooldownKey code = c.codeCall(false, 6144).cooldownKey();
        assertThat(c.isCodeDefaultKey(code)).isTrue();
        assertThat(c.isCodeDefaultKey(c.codeCall(true, 8192).cooldownKey())).isTrue();
        assertThat(c.isCodeDefaultKey(lab)).isFalse();

        assertThat(c.classifyFailure(forbidden, "claude-opus-9", lab)).isEqualTo(ClaudeChatStreamClient.FAIL_AUTH);
        assertThat(c.keyCooldownRemainingMs()).isZero();                                  // 키 전체는 살아 있다
        assertThat(c.isCoolingDown(lab, System.currentTimeMillis())).isTrue();            // 그 실험실 키만 600초
        assertThat(c.isCoolingDown(code, System.currentTimeMillis())).isFalse();
        assertThat(c.cooldownStatuses()).filteredOn(st -> st.key().equals(lab.toString())).singleElement()
            .satisfies(st -> assertThat(st.remainingMs()).isGreaterThan(590_000L));

        // 코드 기본 키의 403 = 예전처럼 키 단위 차단
        c.classifyFailure(forbidden, "claude-sonnet-5-5", code);
        assertThat(c.keyCooldownRemainingMs()).isGreaterThan(590_000L);

        // 크레딧 소진은 실험실 키여도 키 단위(조직 전체 상태)
        AnthropicServiceException credit = mock(AnthropicServiceException.class);
        when(credit.statusCode()).thenReturn(402);
        when(credit.getMessage()).thenReturn("billing");
        ClaudeChatStreamClient c2 = new ClaudeChatStreamClient(PROPS);
        c2.classifyFailure(credit, "claude-opus-9", lab);
        assertThat(c2.keyCooldownRemainingMs()).isGreaterThan(590_000L);
    }
}
