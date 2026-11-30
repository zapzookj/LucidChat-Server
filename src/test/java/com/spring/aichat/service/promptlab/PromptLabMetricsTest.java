package com.spring.aichat.service.promptlab;

import com.spring.aichat.service.promptlab.PromptLabMetrics.AggRow;
import com.spring.aichat.service.promptlab.PromptLabMetrics.SlotMetrics;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

/** [프롬프트 실험실 1c] 지표 계산·기준선 버킷 필터·감시 임계(2배 + 5%p, 최소 표본) — 순수 함수. */
class PromptLabMetricsTest {

    /** slot, dow, hour, success, fallbackUsed, reason, errorKind, turns, latencySum, latencyCount, inputSum, cachedSum. */
    static AggRow row(String slot, int dow, int hour, boolean ok, boolean fb, String reason, String err, long turns,
                      long latSum, long in, long cached) {
        return new AggRow(slot, dow, hour, ok, fb, reason, err, turns, latSum, turns, in, cached, turns);
    }

    @Test
    void summarize_rates_breakdowns_latency_cache() {
        List<AggRow> rows = List.of(
            row("NORMAL", 2, 10, true, false, null, null, 70, 70 * 1000, 70_000, 35_000),
            row("NORMAL", 2, 10, true, true, "claude:refusal", null, 10, 10 * 3000, 10_000, 0),
            row("NORMAL", 2, 11, true, true, "ttft_vertex", null, 5, 5 * 4000, 5_000, 1_000),
            row("NORMAL", 2, 11, false, false, null, "parse", 10, 10 * 2000, 10_000, 4_000),
            row("NORMAL", 2, 11, false, true, "claude:timeout_connect", "5xx", 5, 0, 0, 0),
            row("BOOST", 3, 9, true, false, null, null, 4, 400, 0, 0));
        Map<String, SlotMetrics> m = PromptLabMetrics.summarize(rows, null);
        assertThat(m.keySet()).containsExactly("BOOST", "NORMAL");
        SlotMetrics n = m.get("NORMAL");
        assertThat(n.turns()).isEqualTo(100);
        assertThat(n.failures()).isEqualTo(15);
        assertThat(n.failureRate()).isCloseTo(0.15, within(1e-9));
        assertThat(n.fallbacks()).isEqualTo(20);
        assertThat(n.fallbackRate()).isCloseTo(0.20, within(1e-9));
        assertThat(n.fallbackReasons()).containsEntry("claude:refusal", 10L).containsEntry("ttft_vertex", 5L)
            .containsEntry("claude:timeout_connect", 5L);
        assertThat(n.errorKinds()).containsEntry("parse", 10L).containsEntry("5xx", 5L);
        assertThat(n.parseFailures()).isEqualTo(10);
        assertThat(n.parseFailureRate()).isCloseTo(0.10, within(1e-9));
        // 지연: (70*1000 + 10*3000 + 5*4000 + 10*2000 + 0) / 100
        assertThat(n.avgLatencyMs()).isCloseTo(1400.0, within(1e-9));
        // 캐시 비율: (35000 + 0 + 1000 + 4000) / (70000 + 10000 + 5000 + 10000)
        assertThat(n.cachedTokenRatio()).isCloseTo(40_000.0 / 95_000.0, within(1e-9));
        // 입력 토큰이 없는 칸 → 비율 null, 턴 0이 아니므로 비율은 0.0
        assertThat(m.get("BOOST").cachedTokenRatio()).isNull();
        assertThat(m.get("BOOST").failureRate()).isEqualTo(0.0);
    }

    @Test
    void baseline_keepsOnlySameWeekdayHourBucketsPerSlot() {
        List<AggRow> current = List.of(row("NORMAL", 2, 10, true, false, null, null, 5, 0, 0, 0),
            row("BOOST", 5, 22, true, false, null, null, 5, 0, 0, 0));
        Map<String, Set<Integer>> buckets = PromptLabMetrics.buckets(current);
        List<AggRow> previous = List.of(
            row("NORMAL", 2, 10, false, false, null, "4xx", 2, 0, 0, 0),   // 같은 요일·시 → 포함
            row("NORMAL", 2, 11, false, false, null, "4xx", 50, 0, 0, 0),  // 다른 시 → 제외
            row("NORMAL", 5, 22, false, false, null, "4xx", 50, 0, 0, 0),  // BOOST의 버킷이지만 NORMAL 칸 → 제외
            row("BOOST", 5, 22, true, false, null, null, 8, 0, 0, 0),
            row("SECRET", 2, 10, false, false, null, "4xx", 9, 0, 0, 0));  // 현재 버전에 턴 없는 칸 → 제외
        Map<String, SlotMetrics> b = PromptLabMetrics.summarize(previous, buckets);
        assertThat(b.keySet()).containsExactly("BOOST", "NORMAL");
        assertThat(b.get("NORMAL").turns()).isEqualTo(2);
        assertThat(b.get("NORMAL").failureRate()).isEqualTo(1.0);
        assertThat(b.get("BOOST").turns()).isEqualTo(8);
    }

