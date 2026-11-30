package com.spring.aichat.service.promptlab;

import com.spring.aichat.domain.promptlab.PromptLabRun;
import com.spring.aichat.domain.promptlab.PromptLabRunRepository;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.sql.Timestamp;
import java.sql.Types;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * [프롬프트 실험실 1c · stage1 spec §7 · docs/67 §3 "실행 기록"] 턴 메타 기록기.
 *
 * <ul>
 *   <li><b>비동기 유한 큐</b>(기본 10,000): 넣기는 {@code offer}(대기 없음) — 넘치면 버리고 {@code dropped}를 센다.
 *       유저 턴 스레드는 DB를 기다리지 않는다.</li>
 *   <li><b>배치 insert</b>: 전용 데몬 스레드 1개가 2초마다 최대 500행씩 {@code JdbcTemplate.batchUpdate}로 쓴다
 *       (공용 스케줄러 풀을 막지 않는다). 쓰기 실패는 {@code failed}를 세고 로그(분당 1회)만 남긴다 — 재시도하지 않는다.</li>
 *   <li><b>14일 보존</b>: 하루 1회 {@code created_at < now-14d} 삭제. 시험 호출 요청 본문은 72시간(매시 정리, 행은 남김).</li>
 *   <li>어떤 공개 메서드도 예외를 던지지 않는다(기록 실패가 턴 실패가 되면 안 된다).</li>
 * </ul>
 * 라이브 턴({@code LIVE})은 메타만, 시험 호출·게이트 핑({@code TEST})만 요청 본문(키 없음)을 남긴다.
 */
@Slf4j
@Component
public class PromptLabRunRecorder {

    public static final int DEFAULT_CAPACITY = 10_000;
    static final int BATCH = 500;
    static final long FLUSH_INTERVAL_MS = 2_000;
    public static final int RETENTION_DAYS = 14;
    /** 실행 기록 error_kind — 파싱 실패(LLM은 응답했지만 JSON 계약 위반). */
    public static final String ERROR_PARSE = "parse";

    static final String INSERT_SQL = "INSERT INTO prompt_lab_runs (created_at, mode, slot, version_no, kind, provider, "
        + "request_model, response_model, fallback_used, fallback_reason, input_tokens, output_tokens, cached_tokens, "
        + "latency_ms, stop_reason, success, error_kind, request_body, run_key) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)";

    /**
     * 큐 한 칸 — 생성 시각을 넣는 순간에 고정한다(배치가 늦게 써도 턴 시각이 남는다). 문자열은 컬럼 길이로 자른다.
     * {@code runKey}: [3단계] 실행 식별 키(극장 배치 = "room:{id}/a{막}/c{챕터}/b{배치}", 채팅 턴은 null).
     */
    public record RunRow(LocalDateTime createdAt, String mode, String slot, Integer versionNo, String kind, String provider,
                         String requestModel, String responseModel, boolean fallbackUsed, String fallbackReason,
                         Integer inputTokens, Integer outputTokens, Integer cachedTokens, Long latencyMs,
                         String stopReason, boolean success, String errorKind, String requestBody, String runKey) {
        public RunRow(LocalDateTime createdAt, String mode, String slot, Integer versionNo, String kind, String provider,
                      String requestModel, String responseModel, boolean fallbackUsed, String fallbackReason,
                      Integer inputTokens, Integer outputTokens, Integer cachedTokens, Long latencyMs,
                      String stopReason, boolean success, String errorKind, String requestBody) {
            this(createdAt, mode, slot, versionNo, kind, provider, requestModel, responseModel, fallbackUsed, fallbackReason,
                inputTokens, outputTokens, cachedTokens, latencyMs, stopReason, success, errorKind, requestBody, null);
        }

        public RunRow {
            runKey = clip(runKey, 120);
            createdAt = createdAt == null ? LocalDateTime.now() : createdAt;
            mode = clip(mode, 20);
            slot = clip(slot == null ? "?" : slot, 20);
            kind = clip(kind, 8);
            provider = clip(provider, 20);
            requestModel = clip(requestModel, 100);
            responseModel = clip(responseModel, 100);
            fallbackReason = clip(fallbackReason, 80);   // 조합 사유(claude:timeout_thinking+ttft_vertex+lab_4xx_code 48자) 수용
            stopReason = clip(stopReason, 40);
            errorKind = clip(errorKind, 40);
            requestBody = PromptLabRun.KIND_TEST.equals(kind) ? requestBody : null;   // 라이브 턴은 본문을 남기지 않는다
        }
    }

    public record Stats(int queued, int capacity, long enqueued, long dropped, long written, long failed,
                        long lastPurged, LocalDateTime lastPurgeAt, long lastTestBodiesCleared,
                        LocalDateTime lastTestBodiesClearedAt) {}

