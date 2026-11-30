package com.spring.aichat.service.promptlab;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * [프롬프트 실험실 1단계 수리 · 통합 리뷰 상-1] 저장 직후 <b>조기 경보</b> — 5분 주기 감시({@link PromptLabMetricsService})를 기다리지 않고,
 * 라이브 턴이 기록되는 그 순간 메모리 카운터로 판정한다.
 *
 * <ul>
 *   <li>대상: 실험실 버전이 실제로 적용된 턴(version_no &gt; 0) 중 "바뀐 칸" — 칸 실효 체인이 코드 기본값과 다른 칸,
 *       설정이 프롬프트(블록·추가 블록·캐시 정책)를 바꿨으면 모든 칸.</li>
 *   <li>창: 칸별 첫 {@value PromptLabMetrics#ALERT_WINDOW}턴. {@value #MIN_TURNS}턴 이상이면 매 턴 판정한다.</li>
 *   <li>임계: 실패율(LLM 실패 + 파싱 실패) 또는 파싱 실패율이 {@value #RATE_THRESHOLD} 이상 → WARN 로그 1회 + {@code GET live.alerts}.
 *       기준선이 필요 없는 절대 임계다(기준선 2배 규칙은 주기 감시가 따로 본다).</li>
 *   <li>DB·네트워크 없음. 어떤 예외도 던지지 않는다(호출부 {@link ChatModelChain#record}도 삼킨다).</li>
 * </ul>
 * 자동 되돌리기는 하지 않는다(범위 밖) — 경보를 보고 사람이 되돌리거나 해제한다.
 */
@Slf4j
@Component
public class PromptLabEarlyWatch {

    public static final int MIN_TURNS = 20;
    public static final double RATE_THRESHOLD = 0.20;
    public static final String METRIC_FAILURE = "early_failure";
    public static final String METRIC_PARSE = "early_parse";

    private final PromptLabRuntime runtime;
    private final SlotCodeDefaults codeDefaults;

    /** (모드, 버전) → 감시 칸. 버전이 바뀌면 다시 계산한다. */
    private final Map<String, Set<String>> watched = new ConcurrentHashMap<>();
    private final Map<String, Counter> counters = new ConcurrentHashMap<>();
    private final Map<String, List<PromptLabMetrics.Alert>> alerts = new ConcurrentHashMap<>();

    private static final class Counter {
        final AtomicLong turns = new AtomicLong();
        final AtomicLong failures = new AtomicLong();
        final AtomicLong parse = new AtomicLong();
        final AtomicBoolean failureAlerted = new AtomicBoolean();
        final AtomicBoolean parseAlerted = new AtomicBoolean();
    }

    public PromptLabEarlyWatch(PromptLabRuntime runtime, SlotCodeDefaults codeDefaults) {
        this.runtime = runtime;
        this.codeDefaults = codeDefaults;
    }

    private static String key(String mode, int versionNo) {
        return mode + "/v" + versionNo;
    }

    /**
     * 라이브 턴 1회.
     *
     * @param success      LLM 성공이고 파싱도 성공
     * @param parseFailure LLM은 답했지만 파싱 실패(빈 씬 포함)
     */
    public void observe(String mode, int versionNo, String slot, boolean success, boolean parseFailure) {
        try {
            if (mode == null || slot == null || versionNo <= 0) return;
            Set<String> w = watchedSlots(mode, versionNo);
            if (w == null || !w.contains(slot)) return;
            String vk = key(mode, versionNo);
            Counter c = counters.computeIfAbsent(vk + "/" + slot, k -> new Counter());
            if (c.turns.get() >= PromptLabMetrics.ALERT_WINDOW) return;   // 첫 N턴 창
            long n = c.turns.incrementAndGet();
            long f = success ? c.failures.get() : c.failures.incrementAndGet();
            long p = parseFailure ? c.parse.incrementAndGet() : c.parse.get();
            if (n < MIN_TURNS) return;
            if ((double) f / n >= RATE_THRESHOLD && c.failureAlerted.compareAndSet(false, true))
                raise(mode, versionNo, slot, METRIC_FAILURE, "실패율", f, n);
            if ((double) p / n >= RATE_THRESHOLD && c.parseAlerted.compareAndSet(false, true))
                raise(mode, versionNo, slot, METRIC_PARSE, "파싱 실패율", p, n);
        } catch (Throwable t) {
            log.debug("🧪 [PROMPT-LAB] 조기 경보 판정 생략: {}", t.toString());
        }
    }

    private void raise(String mode, int versionNo, String slot, String metric, String label, long hits, long turns) {
        double rate = (double) hits / turns;
        String msg = String.format(Locale.ROOT, "%s v%d 칸 %s %s %.1f%% (첫 %d턴 중 %d건, 조기 경보 임계 %.0f%%) — 되돌리기·해제를 검토하라",
            mode, versionNo, slot, label, rate * 100, turns, hits, RATE_THRESHOLD * 100);
        alerts.computeIfAbsent(key(mode, versionNo), k -> new CopyOnWriteArrayList<>())
            .add(new PromptLabMetrics.Alert(mode, versionNo, slot, metric, rate, null, turns, 0, msg));
        log.warn("🧪 [PROMPT-LAB] 조기 경보 — {}", msg);
    }

    /** 그 버전의 조기 경보(없으면 빈 목록). */
    public List<PromptLabMetrics.Alert> alerts(String mode, int versionNo) {
        List<PromptLabMetrics.Alert> l = alerts.get(key(mode, versionNo));
        return l == null ? List.of() : List.copyOf(l);
    }

    /** 감시 칸 — 라이브 스냅샷이 그 버전일 때만 계산한다(다른 버전의 늦은 턴은 무시). 지난 버전의 카운터는 정리한다. */
    Set<String> watchedSlots(String mode, int versionNo) {
        String vk = key(mode, versionNo);
        Set<String> w = watched.get(vk);
        if (w != null) return w;
        PromptLabRuntime.LiveSnapshot snap = runtime == null ? null : runtime.snapshot(mode);
        if (snap == null || snap.versionNo() != versionNo || snap.config() == null) return null;
        PromptLabCatalog.ModeDef def = PromptLabCatalog.mode(mode);
        if (def == null) return null;
        Set<String> s = new LinkedHashSet<>();
        if (SlotCodeDefaults.changesPrompt(snap.config()) || codeDefaults == null) s.addAll(def.slots());
        else s.addAll(codeDefaults.slotsDifferingFromCode(mode, snap.config()));
        Set<String> frozen = Collections.unmodifiableSet(s);
        // 같은 모드의 지난 버전 상태 정리(경보 목록은 GET live가 라이브 버전만 보므로 함께 지운다)
        String prefix = mode + "/v";
        watched.keySet().removeIf(k -> k.startsWith(prefix) && !k.equals(vk));
        counters.keySet().removeIf(k -> k.startsWith(prefix) && !k.startsWith(vk + "/"));
        alerts.keySet().removeIf(k -> k.startsWith(prefix) && !k.equals(vk));
        watched.put(vk, frozen);
        return frozen;
    }
}
