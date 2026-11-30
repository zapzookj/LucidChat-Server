package com.spring.aichat.service.promptlab;

import com.spring.aichat.domain.promptlab.PromptLabRun;
import com.spring.aichat.domain.promptlab.PromptLabRunRepository;
import com.spring.aichat.domain.promptlab.PromptLabVersion;
import com.spring.aichat.domain.promptlab.PromptLabVersionRepository;
import com.spring.aichat.service.promptlab.PromptLabMetrics.AggRow;
import com.spring.aichat.service.promptlab.PromptLabMetrics.Alert;
import com.spring.aichat.service.promptlab.PromptLabMetrics.SlotMetrics;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * [프롬프트 실험실 1c · spec §6 metrics·§7] 버전 기간·기준선·감시. 계산은 {@link PromptLabMetrics}(순수).
 *
 * <p><b>버전 기간</b>: 버전 N의 턴 = {@code version_no = N}(CLEAR면 운영 코드 경로라 0)이고 {@code created_at}이
 * [N 행 시각, N+1 행 시각) 안인 라이브 턴. v0(첫 버전 이전)은 [아주 옛날, v1 행 시각). 라이브 버전 중에도 극장 방·조립 폴백·강등 턴은
 * 0으로 기록되므로 그 버전 지표에 섞이지 않는다.
 * <p><b>기준선</b>: 직전 버전(N−1) 기간을 칸마다 현재 버전에 턴이 있는 같은 (요일, 시) 칸으로 거른 것.
 * <p><b>감시</b>: 라이브 버전의 바뀐 칸(블록·추가 블록·캐시 정책이 바뀌었으면 모든 칸)마다 첫 200턴 vs 기준선 → 임계 초과면 WARN 로그(새 경보만)
 * + {@code GET live}의 alerts. 5분마다 점검한다.
 */
@Slf4j
@Service
public class PromptLabMetricsService {

    private static final LocalDateTime EPOCH = LocalDateTime.of(2000, 1, 1, 0, 0);

    private final PromptLabRunRepository runs;
    private final PromptLabVersionRepository versions;
    private final PromptLabRuntime runtime;
    /** [1단계 수리 · 상-1] 조기 경보(메모리 카운터) — null이면 생략. */
    private final PromptLabEarlyWatch earlyWatch;
    /** [1단계 수리 · 하-11] 감시 결과 캐시 유효 시간 = 점검 주기. GET live마다 DB를 다시 집계하지 않는다. */
    private final long cacheTtlMs;
    private final java.util.function.LongSupplier clock;
    /** 이미 WARN을 남긴 경보 키(중복 로그 방지). */
    private final Set<String> warned = ConcurrentHashMap.newKeySet();
    /** 모드 → (계산 시각, 주기 감시 경보). */
    private final Map<String, Cached> cache = new ConcurrentHashMap<>();

    private record Cached(long at, int versionNo, List<Alert> alerts) {}

