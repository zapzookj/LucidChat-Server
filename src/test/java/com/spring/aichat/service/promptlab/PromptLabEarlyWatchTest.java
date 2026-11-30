package com.spring.aichat.service.promptlab;

import com.spring.aichat.domain.promptlab.PromptLabRunRepository;
import com.spring.aichat.domain.promptlab.PromptLabVersion;
import com.spring.aichat.domain.promptlab.PromptLabVersionRepository;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Pageable;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;

import static com.spring.aichat.service.promptlab.ModelChainRequestIdentityTest.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * [프롬프트 실험실 1단계 수리 · 리뷰 상-1·하-11] 저장 직후 조기 경보(20턴 이상, 실패율·파싱 실패율 20% 이상 → 즉시 WARN + live.alerts)와
 * 주기 감시의 캐시·기준선 1회 집계.
 */
class PromptLabEarlyWatchTest {

    private final SlotCodeDefaults codeDefaults = defaults(CLAUDE_PROD, props("http://x"));

    private PromptLabRuntime runtimeWith(String mode, int versionNo, String json) {
        PromptLabRuntime runtime = mock(PromptLabRuntime.class);
        when(runtime.snapshot(mode)).thenReturn(new PromptLabRuntime.LiveSnapshot(mode, versionNo, "SAVE",
            PromptLabJson.parse(json), "boss", "r", LocalDateTime.now(), List.of()));
        return runtime;
    }

    @Test
    void parseFailureRate_alertsImmediatelyAt20Turns_onceOnly_changedSlotsOnly() {
        // 부스트 칸만 바꿈 → 감시 칸 = 실효 체인이 코드와 다른 칸(BOOST·SECRET_BOOST)
        PromptLabEarlyWatch w = new PromptLabEarlyWatch(runtimeWith("FREE", 3,
            "{\"slots\":{\"BOOST\":{\"openrouter\":{\"temperature\":0.5}}}}"), codeDefaults);
        assertThat(w.watchedSlots("FREE", 3)).containsExactly("BOOST", "SECRET_BOOST");
        for (int i = 0; i < 19; i++) w.observe("FREE", 3, "BOOST", i >= 4, i < 4);   // 19턴 중 파싱 실패 4(21%) — 아직 20턴 미만
        assertThat(w.alerts("FREE", 3)).isEmpty();
        w.observe("FREE", 3, "BOOST", true, false);                                   // 20턴째: 4/20 = 20% → 즉시
        assertThat(w.alerts("FREE", 3)).extracting(PromptLabMetrics.Alert::metric)
            .containsExactlyInAnyOrder(PromptLabEarlyWatch.METRIC_FAILURE, PromptLabEarlyWatch.METRIC_PARSE);
        assertThat(w.alerts("FREE", 3).get(0).message()).contains("BOOST").contains("20턴");
        for (int i = 0; i < 30; i++) w.observe("FREE", 3, "BOOST", false, true);
        assertThat(w.alerts("FREE", 3)).hasSize(2);                                  // 한 번만

        // 안 바뀐 칸(NORMAL)은 실패해도 대상이 아니다, 코드 경로 턴(v0)·다른 버전의 늦은 턴도 무시
        for (int i = 0; i < 40; i++) {
            w.observe("FREE", 3, "NORMAL", false, true);
            w.observe("FREE", 0, "BOOST", false, true);
            w.observe("FREE", 2, "BOOST", false, true);
        }
        assertThat(w.alerts("FREE", 3)).hasSize(2);
        assertThat(w.alerts("FREE", 0)).isEmpty();
        assertThat(w.alerts("FREE", 2)).isEmpty();
    }

    @Test
    void theaterBatch_parseFailures_alertLikeOtherModes() {
        // [3단계] 극장 배치: 칸 모델이 이기는 칸만 바뀐 칸(우선 해제 꺼진 모델은 무시) — 실패 = 배치 생성 실패(파싱 실패 포함)
        PromptLabEarlyWatch ignored = new PromptLabEarlyWatch(runtimeWith("THEATER_BATCH", 2,
            "{\"slots\":{\"NORMAL\":{\"openrouter\":{\"model\":\"openai/x\"}}}}"), codeDefaults);
        assertThat(ignored.watchedSlots("THEATER_BATCH", 2)).isEmpty();
        PromptLabEarlyWatch w = new PromptLabEarlyWatch(runtimeWith("THEATER_BATCH", 3,
            "{\"slots\":{\"BOOST\":{\"characterModelOverride\":true,\"openrouter\":{\"model\":\"openai/x\"}}}}"), codeDefaults);
        assertThat(w.watchedSlots("THEATER_BATCH", 3)).containsExactly("BOOST");
        for (int i = 0; i < 20; i++) w.observe("THEATER_BATCH", 3, "BOOST", i >= 6, i < 6);
        assertThat(w.alerts("THEATER_BATCH", 3)).extracting(PromptLabMetrics.Alert::metric)
            .containsExactlyInAnyOrder(PromptLabEarlyWatch.METRIC_FAILURE, PromptLabEarlyWatch.METRIC_PARSE);
        PromptLabEarlyWatch prompt = new PromptLabEarlyWatch(runtimeWith("THEATER_BATCH", 4,
            "{\"blocks\":{\"th.trigger\":{\"text\":\"다음\"}}}"), codeDefaults);
        assertThat(prompt.watchedSlots("THEATER_BATCH", 4)).containsExactly("NORMAL", "BOOST");
    }