    private final JdbcTemplate jdbc;
    private final PromptLabRunRepository repository;
    private final BlockingQueue<RunRow> queue;
    private final int capacity;
    private final ScheduledExecutorService flusher;
    private final AtomicLong enqueued = new AtomicLong();
    private final AtomicLong dropped = new AtomicLong();
    private final AtomicLong written = new AtomicLong();
    private final AtomicLong failed = new AtomicLong();
    private final AtomicLong lastDropWarnAt = new AtomicLong();
    private final AtomicLong lastFailWarnAt = new AtomicLong();
    private volatile long lastPurged = 0;
    private volatile LocalDateTime lastPurgeAt;

    @Autowired
    public PromptLabRunRecorder(JdbcTemplate jdbc, PromptLabRunRepository repository) {
        this(jdbc, repository, DEFAULT_CAPACITY, true);
    }

    /** @param startFlusher false면 백그라운드 스레드 없이 {@link #flush()}를 직접 부른다(테스트). */
    public PromptLabRunRecorder(JdbcTemplate jdbc, PromptLabRunRepository repository, int capacity, boolean startFlusher) {
        this.jdbc = jdbc;
        this.repository = repository;
        this.capacity = capacity;
        this.queue = new ArrayBlockingQueue<>(capacity);
        if (startFlusher) {
            this.flusher = Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "prompt-lab-runs");
                t.setDaemon(true);
                return t;
            });
            this.flusher.scheduleWithFixedDelay(this::flushQuietly, FLUSH_INTERVAL_MS, FLUSH_INTERVAL_MS, TimeUnit.MILLISECONDS);
        } else {
            this.flusher = null;
        }
    }

    // ━━━━━━━━━━ 넣기 (턴 스레드) ━━━━━━━━━━

    /** 라이브 턴 1회. {@code parsed}: 파싱 성공 true / 실패 false / LLM 실패라 파싱 전 null. */
    public void recordLive(ChatModelChain.Outcome o, Boolean parsed) {
        try {
            if (o == null) return;
            var r = o.result();
            boolean success = o.ok() && !Boolean.FALSE.equals(parsed);
            String errorKind = !o.ok() ? (o.errorKind() == null ? "error" : o.errorKind())
                : Boolean.FALSE.equals(parsed) ? ERROR_PARSE : null;
            String fallback = fallbackReason(o.claudeFailure(), o.fallbackReason());
            enqueue(new RunRow(null, o.mode(), o.slot(), o.versionNo(), PromptLabRun.KIND_LIVE, o.provider(),
                o.requestModel(), r == null ? null : r.responseModel(), fallback != null, fallback,
                r == null ? null : r.inputTokens(), r == null ? null : r.outputTokens(), r == null ? null : r.cachedTokens(),
                o.latencyMs(), r == null ? null : r.stopReason(), success, errorKind, null));
        } catch (Throwable t) {
            countFailure("라이브 기록 변환 실패", t);
        }
    }

    /**
     * 실행 기록의 폴백 사유 — Claude 단계가 답하지 못한 사유("claude:refusal" 등)와 OpenRouter 단계 사유(ttft_vertex·lab_4xx_code)를
     * "+"로 잇는다. 체인의 "claude_failed"는 앞의 claude:… 와 같은 뜻이라 뺀다. 폴백이 없으면 null.
     */
    static String fallbackReason(String claudeFailure, String chainReason) {
        List<String> parts = new ArrayList<>(2);
        if (claudeFailure != null) parts.add("claude:" + claudeFailure);
        if (chainReason != null && !"claude_failed".equals(chainReason)) parts.add(chainReason);
        if (parts.isEmpty()) return chainReason;   // claude_failed인데 사유 코드가 없는 경우(방어)
        return String.join("+", parts);
    }

    /** 큐에 넣는다. 넘치면 버리고 false. 예외를 던지지 않는다. */
    public boolean enqueue(RunRow row) {
        if (row == null) return false;
        try {
            if (queue.offer(row)) {
                enqueued.incrementAndGet();
                return true;
            }
        } catch (Throwable t) {
            // offer는 null 외에는 던지지 않는다 — 방어
        }
        long n = dropped.incrementAndGet();
        long now = System.currentTimeMillis();
        long last = lastDropWarnAt.get();
        if (now - last >= 60_000 && lastDropWarnAt.compareAndSet(last, now)) {
            log.warn("🧪 [PROMPT-LAB] 실행 기록 큐 가득 참({}) — 버림 누적 {}건", capacity, n);
        }
        return false;
    }

    // ━━━━━━━━━━ 쓰기 (전용 스레드) ━━━━━━━━━━

    /** 큐를 비울 때까지 배치로 쓴다. 쓴 행 수. 예외를 던지지 않는다. */
    public int flush() {
        int total = 0;
        while (true) {
            List<RunRow> batch = new ArrayList<>(BATCH);   // 배치마다 새 목록 — JDBC 쪽이 참조를 쥐어도 다음 배치가 덮지 않는다
            queue.drainTo(batch, BATCH);
            if (batch.isEmpty()) return total;
            try {
                insert(batch);
                written.addAndGet(batch.size());
                total += batch.size();
            } catch (Throwable t) {
                failed.addAndGet(batch.size());
                countFailure("실행 기록 배치 insert 실패(" + batch.size() + "행 버림)", t);
                return total;   // DB 장애 중엔 이번 주기를 끝낸다(다음 주기에 남은 것부터)
            }
        }
    }

    private void flushQuietly() {
        try {
            flush();
        } catch (Throwable t) {
            countFailure("flush", t);
        }
    }

    void insert(List<RunRow> rows) {
        jdbc.batchUpdate(INSERT_SQL, rows, rows.size(), (ps, r) -> {
            ps.setTimestamp(1, Timestamp.valueOf(r.createdAt()));
            ps.setString(2, r.mode());
            ps.setString(3, r.slot());
            setInt(ps, 4, r.versionNo());
            ps.setString(5, r.kind());
            ps.setString(6, r.provider());
            ps.setString(7, r.requestModel());
            ps.setString(8, r.responseModel());
            ps.setBoolean(9, r.fallbackUsed());
            ps.setString(10, r.fallbackReason());
            setInt(ps, 11, r.inputTokens());
            setInt(ps, 12, r.outputTokens());
            setInt(ps, 13, r.cachedTokens());
            if (r.latencyMs() == null) ps.setNull(14, Types.BIGINT); else ps.setLong(14, r.latencyMs());
            ps.setString(15, r.stopReason());
            ps.setBoolean(16, r.success());
            ps.setString(17, r.errorKind());
            ps.setString(18, r.requestBody());
            ps.setString(19, r.runKey());
        });
    }

    private static void setInt(java.sql.PreparedStatement ps, int i, Integer v) throws java.sql.SQLException {
        if (v == null) ps.setNull(i, Types.INTEGER); else ps.setInt(i, v);
    }

    // ━━━━━━━━━━ 보존 (하루 1회) ━━━━━━━━━━

    /** 14일 지난 행 삭제. 매일 04:17(서버 시각). 실패해도 다음 날 다시 한다. */
    @Scheduled(cron = "${prompt-lab.runs.retention-cron:0 17 4 * * *}")
    public void purgeExpired() {
        try {
            LocalDateTime cutoff = LocalDateTime.now().minusDays(RETENTION_DAYS);
            int n = repository.deleteOlderThan(cutoff);
            lastPurged = n;
            lastPurgeAt = LocalDateTime.now();
            log.info("🧪 [PROMPT-LAB] 실행 기록 보존 정리 — {} 이전 {}행 삭제", cutoff, n);
        } catch (Throwable t) {
            log.warn("🧪 [PROMPT-LAB] 실행 기록 보존 정리 실패: {}", t.toString());
        }
    }

    /** 시험 호출 요청 본문 보존 시간(설계 §3 "보존 72시간") — 메타 행은 {@value #RETENTION_DAYS}일. */
    public static final int TEST_BODY_RETENTION_HOURS = 72;

    /**
     * [1단계 수리 · 리뷰 하-8] 72시간 지난 시험 호출 행의 request_body를 지운다(행은 남긴다). 매시 23분 — 72시간 + 최대 1시간 안에 지워진다.
     * 실패해도 다음 시각에 다시 한다. 예외를 던지지 않는다.
     */
    @Scheduled(cron = "${prompt-lab.runs.body-purge-cron:0 23 * * * *}")
    public void purgeTestBodies() {
        try {
            LocalDateTime cutoff = LocalDateTime.now().minusHours(TEST_BODY_RETENTION_HOURS);
            int n = repository.clearTestBodiesOlderThan(cutoff);
            lastBodiesCleared = n;
            lastBodiesClearedAt = LocalDateTime.now();
            if (n > 0) log.info("🧪 [PROMPT-LAB] 시험 호출 요청 본문 정리 — {} 이전 {}행", cutoff, n);
        } catch (Throwable t) {
            log.warn("🧪 [PROMPT-LAB] 시험 호출 요청 본문 정리 실패: {}", t.toString());
        }
    }

    private volatile long lastBodiesCleared = 0;
    private volatile LocalDateTime lastBodiesClearedAt;

    public Stats stats() {
        return new Stats(queue.size(), capacity, enqueued.get(), dropped.get(), written.get(), failed.get(),
            lastPurged, lastPurgeAt, lastBodiesCleared, lastBodiesClearedAt);
    }

    @PreDestroy
    void shutdown() {
        if (flusher != null) flusher.shutdownNow();
        flushQuietly();   // 종료 직전 남은 행(가능한 만큼)
    }

    private void countFailure(String what, Throwable t) {
        long now = System.currentTimeMillis();
        long last = lastFailWarnAt.get();
        if (now - last >= 60_000 && lastFailWarnAt.compareAndSet(last, now)) {
            log.warn("🧪 [PROMPT-LAB] {} — {} (실패 누적 {}행)", what, t.toString(), failed.get());
        }
    }

    private static String clip(String s, int max) {
        return s == null || s.length() <= max ? s : s.substring(0, max);
    }
}
