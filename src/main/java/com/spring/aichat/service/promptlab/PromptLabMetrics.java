package com.spring.aichat.service.promptlab;

import java.util.*;

/**
 * [프롬프트 실험실 1c · spec §6 metrics·§7 감시] 칸 지표 계산(순수 함수). DB 집계 행({@code PromptLabRunRepository#aggregate})을 받아
 * 칸별 턴 수·실패율·폴백률(사유 분해)·파싱 실패·평균 지연·캐시 토큰 비율을 낸다.
 *
 * <ul>
 *   <li>실패 = success=false(LLM 실패 + 파싱 실패). 파싱 실패 = error_kind "parse". 폴백 = fallback_used.</li>
 *   <li>평균 지연 = 지연이 기록된 행만. 캐시 토큰 비율 = Σcached / Σinput(입력 토큰이 기록된 행만, cached 없음 = 0).</li>
 *   <li>기준선 = 직전 버전 기간의 같은 (요일, 시) 칸만 — 칸마다 현재 버전에 턴이 있는 시간대로 거른다(전후 비교, A/B 아님).</li>
 *   <li>감시 임계: 비율 &gt; 기준선×2 <b>그리고</b> 비율 − 기준선 &gt; 5%p. 현재·기준선 중 하나라도 {@value #MIN_ALERT_SAMPLE}턴 미만이면 판정하지 않는다.</li>
 * </ul>
 */
public final class PromptLabMetrics {

    private PromptLabMetrics() {}

    /** 감시 창 — 저장 후 칸별 첫 N턴. */
    public static final int ALERT_WINDOW = 200;
    /** 이보다 적은 턴으로는 감시 판정을 하지 않는다(1~2턴 실패로 경보가 뜨지 않게). */
    public static final int MIN_ALERT_SAMPLE = 20;
    public static final double ALERT_RATIO = 2.0;
    public static final double ALERT_MIN_DELTA = 0.05;

    /** 집계 한 행. bucket = 요일×24+시. */
    public record AggRow(String slot, int dow, int hour, boolean success, boolean fallbackUsed, String fallbackReason,
                         String errorKind, long turns, long latencySum, long latencyCount, long inputSum, long cachedSum,
                         long tokenRows) {
        public int bucket() {
            return dow * 24 + hour;
        }

        /** {@code PromptLabRunRepository#aggregate}의 Object[] 한 행 → AggRow(DB마다 숫자 타입이 달라 Number로 받는다). */
        public static AggRow of(Object[] r) {
            return new AggRow((String) r[0], num(r[1]), num(r[2]), bool(r[3]), bool(r[4]), (String) r[5], (String) r[6],
                lng(r[7]), lng(r[8]), lng(r[9]), lng(r[10]), lng(r[11]), lng(r[12]));
        }

        private static int num(Object o) {
            return o == null ? 0 : ((Number) o).intValue();
        }

        private static long lng(Object o) {
            return o == null ? 0 : ((Number) o).longValue();
        }

        private static boolean bool(Object o) {
            return o instanceof Boolean b ? b : o instanceof Number n && n.intValue() != 0;
        }
    }

    /** 칸 하나의 지표. 비율은 턴이 0이면 null. */
    public record SlotMetrics(String slot, long turns, long failures, Double failureRate, long fallbacks, Double fallbackRate,
                              Map<String, Long> fallbackReasons, Map<String, Long> errorKinds, long parseFailures,
                              Double parseFailureRate, Double avgLatencyMs, Double cachedTokenRatio, long inputTokens,
                              long cachedTokens) {}

    /** 칸별 지표. {@code bucketFilter}가 있으면 그 칸의 허용 버킷만(기준선). 칸 순서는 이름순. */
    public static Map<String, SlotMetrics> summarize(Collection<AggRow> rows, Map<String, Set<Integer>> bucketFilter) {
        Map<String, List<AggRow>> bySlot = new TreeMap<>();
        for (AggRow r : rows) {
            if (bucketFilter != null) {
                Set<Integer> allowed = bucketFilter.get(r.slot());
                if (allowed == null || !allowed.contains(r.bucket())) continue;
            }
            bySlot.computeIfAbsent(r.slot(), k -> new ArrayList<>()).add(r);
        }
        Map<String, SlotMetrics> out = new LinkedHashMap<>();
        bySlot.forEach((slot, list) -> out.put(slot, slot(slot, list)));
        return out;
    }

