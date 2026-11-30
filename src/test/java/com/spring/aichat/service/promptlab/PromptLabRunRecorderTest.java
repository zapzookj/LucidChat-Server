package com.spring.aichat.service.promptlab;

import com.spring.aichat.domain.promptlab.PromptLabRunRepository;
import com.spring.aichat.external.OpenRouterStreamClient.StreamResult;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ParameterizedPreparedStatementSetter;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** [프롬프트 실험실 1c] 실행 기록기 — 유한 큐(넘치면 버림·예외 없음), 배치 insert, 실패 격리, 라이브 턴 매핑, 14일 보존. */
class PromptLabRunRecorderTest {

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final PromptLabRunRepository repo = mock(PromptLabRunRepository.class);

    static ChatModelChain.Outcome outcome(StreamResult r, ChatModelChain.Failure f, String provider, String fallback,
                                          String errorKind, String claudeFailure) {
        return new ChatModelChain.Outcome(r, f, "NORMAL", 4, provider, "google/gemini-3-flash-preview", claudeFailure != null,
            fallback, errorKind, null).finish("FREE", claudeFailure, 1234);
    }

    @SuppressWarnings("unchecked")
    private List<PromptLabRunRecorder.RunRow> insertedRows() {
        ArgumentCaptor<Collection<PromptLabRunRecorder.RunRow>> rows = ArgumentCaptor.forClass(Collection.class);
        verify(jdbc, atLeastOnce()).batchUpdate(eq(PromptLabRunRecorder.INSERT_SQL), rows.capture(), anyInt(),
            any(ParameterizedPreparedStatementSetter.class));
        return rows.getAllValues().stream().flatMap(Collection::stream).toList();
    }

    @Test
    void overflow_dropsAndCounts_neverThrows() {
        PromptLabRunRecorder r = new PromptLabRunRecorder(jdbc, repo, 3, false);
        StreamResult ok = new StreamResult("{\"scenes\":[]}", null, 10, 20);
        for (int i = 0; i < 5; i++) {
            ChatModelChain.Outcome o = outcome(ok, ChatModelChain.Failure.NONE, "openrouter", null, null, null);
            assertThatCode(() -> r.recordLive(o, true)).doesNotThrowAnyException();
        }
        assertThat(r.stats().queued()).isEqualTo(3);
        assertThat(r.stats().enqueued()).isEqualTo(3);
        assertThat(r.stats().dropped()).isEqualTo(2);
        assertThat(r.enqueue(null)).isFalse();
        // 기록기 결함(이상한 결과)도 던지지 않는다
        assertThatCode(() -> r.recordLive(null, null)).doesNotThrowAnyException();
        ChatModelChain chain = new ChatModelChain(null, null, null, null, r);
        assertThatCode(() -> chain.record(null, true)).doesNotThrowAnyException();
        PromptLabRunRecorder broken = mock(PromptLabRunRecorder.class);
        doThrow(new IllegalStateException("boom")).when(broken).recordLive(any(), any());
        assertThatCode(() -> new ChatModelChain(null, null, null, null, broken)
            .record(outcome(ok, ChatModelChain.Failure.NONE, "openrouter", null, null, null), true)).doesNotThrowAnyException();
    }

    @Test
    void flush_batchesAndIsolatesDbFailure() {
        PromptLabRunRecorder r = new PromptLabRunRecorder(jdbc, repo, 2000, false);
        StreamResult ok = new StreamResult("{}", null, 10, 20);
        for (int i = 0; i < 1200; i++) r.recordLive(outcome(ok, ChatModelChain.Failure.NONE, "openrouter", null, null, null), true);
        assertThat(r.flush()).isEqualTo(1200);
        verify(jdbc, times(3)).batchUpdate(eq(PromptLabRunRecorder.INSERT_SQL), anyCollection(), anyInt(),
            any(ParameterizedPreparedStatementSetter.class));   // 500 + 500 + 200
        assertThat(r.stats().written()).isEqualTo(1200);

        doThrow(new org.springframework.dao.DataAccessResourceFailureException("db down")).when(jdbc)
            .batchUpdate(anyString(), anyCollection(), anyInt(), any(ParameterizedPreparedStatementSetter.class));
        r.recordLive(outcome(ok, ChatModelChain.Failure.NONE, "openrouter", null, null, null), true);
        assertThatCode(r::flush).doesNotThrowAnyException();
        assertThat(r.stats().failed()).isEqualTo(1);
        assertThat(r.stats().queued()).isZero();
    }