    @Test
    void belowThreshold_noAlert_andPromptChangeWatchesAllSlots() {
        PromptLabEarlyWatch w = new PromptLabEarlyWatch(runtimeWith("STORY", 5,
            "{\"blocks\":{\"v2.opening\":{\"order\":2.5}}}"), codeDefaults);
        assertThat(w.watchedSlots("STORY", 5)).containsExactly("NORMAL", "BOOST", "SECRET", "SECRET_BOOST");
        for (int i = 0; i < 100; i++) w.observe("STORY", 5, "SECRET", i % 10 != 0, i % 10 == 0);   // 10%
        assertThat(w.alerts("STORY", 5)).isEmpty();
        // LLM 실패(파싱 전)도 실패율에 든다
        PromptLabEarlyWatch w2 = new PromptLabEarlyWatch(runtimeWith("STORY", 5,
            "{\"blocks\":{\"v2.opening\":{\"order\":2.5}}}"), codeDefaults);
        for (int i = 0; i < 20; i++) w2.observe("STORY", 5, "NORMAL", i >= 5, false);
        assertThat(w2.alerts("STORY", 5)).extracting(PromptLabMetrics.Alert::metric).containsExactly(PromptLabEarlyWatch.METRIC_FAILURE);
    }

    @Test
    void killSwitchOrNoSnapshot_watchesNothing() {
        PromptLabRuntime runtime = mock(PromptLabRuntime.class);   // snapshot null(킬 스위치·버전 없음)
        PromptLabEarlyWatch w = new PromptLabEarlyWatch(runtime, codeDefaults);
        for (int i = 0; i < 40; i++) w.observe("FREE", 1, "NORMAL", false, true);
        assertThat(w.alerts("FREE", 1)).isEmpty();
    }

    @Test
    void chainRecord_feedsEarlyWatch_andSwallowsItsFailures() {
        PromptLabEarlyWatch w = mock(PromptLabEarlyWatch.class);
        ChatModelChain chain = new ChatModelChain(null, null, null, null, null, w, (java.util.function.BooleanSupplier) null);
        var ok = new com.spring.aichat.external.OpenRouterStreamClient.StreamResult("{}", null, 1, 1);
        ChatModelChain.Outcome o = new ChatModelChain.Outcome(ok, ChatModelChain.Failure.NONE, "BOOST", 4, "openrouter", "m",
            false, null, null, null).finish("FREE", null, 10);
        chain.record(o, false);
        verify(w).observe("FREE", 4, "BOOST", false, true);
        chain.record(new ChatModelChain.Outcome(null, ChatModelChain.Failure.FAILED, "BOOST", 4, "openrouter", "m",
            false, null, "5xx", null).finish("FREE", null, 10), null);
        verify(w).observe("FREE", 4, "BOOST", false, false);
        doThrow(new RuntimeException("boom")).when(w).observe(anyString(), anyInt(), anyString(), anyBoolean(), anyBoolean());
        chain.record(o, true);   // 예외가 새지 않는다
    }

    // ━━━━━━━━━━ 주기 감시: 캐시·기준선 1회 집계(리뷰 하-11) ━━━━━━━━━━