    static SlotMetrics slot(String slot, List<AggRow> rows) {
        long turns = 0, failures = 0, fallbacks = 0, parse = 0, latSum = 0, latCount = 0, in = 0, cached = 0;
        Map<String, Long> reasons = new TreeMap<>();
        Map<String, Long> kinds = new TreeMap<>();
        for (AggRow r : rows) {
            turns += r.turns();
            if (!r.success()) {
                failures += r.turns();
                kinds.merge(r.errorKind() == null ? "unknown" : r.errorKind(), r.turns(), Long::sum);
            }
            if (PromptLabRunRecorder.ERROR_PARSE.equals(r.errorKind())) parse += r.turns();
            if (r.fallbackUsed()) {
                fallbacks += r.turns();
                reasons.merge(r.fallbackReason() == null ? "unknown" : r.fallbackReason(), r.turns(), Long::sum);
            }
            latSum += r.latencySum();
            latCount += r.latencyCount();
            in += r.inputSum();
            cached += r.cachedSum();
        }
        return new SlotMetrics(slot, turns, failures, rate(failures, turns), fallbacks, rate(fallbacks, turns),
            reasons, kinds, parse, rate(parse, turns), latCount == 0 ? null : (double) latSum / latCount,
            in == 0 ? null : (double) cached / in, in, cached);
    }

    /** 칸별로 턴이 있었던 (요일, 시) 버킷 — 기준선 필터. */
    public static Map<String, Set<Integer>> buckets(Collection<AggRow> rows) {
        Map<String, Set<Integer>> m = new HashMap<>();
        for (AggRow r : rows) if (r.turns() > 0) m.computeIfAbsent(r.slot(), k -> new HashSet<>()).add(r.bucket());
        return m;
    }

    static Double rate(long n, long d) {
        return d == 0 ? null : (double) n / d;
    }

    /** 감시 임계 — 비율 &gt; 기준선×2 그리고 비율 − 기준선 &gt; 5%p(기준선이 없으면 0으로 본다). */
    public static boolean exceeds(Double rate, Double baseline) {
        if (rate == null) return false;
        double b = baseline == null ? 0 : baseline;
        return rate > ALERT_RATIO * b && rate - b > ALERT_MIN_DELTA;
    }

    /** 감시 경보 한 건. metric = failure | fallback. */
    public record Alert(String mode, int versionNo, String slot, String metric, double rate, Double baseline, long turns,
                        long baselineTurns, String message) {
        public String key() {
            return mode + "/v" + versionNo + "/" + slot + "/" + metric;
        }
    }

    /**
     * 칸 하나의 감시 판정. {@code current}는 저장 후 첫 N턴, {@code baseline}은 같은 버킷으로 거른 직전 버전 기간.
     * 표본이 {@link #MIN_ALERT_SAMPLE} 미만이면 빈 목록.
     */
    public static List<Alert> evaluate(String mode, int versionNo, String slot, SlotMetrics current, SlotMetrics baseline) {
        List<Alert> out = new ArrayList<>();
        if (current == null || current.turns() < MIN_ALERT_SAMPLE) return out;
        // [리뷰 중-4] 기준선도 최소 표본이 있어야 판정한다 — 직전 버전이 잠깐만 라이브였거나 그 시간대 턴이 없으면 "기준선 부족"으로 생략
        //   (0%로 보면 Claude 거절·쿨다운처럼 상시 있는 폴백만으로 매 저장마다 거짓 경보가 난다).
        if (baseline == null || baseline.turns() < MIN_ALERT_SAMPLE) return out;
        Double bf = baseline == null ? null : baseline.failureRate();
        Double bb = baseline == null ? null : baseline.fallbackRate();
        long bt = baseline == null ? 0 : baseline.turns();
        if (exceeds(current.failureRate(), bf))
            out.add(new Alert(mode, versionNo, slot, "failure", current.failureRate(), bf, current.turns(), bt,
                String.format(Locale.ROOT, "%s v%d 칸 %s 실패율 %.1f%% (기준선 %s, 첫 %d턴)", mode, versionNo, slot,
                    current.failureRate() * 100, pct(bf, bt), current.turns())));
        if (exceeds(current.fallbackRate(), bb))
            out.add(new Alert(mode, versionNo, slot, "fallback", current.fallbackRate(), bb, current.turns(), bt,
                String.format(Locale.ROOT, "%s v%d 칸 %s 폴백률 %.1f%% (기준선 %s, 첫 %d턴)", mode, versionNo, slot,
                    current.fallbackRate() * 100, pct(bb, bt), current.turns())));
        return out;
    }

    private static String pct(Double r, long turns) {
        return r == null ? "없음(0턴 — 0%로 판정)" : String.format(Locale.ROOT, "%.1f%% / %d턴", r * 100, turns);
    }
}
