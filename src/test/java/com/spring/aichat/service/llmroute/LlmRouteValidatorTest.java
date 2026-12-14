package com.spring.aichat.service.llmroute;

import com.spring.aichat.service.llmroute.LlmRouteConfig.Step;
import com.spring.aichat.service.llmroute.LlmRouteValidator.Availability;
import com.spring.aichat.service.promptlab.SecretModelPolicy;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class LlmRouteValidatorTest {

    static final Availability ALL = new Availability(true, true, true);

    static List<String> codes(Map<String, List<Step>> routes, Availability av) {
        return LlmRouteValidator.validate(new LlmRouteConfig(routes), av, SecretModelPolicy.DEFAULT).stream()
            .map(LlmRouteValidator.Issue::code).toList();
    }

    @Test
    void validThreeRanks() {
        assertThat(codes(Map.of("FREE.NORMAL", List.of(new Step("claude", "claude-sonnet-5-5", null),
            new Step("GOOGLE", "gemini-3-flash-preview", "LOW"), new Step("OPENROUTER", "google/gemini-3-flash-preview", null))), ALL))
            .isEmpty();
        assertThat(codes(Map.of(), ALL)).isEmpty();
    }

    @Test
    void blocksBadConfigs() {
        assertThat(codes(Map.of("NOPE.X", List.of(new Step("GOOGLE", "gemini-3-flash-preview", null))), ALL)).containsExactly("UNKNOWN_POINT");
        assertThat(codes(Map.of("FREE.SECRET", List.of(new Step("CLAUDE", "claude-sonnet-5-5", null))), ALL)).contains("SECRET_NO_CLAUDE");
        assertThat(codes(Map.of("FREE.SECRET", List.of(new Step("OPENROUTER", "anthropic/claude-sonnet-5.5", null))), ALL))
            .contains("SECRET_MODEL_NOT_ALLOWED");
        assertThat(codes(Map.of("FREE.NORMAL", List.of(new Step("GOOGLE", "gemini-3-flash-preview", null))),
            new Availability(true, false, true))).containsExactly("PROVIDER_KEY_MISSING");
        assertThat(codes(Map.of("FREE.NORMAL", List.of(new Step("GOOGLE", "google/gemini-3-flash-preview", null))), ALL))
            .contains("MODEL_PROVIDER_MISMATCH");
        assertThat(codes(Map.of("FREE.NORMAL", List.of(new Step("OPENROUTER", "gemini-3-flash-preview", null))), ALL))
            .contains("MODEL_PROVIDER_MISMATCH");
        assertThat(codes(Map.of("FREE.NORMAL", List.of(new Step("GOOGLE", "", null))), ALL)).containsExactly("MODEL_REQUIRED");
        assertThat(codes(Map.of("FREE.NORMAL", List.of(new Step("GOOGLE", "gemini-3-flash-preview", "ultra"))), ALL)).contains("THINKING_LEVEL");
        assertThat(codes(Map.of("FREE.NORMAL", List.of(new Step("GOOGLE", "gemini-3-flash-preview", null),
            new Step("GOOGLE", "gemini-3-flash-preview", null))), ALL)).contains("DUPLICATE_STEP");
        Step s = new Step("GOOGLE", "gemini-3-flash-preview", null);
        assertThat(codes(Map.of("FREE.NORMAL", List.of(s, new Step("GOOGLE", "a-1", null), new Step("GOOGLE", "b-1", null),
            new Step("GOOGLE", "c-1", null))), ALL)).contains("TOO_MANY_STEPS");
    }

    @Test
    void statsBucketsRollOver() {
        LlmRouteStats st = new LlmRouteStats();
        long t0 = 1_000L * 3_600_000L;
        st.record("FREE.NORMAL", 1, t0);
        st.record("FREE.NORMAL", 2, t0 + 3_600_000L);
        st.record("FREE.NORMAL", 0, t0 + 2 * 3_600_000L);
        LlmRouteStats.Row r = st.snapshot(t0 + 2 * 3_600_000L).get("FREE.NORMAL");
        assertThat(List.of(r.calls(), r.rank1(), r.rank2(), r.failed())).containsExactly(3L, 1L, 1L, 1L);
        assertThat(st.snapshot(t0 + 25 * 3_600_000L).get("FREE.NORMAL").calls()).isEqualTo(1);   // 24시간 지난 버킷은 빠진다
    }
}