    @Test
    void periodicAlerts_areCachedPerCycle_baselineAggregatedOncePerCompute_earlyAlertsMerged() {
        PromptLabRunRepository runs = mock(PromptLabRunRepository.class);
        PromptLabVersionRepository versions = mock(PromptLabVersionRepository.class);
        PromptLabRuntime runtime = runtimeWith("FREE", 2, "{\"blocks\":{\"v1.soul_rules\":{\"enabled\":false}}}");
        when(runtime.status("FREE")).thenReturn(new PromptLabRuntime.ModeStatus("FREE", true, 2, "SAVE", true, false, null, null));
        when(runtime.isEnabled()).thenReturn(true);
        LocalDateTime t1 = LocalDateTime.now().minusDays(2), t2 = LocalDateTime.now().minusHours(3);
        PromptLabVersion v1 = PromptLabRuntimeTest.version("FREE", 1, "SAVE", "{\"blocks\":{\"v1.soul_rules\":{\"order\":3}}}");
        PromptLabVersion v2 = PromptLabRuntimeTest.version("FREE", 2, "SAVE", "{\"blocks\":{\"v1.soul_rules\":{\"enabled\":false}}}");
        org.springframework.test.util.ReflectionTestUtils.setField(v1, "createdAt", t1);
        org.springframework.test.util.ReflectionTestUtils.setField(v2, "createdAt", t2);
        when(versions.findTopByModeOrderByVersionNoDesc("FREE")).thenReturn(Optional.of(v2));
        when(versions.findByModeAndVersionNo("FREE", 1)).thenReturn(Optional.of(v1));
        when(versions.findByModeAndVersionNo("FREE", 2)).thenReturn(Optional.of(v2));
        when(versions.findByModeAndVersionNo("FREE", 3)).thenReturn(Optional.empty());
        List<com.spring.aichat.domain.promptlab.PromptLabRun> first = new ArrayList<>();
        for (int i = 0; i < 25; i++) {
            com.spring.aichat.domain.promptlab.PromptLabRun r = mock(com.spring.aichat.domain.promptlab.PromptLabRun.class);
            when(r.getCreatedAt()).thenReturn(t2.plusMinutes(i));
            first.add(r);
        }
        when(runs.firstRuns(eq("FREE"), eq(2), anyString(), any(), any(Pageable.class))).thenReturn(first);
        when(runs.aggregate(eq("FREE"), anyInt(), any(), any())).thenReturn(List.of());
        AtomicLong now = new AtomicLong(1_000_000);
        PromptLabEarlyWatch early = new PromptLabEarlyWatch(runtime, codeDefaults);
        PromptLabMetricsService m = new PromptLabMetricsService(runs, versions, runtime, early, 300_000, now::get);

        m.alerts("FREE");
        // 감시 칸 4개(프롬프트 변경) — 현재 창 집계는 칸마다, 기준선(v1 기간) 집계는 1회
        verify(runs, times(4)).firstRuns(eq("FREE"), eq(2), anyString(), any(), any(Pageable.class));
        verify(runs, times(1)).aggregate(eq("FREE"), eq(1), any(), any());
        verify(runs, times(4)).aggregate(eq("FREE"), eq(2), any(), any());

        m.alerts("FREE");                                   // 점검 주기 안 → 캐시(DB 0회 추가)
        verify(runs, times(4)).firstRuns(eq("FREE"), eq(2), anyString(), any(), any(Pageable.class));
        now.addAndGet(300_001);
        m.alerts("FREE");                                   // 주기가 지나면 다시 계산
        verify(runs, times(8)).firstRuns(eq("FREE"), eq(2), anyString(), any(), any(Pageable.class));
        m.checkAlerts();                                    // 스케줄 점검은 항상 새로 계산
        verify(runs, times(12)).firstRuns(eq("FREE"), eq(2), anyString(), any(), any(Pageable.class));

        // 조기 경보는 캐시와 무관하게 바로 붙는다
        for (int i = 0; i < 20; i++) early.observe("FREE", 2, "NORMAL", false, true);
        assertThat(m.alerts("FREE")).extracting(PromptLabMetrics.Alert::metric)
            .contains(PromptLabEarlyWatch.METRIC_PARSE, PromptLabEarlyWatch.METRIC_FAILURE);
        verify(runs, times(12)).firstRuns(eq("FREE"), eq(2), anyString(), any(), any(Pageable.class));

        // 저장으로 라이브 번호가 바뀌면 캐시를 버린다
        when(runtime.status("FREE")).thenReturn(new PromptLabRuntime.ModeStatus("FREE", true, 3, "SAVE", true, false, null, null));
        m.alerts("FREE");
        verify(runs, times(16)).firstRuns(eq("FREE"), eq(2), anyString(), any(), any(Pageable.class));
    }

    /** [수리 리뷰 하-3] 실험실 단계 4xx → 코드 단계가 구제한 턴은 조기 경보에선 실패로 센다. */
    @Test
    void labStageRescuedByCode_countsAsFailureForEarlyWatch() {
        PromptLabEarlyWatch w = mock(PromptLabEarlyWatch.class);
        ChatModelChain chain = new ChatModelChain(null, null, null, null, null, w, (java.util.function.BooleanSupplier) null);
        var ok = new com.spring.aichat.external.OpenRouterStreamClient.StreamResult("{}", null, 1, 1);
        chain.record(new ChatModelChain.Outcome(ok, ChatModelChain.Failure.NONE, "NORMAL", 4, "openrouter", "m",
            false, "lab_4xx_code", null, null).finish("FREE", null, 10), true);
        verify(w).observe("FREE", 4, "NORMAL", false, false);
    }
}
