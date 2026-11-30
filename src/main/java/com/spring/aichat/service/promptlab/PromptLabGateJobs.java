package com.spring.aichat.service.promptlab;

import com.spring.aichat.exception.BusinessException;
import com.spring.aichat.exception.ErrorCode;
import com.spring.aichat.exception.RateLimitException;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/**
 * [프롬프트 실험실 2단계 · 비동기 게이트] 저장 게이트를 요청 스레드 밖의 작업으로 돌린다 — 게이트는 LLM을 순차로 최대 8~10회(각 ≤120초)
 * 부르므로 요청 스레드에서 돌리면 프록시·axios 타임아웃에 걸린다(impl_1fix §6 #3).
 *
 * <ul>
 *   <li>메모리 작업 표(앱 컨테이너 1개 — 재시작하면 사라진다). 작업은 만든 관리자(username) 소유 — 다른 관리자는 403.</li>
 *   <li>유한 실행기: 스레드 {@value #THREADS}개 + 대기열 {@value #QUEUE}칸. 가득 차면 429.</li>
 *   <li>관리자·모드마다 활성(QUEUED·RUNNING) 작업은 1개 — 새 요청이 이전 작업을 취소한다.</li>
 *   <li>취소는 best-effort: 대기 중이면 대기열에서 빼고, 실행 중이면 다음 단계·다음 LLM 호출 전에 멈춘다(진행 중인 호출 하나는 끝까지 기다린다).
 *       취소된 작업이 끝내 토큰을 만들었으면 그 토큰을 지운다.</li>
 *   <li>끝난 작업(PASSED·FAILED·CANCELLED·ERROR)은 끝난 시각부터 {@value #KEEP_MINUTES}분 보관 후 지운다(조회·제출 때 쓸어 낸다).</li>
 *   <li>작업 스레드는 요청 트랜잭션·open-in-view 바인딩이 없다. 게이트의 DB 부분은 그대로 {@link PromptLabDbWorker}의 짧은 트랜잭션이다
 *       — LLM 호출 동안 DB 커넥션을 쥐지 않는다.</li>
 * </ul>
 */
@Slf4j
@Component
public class PromptLabGateJobs {

    public static final String QUEUED = "QUEUED";
    public static final String RUNNING = "RUNNING";
    public static final String PASSED = "PASSED";
    public static final String FAILED = "FAILED";
    public static final String CANCELLED = "CANCELLED";
    public static final String ERROR = "ERROR";
    /** 단계 상태(그 밖은 {@link PromptLabGate#STATE_OK} 등). */
    public static final String STEP_PENDING = "PENDING";
    public static final String STEP_RUNNING = "RUNNING";

    static final int THREADS = 2;
    static final int QUEUE = 4;
    static final int KEEP_MINUTES = 15;
    public static final long KEEP_MS = KEEP_MINUTES * 60_000L;
    /** 보관 작업 수 상한(방어) — 넘으면 429. */
    static final int MAX_JOBS = 200;
    static final int RETRY_AFTER_SECONDS = 30;
    /** 실행 시간 상한 — 게이트 최대 호출(약 10회 × 120초)에 여유를 둔 값. 넘으면 ERROR(조회·제출 때 판정). */
    public static final long MAX_RUN_MS = 30 * 60_000L;

    public static final String CANCEL_BY_ADMIN = "관리자가 취소했다";
    public static final String CANCEL_SUPERSEDED = "같은 모드의 새 게이트 실행으로 대체됐다";

    private static final List<String> KEYS = List.copyOf(PromptLabGate.STEPS.keySet());

    // ━━━━━━━━━━ 응답 ━━━━━━━━━━

    public record GateStep(String key, String label, String state, String detail, LocalDateTime startedAt, LocalDateTime endedAt) {}

    /**
     * @param stepIndex             실행 중이면 현재 단계의 0부터 센 위치({@code steps[stepIndex].key == step}), 대기 중이면 0, 끝났으면 {@code stepCount}
     * @param tokenExpiresInSeconds [2단계 통합] PASSED이고 토큰이 있을 때만 — 이 응답을 만든 순간 서버 기준 남은 초(내림, 최소 0).
     *                              시간대·브라우저 시계 차이와 무관하다(화면 = 받은 시각 + 이 값). 그 밖에는 null.
     */
    public record GateJob(String jobId, String mode, String configHash, String status, String step, String stepLabel,
                          int stepIndex, int stepCount, List<GateStep> steps, LocalDateTime startedAt, LocalDateTime endedAt,
                          PromptLabGate.GateResult result, String error, Long tokenExpiresInSeconds) {}

    /** 작업 본문 — 작업 id와 진행 기록기를 받아 게이트를 돌린다. */
    @FunctionalInterface
    public interface Work {
        PromptLabGate.GateResult run(String jobId, PromptLabGate.Progress progress);
    }