    @Test
    void alertThreshold_isTwiceBaselineAndFivePointsAbove() {
        assertThat(PromptLabMetrics.exceeds(0.21, 0.10)).isTrue();    // 2.1배, +11%p
        assertThat(PromptLabMetrics.exceeds(0.20, 0.10)).isFalse();   // 정확히 2배는 넘지 않음
        assertThat(PromptLabMetrics.exceeds(0.05, 0.02)).isFalse();   // 2.5배지만 +3%p
        assertThat(PromptLabMetrics.exceeds(0.071, 0.02)).isTrue();   // 3.55배, +5.1%p
        assertThat(PromptLabMetrics.exceeds(0.30, 0.20)).isFalse();   // +10%p지만 1.5배
        assertThat(PromptLabMetrics.exceeds(0.06, null)).isTrue();    // 기준선 없음 = 0
        assertThat(PromptLabMetrics.exceeds(0.04, null)).isFalse();
        assertThat(PromptLabMetrics.exceeds(null, 0.0)).isFalse();
    }

    @Test
    void evaluate_requiresMinimumSample_andReportsBothMetrics() {
        SlotMetrics small = PromptLabMetrics.summarize(List.of(row("NORMAL", 1, 1, false, true, "x", "4xx", 19, 0, 0, 0)), null)
            .get("NORMAL");
        assertThat(PromptLabMetrics.evaluate("FREE", 3, "NORMAL", small, null)).isEmpty();

        SlotMetrics cur = PromptLabMetrics.summarize(List.of(
            row("NORMAL", 1, 1, false, true, "lab_4xx_code", "4xx", 30, 0, 0, 0),
            row("NORMAL", 1, 1, true, false, null, null, 170, 0, 0, 0)), null).get("NORMAL");   // 실패·폴백 15%
        SlotMetrics base = PromptLabMetrics.summarize(List.of(
            row("NORMAL", 1, 1, false, false, null, "5xx", 2, 0, 0, 0),
            row("NORMAL", 1, 1, true, false, null, null, 98, 0, 0, 0)), null).get("NORMAL");     // 실패 2% · 폴백 0%
        var alerts = PromptLabMetrics.evaluate("FREE", 3, "NORMAL", cur, base);
        assertThat(alerts).extracting(PromptLabMetrics.Alert::metric).containsExactly("failure", "fallback");
        assertThat(alerts.get(0).key()).isEqualTo("FREE/v3/NORMAL/failure");
        assertThat(alerts.get(0).baselineTurns()).isEqualTo(100);

        SlotMetrics same = PromptLabMetrics.summarize(List.of(
            row("NORMAL", 1, 1, false, false, null, "5xx", 4, 0, 0, 0),
            row("NORMAL", 1, 1, true, false, null, null, 196, 0, 0, 0)), null).get("NORMAL");
        assertThat(PromptLabMetrics.evaluate("FREE", 3, "NORMAL", same, base)).isEmpty();   // 2% → 2%
        // 기준선 부족(없음·20턴 미만) → 판정 생략(0%로 보지 않는다)
        assertThat(PromptLabMetrics.evaluate("FREE", 3, "NORMAL", cur, null)).isEmpty();
        SlotMetrics thin = PromptLabMetrics.summarize(List.of(row("NORMAL", 1, 1, true, false, null, null, 19, 0, 0, 0)), null)
            .get("NORMAL");
        assertThat(PromptLabMetrics.evaluate("FREE", 3, "NORMAL", cur, thin)).isEmpty();
    }

    @Test
    void aggRow_fromObjectArray_acceptsDbNumberTypes() {
        AggRow r = AggRow.of(new Object[]{"SECRET", 3.0d, java.math.BigDecimal.valueOf(14), Boolean.FALSE, 1, "x", "parse",
            4L, 4000L, 4L, 100, 25L, 4L});
        assertThat(r.bucket()).isEqualTo(3 * 24 + 14);
        assertThat(r.fallbackUsed()).isTrue();
        assertThat(r.success()).isFalse();
        assertThat(r.cachedSum()).isEqualTo(25);
    }
}