    public PromptLabMetricsService(PromptLabRunRepository runs, PromptLabVersionRepository versions, PromptLabRuntime runtime) {
        this(runs, versions, runtime, null, 300_000L, System::currentTimeMillis);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public PromptLabMetricsService(PromptLabRunRepository runs, PromptLabVersionRepository versions, PromptLabRuntime runtime,
                                   PromptLabEarlyWatch earlyWatch,
                                   @org.springframework.beans.factory.annotation.Value("${prompt-lab.alerts.check-ms:300000}") long checkMs) {
        this(runs, versions, runtime, earlyWatch, checkMs, System::currentTimeMillis);
    }

    PromptLabMetricsService(PromptLabRunRepository runs, PromptLabVersionRepository versions, PromptLabRuntime runtime,
                            PromptLabEarlyWatch earlyWatch, long cacheTtlMs, java.util.function.LongSupplier clock) {
        this.runs = runs;
        this.versions = versions;
        this.runtime = runtime;
        this.earlyWatch = earlyWatch;
        this.cacheTtlMs = Math.max(cacheTtlMs, 1_000L);
        this.clock = clock;
    }

    /** 버전 기간. label = 실행 기록의 version_no(CLEAR·v0이면 0). */
    public record Period(int versionNo, String kind, int label, LocalDateTime from, LocalDateTime to) {}

    public record SlotReport(String slot, SlotMetrics current, SlotMetrics baseline) {}

    public record Report(String mode, Period period, Period baselinePeriod, List<SlotReport> slots, String note) {}

    /** 버전 기간(없는 번호면 null). */
    public Period period(String mode, int versionNo) {
        if (versionNo < 0) return null;
        LocalDateTime now = LocalDateTime.now().plusMinutes(1);
        if (versionNo == 0) {
            LocalDateTime to = versions.findByModeAndVersionNo(mode, 1).map(PromptLabVersion::getCreatedAt).orElse(now);
            return new Period(0, null, 0, EPOCH, to);
        }
        PromptLabVersion row = versions.findByModeAndVersionNo(mode, versionNo).orElse(null);
        if (row == null) return null;
        LocalDateTime to = versions.findByModeAndVersionNo(mode, versionNo + 1).map(PromptLabVersion::getCreatedAt).orElse(now);
        return new Period(versionNo, row.getKind(), row.isClear() ? 0 : versionNo, row.getCreatedAt(), to);
    }

    /** {@code GET metrics?mode=&versionNo=} — 칸별 지표 + 직전 버전 같은 요일·시간대 기준선. */
    public Report report(String mode, int versionNo) {
        Period p = period(mode, versionNo);
        if (p == null) return new Report(mode, null, null, List.of(), "버전 없음: v" + versionNo);
        List<AggRow> cur = aggregate(mode, p, p.from(), p.to());
        Period bp = versionNo > 0 ? period(mode, versionNo - 1) : null;
        Map<String, SlotMetrics> current = PromptLabMetrics.summarize(cur, null);
        Map<String, SlotMetrics> base = bp == null ? Map.of()
            : PromptLabMetrics.summarize(aggregate(mode, bp, bp.from(), bp.to()), PromptLabMetrics.buckets(cur));
        Set<String> slots = new TreeSet<>(current.keySet());
        slots.addAll(base.keySet());
        List<SlotReport> out = new ArrayList<>();
        for (String s : slots) out.add(new SlotReport(s, current.get(s), base.get(s)));
        String note = "CLEAR".equals(p.kind()) ? "CLEAR 버전 — 운영 코드 경로 턴(version_no=0)을 이 기간으로 잘라 보여 준다" : null;
        return new Report(mode, p, bp, out, note);
    }

    private List<AggRow> aggregate(String mode, Period p, LocalDateTime from, LocalDateTime to) {
        List<AggRow> rows = new ArrayList<>();
        for (Object[] r : runs.aggregate(mode, p.label(), from, to)) rows.add(AggRow.of(r));
        return rows;
    }

    // ━━━━━━━━━━ 감시 ━━━━━━━━━━

    /**
     * 라이브 버전의 감시 경보(주기 감시 + 조기 경보). 라이브가 없거나 CLEAR면 빈 목록. 예외를 던지지 않는다(상태 화면이 이것 때문에 죽으면 안 된다).
     * [1단계 수리 · 하-11] 주기 감시 결과는 점검 주기 동안 캐시한다 — {@code GET live}마다 기준선 전 기간을 다시 집계하지 않는다.
     * 조기 경보는 메모리라 매번 붙인다.
     */
    public List<Alert> alerts(String mode) {
        Cached c = cache.get(mode);
        List<Alert> periodic;
        int v;
        PromptLabRuntime.ModeStatus st = runtime == null ? null : runtime.status(mode);
        boolean sameVersion = c != null && (st == null || !st.runtimeEnabled() || st.liveVersionNo() == c.versionNo());   // 저장·되돌리기 직후엔 다시 계산
        if (c != null && sameVersion && clock.getAsLong() - c.at() < cacheTtlMs) {
            periodic = c.alerts();
            v = c.versionNo();
        } else {
            Cached fresh = compute(mode);
            periodic = fresh.alerts();
            v = fresh.versionNo();
        }
        if (earlyWatch == null || v <= 0) return periodic;
        List<Alert> early = earlyWatch.alerts(mode, v);
        if (early.isEmpty()) return periodic;
        List<Alert> out = new ArrayList<>(periodic);
        out.addAll(early);
        return out;
    }

    /** 주기 감시 1회 계산(캐시 갱신). 기준선 집계는 칸 수와 무관하게 1회. */
    Cached compute(String mode) {
        Cached result;
        try {
            PromptLabVersion live = versions.findTopByModeOrderByVersionNoDesc(mode).orElse(null);
            if (live == null || live.isClear() || live.getConfigJson() == null) {
                result = new Cached(clock.getAsLong(), live == null ? 0 : live.getVersionNo(), List.of());
            } else {
                int v = live.getVersionNo();
                Period base = period(mode, v - 1);
                List<AggRow> baseRows = null;   // 기준선 기간 집계 — 감시 칸이 몇 개든 1회만, 칸별 버킷 필터는 메모리에서
                List<Alert> out = new ArrayList<>();
                for (String slot : watchedSlots(mode, live)) {
                    List<PromptLabRun> first = runs.firstRuns(mode, v, slot, live.getCreatedAt(),
                        PageRequest.of(0, PromptLabMetrics.ALERT_WINDOW));
                    if (first.size() < PromptLabMetrics.MIN_ALERT_SAMPLE) continue;
                    // 첫 N턴 창 = [저장 시각, N번째 턴 시각] — DB 집계로 다시 묶어 기준선과 같은 요일·시 규칙을 쓴다
                    LocalDateTime to = first.get(first.size() - 1).getCreatedAt().plusNanos(1_000);
                    List<AggRow> cur = aggregate(mode, new Period(v, live.getKind(), v, live.getCreatedAt(), to),
                        live.getCreatedAt(), to).stream().filter(r -> slot.equals(r.slot())).toList();
                    SlotMetrics cm = PromptLabMetrics.summarize(cur, null).get(slot);
                    if (base != null && baseRows == null) baseRows = aggregate(mode, base, base.from(), base.to());
                    SlotMetrics b = base == null ? null
                        : PromptLabMetrics.summarize(baseRows, PromptLabMetrics.buckets(cur)).get(slot);
                    out.addAll(PromptLabMetrics.evaluate(mode, v, slot, cm, b));
                }
                for (Alert a : out) {
                    if (warned.add(a.key())) log.warn("🧪 [PROMPT-LAB] 감시 경보 — {}", a.message());
                }
                result = new Cached(clock.getAsLong(), v, List.copyOf(out));
            }
        } catch (Exception e) {
            log.warn("🧪 [PROMPT-LAB] {} 감시 계산 실패: {}", mode, e.toString());
            // 실패는 캐시하지 않는다(다음 호출에 다시 시도) — 직전 결과가 있으면 그것을 돌려준다
            Cached prev = cache.get(mode);
            return prev != null ? prev : new Cached(clock.getAsLong(), 0, List.of());
        }
        cache.put(mode, result);
        return result;
    }

    /** 감시 대상 칸 — 칸 설정만 바뀌었으면 그 칸들, 블록·추가 블록·캐시 정책이 바뀌었으면 모든 칸(프롬프트는 모든 칸이 쓴다). */
    List<String> watchedSlots(String mode, PromptLabVersion live) {
        PromptLabCatalog.ModeDef def = PromptLabCatalog.mode(mode);
        if (def == null) return List.of();
        PromptLabConfig after = parseOrEmpty(live.getConfigJson());
        PromptLabConfig before = versions.findByModeAndVersionNo(mode, live.getVersionNo() - 1)
            .map(PromptLabVersion::getConfigJson).map(PromptLabMetricsService::parseOrEmpty).orElse(PromptLabConfig.empty());
        PromptLabVersionService.Diff d = PromptLabVersionService.diff(mode, before, after, runtime.codeDefaults(mode));
        boolean prompt = !d.changedBlocks().isEmpty() || !d.addedBlocksAdded().isEmpty() || !d.addedBlocksRemoved().isEmpty()
            || !d.addedBlocksChanged().isEmpty() || d.cachePolicyChanged();
        return prompt ? def.slots() : d.changedSlots();
    }

    private static PromptLabConfig parseOrEmpty(String json) {
        if (json == null) return PromptLabConfig.empty();
        try {
            return PromptLabJson.parse(json);
        } catch (IllegalArgumentException e) {
            return PromptLabConfig.empty();
        }
    }

    /** 5분마다 런타임이 연결된 모드(자유·스토리·[3단계] 극장 배치)를 점검한다 — 새 경보만 WARN. 극장 배치 실패 = 배치 생성 실패(파싱 실패 포함). */
    @Scheduled(fixedDelayString = "${prompt-lab.alerts.check-ms:300000}", initialDelayString = "${prompt-lab.alerts.initial-delay-ms:120000}")
    public void checkAlerts() {
        if (!runtime.isEnabled()) return;
        for (String mode : PromptLabCatalog.modes()) compute(mode);   // 주기마다 1회 새로 계산(캐시 갱신)
    }
}