    // ━━━━━━━━━━ 상태 ━━━━━━━━━━

    private final Executor executor;
    private final ThreadPoolExecutor owned;
    private final Consumer<String> revokeToken;
    private final LongSupplier clock;
    private final Map<String, Job> jobs = new ConcurrentHashMap<>();

    @Autowired
    public PromptLabGateJobs(PromptLabGate gate) {
        this(newExecutor(), gate::consume, System::currentTimeMillis);
    }

    PromptLabGateJobs(Executor executor, Consumer<String> revokeToken, LongSupplier clock) {
        this.executor = executor;
        this.owned = executor instanceof ThreadPoolExecutor t ? t : null;
        this.revokeToken = revokeToken;
        this.clock = clock;
    }

    /** 스레드 {@value #THREADS}개·대기열 {@value #QUEUE}칸·넘치면 거절(→ 429). 스레드는 첫 작업 때 만든다(데몬). */
    static ThreadPoolExecutor newExecutor() {
        AtomicInteger n = new AtomicInteger();
        return new ThreadPoolExecutor(THREADS, THREADS, 0L, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(QUEUE), r -> {
            Thread t = new Thread(r, "prompt-lab-gate-" + n.incrementAndGet());
            t.setDaemon(true);
            return t;
        }, new ThreadPoolExecutor.AbortPolicy());
    }

    @PreDestroy
    void shutdown() {
        if (owned != null) owned.shutdownNow();
    }

    // ━━━━━━━━━━ API ━━━━━━━━━━

    /**
     * 작업을 만들어 실행기에 넣는다. 같은 관리자·모드의 활성 작업은 먼저 취소한다(대기 중이면 대기열 칸도 비운다).
     * 실행기가 가득 차면 {@link RateLimitException}(429).
     */
    public GateJob submit(String owner, String mode, String configHash, Work work) {
        sweep();
        Job job;
        List<Job> runningPrev = new ArrayList<>();
        synchronized (this) {
            if (jobs.size() >= MAX_JOBS)
                throw new RateLimitException("보관 중인 게이트 작업이 " + MAX_JOBS + "개를 넘었다 — 잠시 뒤 다시", RETRY_AFTER_SECONDS);
            // 대기 중인 이전 작업은 먼저 취소해 대기열 칸을 비운다. 실행 중인 이전 작업은 새 작업이 실행기에 들어간 뒤에 취소한다
            // — 429면 이전 작업이 그대로 살아 있게(리뷰 하-1)
            for (Job j : jobs.values()) {
                if (!j.owner.equals(owner) || !j.mode.equals(mode)) continue;
                if (j.queued()) cancel(j, CANCEL_SUPERSEDED);
                else runningPrev.add(j);
            }
            job = new Job(UUID.randomUUID().toString(), owner, mode, configHash);
            Job ref = job;
            job.task = () -> execute(ref, work);
            jobs.put(job.id, job);
        }
        try {
            executor.execute(job.task);
        } catch (RejectedExecutionException e) {
            jobs.remove(job.id);
            throw new RateLimitException("게이트 작업 대기열이 찼다(동시 " + THREADS + " · 대기 " + QUEUE + ") — 잠시 뒤 다시",
                RETRY_AFTER_SECONDS);
        }
        for (Job j : runningPrev) cancel(j, CANCEL_SUPERSEDED);   // 끝난 작업이면 아무 일도 없다
        log.info("🧪 [PROMPT-LAB] 게이트 작업 {} 제출 — {} {} by {}", job.id, mode, configHash, owner);
        return job.snapshot();
    }

    /** 작업 조회 — 없거나 만료면 404, 다른 관리자 것이면 403. */
    public GateJob get(String jobId, String username) {
        sweep();
        return owned(jobId, username).snapshot();
    }

    /** 취소(best-effort) — 이미 끝난 작업이면 그대로 돌려준다. */
    public GateJob cancel(String jobId, String username) {
        sweep();
        Job j = owned(jobId, username);
        cancel(j, CANCEL_BY_ADMIN);
        return j.snapshot();
    }

    int size() {
        return jobs.size();
    }

    private Job owned(String jobId, String username) {
        Job j = jobId == null ? null : jobs.get(jobId);
        if (j == null)
            throw new BusinessException(ErrorCode.NOT_FOUND, "게이트 작업 없음: " + jobId + " — 끝난 지 " + KEEP_MINUTES
                + "분이 지났거나 서버가 재시작됐다. 게이트를 다시 돌린다");
        if (!j.owner.equals(username))
            throw new BusinessException(ErrorCode.FORBIDDEN, "다른 관리자의 게이트 작업이다: " + jobId);
        return j;
    }