    @Test
    void liveRow_mapping_tokens_fallbackReason_parse_noBody() {
        PromptLabRunRecorder r = new PromptLabRunRecorder(jdbc, repo, 100, false);
        StreamResult meta = new StreamResult("{}", null, 10, 20, "google/gemini-3-flash-preview-001", 1000, 300, 600, "stop");
        // Claude 거절 → OpenRouter 성공, 파싱 실패
        r.recordLive(outcome(meta, ChatModelChain.Failure.NONE, "openrouter", "claude_failed", null, "refusal"), false);
        // Claude 쿨다운 건너뜀 + AI Studio TTFT → Vertex, 성공
        r.recordLive(outcome(meta, ChatModelChain.Failure.NONE, "openrouter", "ttft_vertex", null, "cooldown"), true);
        // LLM 실패(파싱 전)
        r.recordLive(outcome(null, ChatModelChain.Failure.FAILED, "openrouter", null, "5xx", null), null);
        r.flush();
        List<PromptLabRunRecorder.RunRow> rows = insertedRows();
        assertThat(rows).hasSize(3);

        PromptLabRunRecorder.RunRow a = rows.get(0);
        assertThat(a.kind()).isEqualTo("LIVE");
        assertThat(a.mode()).isEqualTo("FREE");
        assertThat(a.slot()).isEqualTo("NORMAL");
        assertThat(a.versionNo()).isEqualTo(4);
        assertThat(a.fallbackUsed()).isTrue();
        assertThat(a.fallbackReason()).isEqualTo("claude:refusal");
        assertThat(a.success()).isFalse();
        assertThat(a.errorKind()).isEqualTo(PromptLabRunRecorder.ERROR_PARSE);
        assertThat(a.responseModel()).isEqualTo("google/gemini-3-flash-preview-001");
        assertThat(a.inputTokens()).isEqualTo(1000);
        assertThat(a.outputTokens()).isEqualTo(300);
        assertThat(a.cachedTokens()).isEqualTo(600);
        assertThat(a.latencyMs()).isEqualTo(1234);
        assertThat(a.stopReason()).isEqualTo("stop");
        assertThat(a.requestBody()).isNull();

        assertThat(rows.get(1).fallbackReason()).isEqualTo("claude:cooldown+ttft_vertex");
        assertThat(rows.get(1).success()).isTrue();
        assertThat(rows.get(1).errorKind()).isNull();

        PromptLabRunRecorder.RunRow c = rows.get(2);
        assertThat(c.success()).isFalse();
        assertThat(c.errorKind()).isEqualTo("5xx");
        assertThat(c.fallbackUsed()).isFalse();
        assertThat(c.inputTokens()).isNull();

        // 라이브 행은 본문을 넣어도 버린다, 컬럼 길이로 자른다
        var live = new PromptLabRunRecorder.RunRow(LocalDateTime.now(), "FREE", "NORMAL", 1, "LIVE", "openrouter",
            "x".repeat(150), null, true, "y".repeat(120), null, null, null, null, null, true, null, "{\"secret\":1}");
        assertThat(live.requestBody()).isNull();
        assertThat(live.requestModel()).hasSize(100);
        assertThat(live.fallbackReason()).hasSize(80);   // [1단계 수리] 조합 사유 수용(V43 미배포라 컬럼 확장)
        var test = new PromptLabRunRecorder.RunRow(null, "FREE", "NORMAL", null, "TEST", "openrouter", null, null, false, null,
            null, null, null, null, null, true, null, "{\"purpose\":\"admin_test\"}");
        assertThat(test.requestBody()).contains("admin_test");
        assertThat(test.createdAt()).isNotNull();
    }

    @Test
    void fallbackReason_composition() {
        assertThat(PromptLabRunRecorder.fallbackReason(null, null)).isNull();
        assertThat(PromptLabRunRecorder.fallbackReason(null, "lab_4xx_code")).isEqualTo("lab_4xx_code");
        assertThat(PromptLabRunRecorder.fallbackReason("non_json", "claude_failed")).isEqualTo("claude:non_json");
        assertThat(PromptLabRunRecorder.fallbackReason(null, "claude_failed")).isEqualTo("claude_failed");
        assertThat(PromptLabRunRecorder.fallbackReason("max_tokens", "lab_4xx_code")).isEqualTo("claude:max_tokens+lab_4xx_code");
    }

    @Test
    void retention_deletesOlderThan14Days_andSwallowsFailure() {
        PromptLabRunRecorder r = new PromptLabRunRecorder(jdbc, repo, 10, false);
        when(repo.deleteOlderThan(any())).thenReturn(42);
        LocalDateTime before = LocalDateTime.now().minusDays(14);
        r.purgeExpired();
        ArgumentCaptor<LocalDateTime> cutoff = ArgumentCaptor.forClass(LocalDateTime.class);
        verify(repo).deleteOlderThan(cutoff.capture());
        assertThat(cutoff.getValue()).isBetween(before.minusSeconds(1), LocalDateTime.now().minusDays(14).plusSeconds(1));
        assertThat(r.stats().lastPurged()).isEqualTo(42);

        when(repo.deleteOlderThan(any())).thenThrow(new RuntimeException("db down"));
        assertThatCode(r::purgeExpired).doesNotThrowAnyException();
    }
    /** [1단계 수리 · 리뷰 하-8] 시험 호출 본문 정리 — 72시간 cutoff, 실패는 삼키고 상태에 남긴다. */
    @Test
    void purgeTestBodies_uses72hCutoff_andSwallowsFailures() {
        PromptLabRunRepository repo = mock(PromptLabRunRepository.class);
        when(repo.clearTestBodiesOlderThan(any())).thenReturn(3);
        PromptLabRunRecorder r = new PromptLabRunRecorder(mock(org.springframework.jdbc.core.JdbcTemplate.class), repo, 10, false);
        java.time.LocalDateTime before = java.time.LocalDateTime.now().minusHours(PromptLabRunRecorder.TEST_BODY_RETENTION_HOURS);
        r.purgeTestBodies();
        org.mockito.ArgumentCaptor<java.time.LocalDateTime> cutoff = org.mockito.ArgumentCaptor.forClass(java.time.LocalDateTime.class);
        verify(repo).clearTestBodiesOlderThan(cutoff.capture());
        assertThat(cutoff.getValue()).isBetween(before.minusSeconds(5), before.plusSeconds(5));
        assertThat(r.stats().lastTestBodiesCleared()).isEqualTo(3);
        assertThat(PromptLabRunRecorder.TEST_BODY_RETENTION_HOURS).isEqualTo(72);
        when(repo.clearTestBodiesOlderThan(any())).thenThrow(new RuntimeException("db down"));
        assertThatCode(r::purgeTestBodies).doesNotThrowAnyException();
    }
}