    private void cancel(Job j, String reason) {
        if (j.cancel(reason, clock.getAsLong()) && owned != null && j.task != null) owned.remove(j.task);   // 대기 중이었으면 칸을 비운다
    }

    /** 실행 시간 상한을 넘긴 작업을 ERROR로 끝내고, 끝난 지 {@link #KEEP_MS}가 지난 작업을 지운다. */
    void sweep() {
        long now = clock.getAsLong();
        jobs.values().forEach(j -> j.timeoutIfOverdue(now));
        jobs.values().removeIf(j -> j.expired(now));
    }

    private void execute(Job job, Work work) {
        if (!job.start(clock.getAsLong())) return;   // 대기 중에 취소됐다
        try {
            PromptLabGate.GateResult r = work.run(job.id, job);
            job.finish(r, clock.getAsLong(), revokeToken);
        } catch (PromptLabGate.Cancelled c) {
            job.stopped(clock.getAsLong());
        } catch (Throwable e) {   // 어떤 실패든 작업을 끝낸다 — RUNNING으로 남으면 화면이 영원히 폴링하고 보관 만료도 안 된다
            log.warn("🧪 [PROMPT-LAB] 게이트 작업 {} 오류: {}", job.id, e.toString());
            job.fail(e, clock.getAsLong());
            if (e instanceof Error err && !(e instanceof StackOverflowError)) throw err;
        }
    }

    // ━━━━━━━━━━ 작업 1건(가변 — 모든 읽기·쓰기는 this 잠금) ━━━━━━━━━━

    final class Job implements PromptLabGate.Progress {
        final String id;
        final String owner;
        final String mode;
        final String configHash;
        Runnable task;

        private String status = QUEUED;
        private int current = -1;
        private final String[] state = new String[KEYS.size()];
        private final String[] detail = new String[KEYS.size()];
        private final Long[] stepStart = new Long[KEYS.size()];
        private final Long[] stepEnd = new Long[KEYS.size()];
        private Long startedAt;
        private Long endedAt;
        private PromptLabGate.GateResult result;
        private String error;
        private volatile boolean cancelRequested;

        Job(String id, String owner, String mode, String configHash) {
            this.id = id;
            this.owner = owner;
            this.mode = mode;
            this.configHash = configHash;
            java.util.Arrays.fill(state, STEP_PENDING);
        }

        private boolean terminal() {
            return !QUEUED.equals(status) && !RUNNING.equals(status);
        }

        synchronized boolean expired(long now) {
            return endedAt != null && now - endedAt > KEEP_MS;
        }

        synchronized boolean queued() {
            return QUEUED.equals(status);
        }

        synchronized boolean start(long now) {
            if (!QUEUED.equals(status)) return false;
            status = RUNNING;
            startedAt = now;
            runner = Thread.currentThread();
            return true;
        }

        private Thread runner;

        /**
         * 취소 — 상태는 그 자리에서 CANCELLED로 끝내고, 시작하지 않은 단계는 SKIPPED, 진행 중인 단계도 SKIPPED로 닫는다(리뷰 중-1 —
         * 종료 상태에 RUNNING 단계를 남기지 않는다). 작업 스레드는 진행 중인 호출 1건을 끝낸 뒤 다음 확인에서 멈추고, 그 결과는 버린다.
         *
         * @return 대기 중이던 작업을 취소했으면 참(대기열에서 빼야 한다).
         */
        synchronized boolean cancel(String reason, long now) {
            if (terminal()) return false;
            boolean wasQueued = QUEUED.equals(status);
            cancelRequested = true;
            status = CANCELLED;
            endedAt = now;
            error = reason;
            closeOpenSteps(PromptLabGate.STATE_SKIPPED, "취소 요청 — 진행 중인 호출 1건은 끝까지 가고 결과는 버린다", now);
            return wasQueued;
        }

        /**
         * [리뷰 하-2] 실행 시간 상한 — 넘으면 ERROR로 끝내고 작업 스레드를 깨운다(best-effort: 응답 본문 읽기는 깨우기에 반응하지 않을 수 있다).
         * 잠금 안에서 깨우므로, 작업 스레드는 아직 이 작업의 finish·fail(같은 잠금)을 넘어가지 못한 상태다 — 다른 작업을 깨우지 않는다.
         */
        synchronized void timeoutIfOverdue(long now) {
            if (!RUNNING.equals(status) || startedAt == null || now - startedAt <= MAX_RUN_MS) return;
            cancelRequested = true;
            status = ERROR;
            endedAt = now;
            error = "실행 시간 상한 " + MAX_RUN_MS / 60_000 + "분 초과 — 응답이 멈춘 호출이 있었다. 게이트를 다시 돌린다";
            closeOpenSteps(PromptLabGate.STATE_FAIL, "시간 초과", now);
            if (runner != null) runner.interrupt();
        }

        synchronized void finish(PromptLabGate.GateResult r, long now, Consumer<String> revoke) {
            if (terminal()) {
                // 취소·시간 초과 뒤에 끝났다 — 토큰을 만들었으면 지우고 결과는 싣지 않는다(리뷰 하-3: passed=true인데 토큰 없는 결과를 내보내지 않는다)
                if (r != null && r.gateToken() != null) revoke.accept(r.gateToken());
                return;
            }
            result = r;
            status = r != null && r.passed() ? PASSED : FAILED;
            endedAt = now;
            closeOpenSteps(PromptLabGate.STATE_SKIPPED, null, now);
        }

        /** 게이트가 취소를 발견하고 멈췄다. */
        synchronized void stopped(long now) {
            if (!terminal()) {   // 취소 플래그 없이 Cancelled가 올 수는 없지만 방어
                status = CANCELLED;
                error = CANCEL_BY_ADMIN;
                endedAt = now;
            }
            closeOpenSteps(PromptLabGate.STATE_SKIPPED, "취소로 중단", now);
        }

        synchronized void fail(Throwable e, long now) {
            String msg = e.getClass().getSimpleName() + ": " + e.getMessage();
            if (msg.length() > 500) msg = msg.substring(0, 500);
            if (!terminal()) {
                status = ERROR;
                error = msg;
                endedAt = now;
            }
            for (int i = 0; i < state.length; i++) {
                if (STEP_RUNNING.equals(state[i])) {
                    state[i] = PromptLabGate.STATE_FAIL;
                    detail[i] = msg;
                    stepEnd[i] = now;
                } else if (STEP_PENDING.equals(state[i])) {
                    state[i] = PromptLabGate.STATE_SKIPPED;
                }
            }
        }

        private void closeOpenSteps(String runningTo, String note, long now) {
            for (int i = 0; i < state.length; i++) {
                if (STEP_RUNNING.equals(state[i])) {
                    state[i] = runningTo;
                    if (note != null) detail[i] = (detail[i] == null ? "" : detail[i] + " · ") + note;
                    stepEnd[i] = now;
                } else if (STEP_PENDING.equals(state[i])) {
                    state[i] = PromptLabGate.STATE_SKIPPED;
                }
            }
        }

        // ── Progress ──

        @Override
        public synchronized void begin(String step) {
            int i = KEYS.indexOf(step);
            if (i < 0 || terminal()) return;
            current = i;
            state[i] = STEP_RUNNING;
            detail[i] = null;
            stepStart[i] = clock.getAsLong();
        }

        @Override
        public synchronized void detail(String step, String d) {
            int i = KEYS.indexOf(step);
            if (i >= 0 && !terminal() && STEP_RUNNING.equals(state[i])) detail[i] = d;
        }

        /** 종료 상태(취소·시간 초과)가 된 뒤의 단계 종료는 무시한다 — 취소 뒤 토큰 단계가 OK로 덮이지 않게(리뷰 중-1). */
        @Override
        public synchronized void end(String step, String s, String d) {
            int i = KEYS.indexOf(step);
            if (i < 0 || terminal()) return;
            state[i] = s;
            detail[i] = d;
            if (stepStart[i] != null) stepEnd[i] = clock.getAsLong();
        }

        @Override
        public boolean cancelled() {
            return cancelRequested;
        }

        synchronized GateJob snapshot() {
            List<GateStep> steps = new ArrayList<>(KEYS.size());
            for (int i = 0; i < KEYS.size(); i++) {
                String k = KEYS.get(i);
                steps.add(new GateStep(k, PromptLabGate.STEPS.get(k), state[i], detail[i], time(stepStart[i]), time(stepEnd[i])));
            }
            boolean running = RUNNING.equals(status) && current >= 0;
            int idx = terminal() ? KEYS.size() : running ? current : 0;
            String key = running ? KEYS.get(current) : null;
            Long expiresIn = PASSED.equals(status) && result != null && result.gateToken() != null && result.expiresAtEpochMs() != null
                ? Math.max(0L, (result.expiresAtEpochMs() - clock.getAsLong()) / 1000) : null;
            return new GateJob(id, mode, configHash, status, key, key == null ? null : PromptLabGate.STEPS.get(key), idx,
                KEYS.size(), List.copyOf(steps), time(startedAt), time(endedAt), result, error, expiresIn);
        }
    }

    private static LocalDateTime time(Long ms) {
        return ms == null ? null : LocalDateTime.ofInstant(Instant.ofEpochMilli(ms), ZoneId.systemDefault());
    }
}
