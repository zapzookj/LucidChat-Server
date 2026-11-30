package com.spring.aichat.service.promptlab;

import com.spring.aichat.domain.chat.ChatRoom;
import com.spring.aichat.domain.promptlab.PromptLabVersionRepository;
import com.spring.aichat.exception.BusinessException;
import com.spring.aichat.exception.ErrorCode;
import com.spring.aichat.exception.RateLimitException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;

import static com.spring.aichat.service.promptlab.ModelChainRequestIdentityTest.*;
import static com.spring.aichat.service.promptlab.PromptLabGateTest.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * [프롬프트 실험실 2단계 · 비동기 게이트] 작업 수명 — 단계 진행·실제 시험 호출별 세부, PASSED면 쓸 수 있는 토큰, 소유자 403·모르는 작업 404,
 * 실행 중 취소(다음 호출 전에 멈춤·토큰 없음), 대기 중 취소(대기열 칸 반환), 429(스레드 2·대기 4), 관리자·모드당 활성 1개,
 * 끝난 뒤 15분 보관, 취소 뒤 끝난 토큰 회수, 오류.
 */
class PromptLabGateJobsTest {

    private final PromptLabRuntime runtime = mock(PromptLabRuntime.class);
    private final PromptLabVersionRepository versions = mock(PromptLabVersionRepository.class);
    private final PromptLabPreviewCollector collector = mock(PromptLabPreviewCollector.class);
    private final PromptLabTester tester = mock(PromptLabTester.class);
    private final SlotCodeDefaults codeDefaults = defaults(CLAUDE_PROD, props("http://x"));
    private final ChatRoom room = mock(ChatRoom.class);
    private final ChatRoom secretRoom = mock(ChatRoom.class);
    private final AtomicLong now = new AtomicLong(1_000_000);
    private final List<ThreadPoolExecutor> pools = new ArrayList<>();
    private PromptLabGate gate;

    /** 실제 시험 호출을 붙잡아 두는 빗장 — entered = 첫 호출 진입, release = 풀어 주기. */
    private final CountDownLatch entered = new CountDownLatch(1);
    private final CountDownLatch release = new CountDownLatch(1);
    private final AtomicInteger liveCalls = new AtomicInteger();

    /** 일반 칸 온도 변경 → 네 칸 모두 바뀜: 핑 2회 + 실제 시험 4회(일반 방 77 ×2, 시크릿 방 88 ×2). */
    private static final PromptLabConfig CFG = cfg("{\"slots\":{\"NORMAL\":{\"openrouter\":{\"temperature\":0.7}}}}");

    @BeforeEach
    void setUp() {
        when(runtime.codeDefaults(anyString())).thenAnswer(inv -> codeDefaults.forMode(inv.getArgument(0)));
        when(versions.findTopByModeOrderByVersionNoDesc(anyString())).thenReturn(Optional.empty());
        when(room.getId()).thenReturn(77L);
        when(secretRoom.getId()).thenReturn(88L);
        when(collector.sampleRooms(eq("FREE"), anyInt())).thenReturn(List.of(room));
        when(collector.collect(eq("FREE"), any(ChatRoom.class), anyBoolean(), anyBoolean(), isNull()))
            .thenAnswer(inv -> input(inv.getArgument(1), freeDefaults(), inv.getArgument(2)));
        when(collector.oracle(any())).thenAnswer(inv -> PromptLabPreviewCollector.join("FREE",
            ((PromptLabPreviewCollector.Input) inv.getArgument(0)).defaults()));
        when(collector.liveTestRoom("FREE", false)).thenReturn(room);
        when(collector.liveTestRoom("FREE", true)).thenReturn(secretRoom);
        when(collector.messages(any(), any(), any(), anyString())).thenReturn(SAMPLE_MESSAGES);
        when(tester.callOpenRouter(anyString(), anyString(), isNull(), any(), any(), eq("gate_ping"), isNull()))
            .thenReturn(okResult("openrouter"));
        when(tester.callOpenRouter(anyString(), anyString(), isNull(), any(), any(), eq(PromptLabGate.PURPOSE_LIVE), any()))
            .thenAnswer(inv -> {
                liveCalls.incrementAndGet();
                entered.countDown();
                assertTrue(release.await(10, TimeUnit.SECONDS), "빗장 시간 초과");
                return okResult("openrouter");
            });
        gate = new PromptLabGate(runtime, versions, collector, tester, codeDefaults, null, PromptLabDbWorker.direct(), now::get);
    }

    @AfterEach
    void tearDown() {
        release.countDown();
        pools.forEach(ThreadPoolExecutor::shutdownNow);
    }

    private PromptLabGateJobs pooled() {
        ThreadPoolExecutor pool = PromptLabGateJobs.newExecutor();
        pools.add(pool);
        return new PromptLabGateJobs(pool, gate::consume, now::get);
    }

    private PromptLabGateJobs direct() {
        return new PromptLabGateJobs(Runnable::run, gate::consume, now::get);
    }

    private PromptLabGateJobs.GateJob submitGate(PromptLabGateJobs jobs, String owner) {
        return jobs.submit(owner, "FREE", PromptLabGate.configHash("FREE", CFG), (id, p) -> gate.run("FREE", CFG, owner, p));
    }

    private static void await(BooleanSupplier cond, String what) throws InterruptedException {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (!cond.getAsBoolean()) {
            if (System.nanoTime() > end) fail("시간 초과: " + what);
            Thread.sleep(5);
        }
    }

    private static PromptLabGate.GateResult fake(boolean passed, String token) {
        return new PromptLabGate.GateResult("FREE", passed, token, null, "h", 0, null, List.of(), null, null, List.of(), List.of(),
            List.of(), List.of(), passed ? List.of() : List.of("실패"), null);
    }

    private static PromptLabGateJobs.GateStep step(PromptLabGateJobs.GateJob j, String key) {
        return j.steps().stream().filter(s -> s.key().equals(key)).findFirst().orElseThrow();
    }

    // ━━━━━━━━━━ 진행 → PASSED ━━━━━━━━━━

    @Test
    void progress_reportsEachStep_andLiveTestDetailPerCall_thenPassedWithUsableToken() throws Exception {
        PromptLabGateJobs jobs = pooled();
        PromptLabGateJobs.GateJob first = submitGate(jobs, "boss");
        assertThat(first.status()).isIn(PromptLabGateJobs.QUEUED, PromptLabGateJobs.RUNNING);
        assertThat(first.stepCount()).isEqualTo(9);
        assertThat(first.steps()).extracting(PromptLabGateJobs.GateStep::key)
            .containsExactly("mode", "static", "collect", "locked", "dryrun", "ping", "livetest", "warnings", "token");
        assertThat(first.steps()).extracting(PromptLabGateJobs.GateStep::label)
            .contains("정적 검증", "표본 방 수집", "출력 형식 1회", "표본 dry-run·오라클 대조", "바뀐 칸 핑", "표본 방 실제 시험", "경고 정리", "토큰 발급");
        assertThat(first.result()).isNull();
        assertNull(first.tokenExpiresInSeconds());

        assertTrue(entered.await(10, TimeUnit.SECONDS));
        PromptLabGateJobs.GateJob mid = jobs.get(first.jobId(), "boss");
        assertEquals(PromptLabGateJobs.RUNNING, mid.status());
        assertEquals("livetest", mid.step());
        assertEquals("표본 방 실제 시험", mid.stepLabel());
        assertEquals(6, mid.stepIndex());
        assertEquals("livetest", mid.steps().get(mid.stepIndex()).key());
        assertThat(mid.startedAt()).isNotNull();
        assertThat(mid.endedAt()).isNull();
        for (String k : List.of("mode", "collect", "locked", "dryrun", "ping"))
            assertEquals(PromptLabGate.STATE_OK, step(mid, k).state(), k + " " + step(mid, k).detail());
        assertThat(step(mid, "static").state()).isIn(PromptLabGate.STATE_OK, PromptLabGate.STATE_WARN);
        assertThat(step(mid, "collect").detail()).contains("[77]").contains("[77, 88]");
        assertThat(step(mid, "ping").detail()).startsWith("4건");
        PromptLabGateJobs.GateStep live = step(mid, "livetest");
        assertEquals(PromptLabGateJobs.STEP_RUNNING, live.state());
        assertThat(live.detail()).startsWith("1/4 · NORMAL · ");
        assertThat(live.startedAt()).isNotNull();
        assertEquals(PromptLabGateJobs.STEP_PENDING, step(mid, "warnings").state());
        assertEquals(PromptLabGateJobs.STEP_PENDING, step(mid, "token").state());

        release.countDown();
        await(() -> !PromptLabGateJobs.RUNNING.equals(jobs.get(first.jobId(), "boss").status()), "작업 종료");
        PromptLabGateJobs.GateJob done = jobs.get(first.jobId(), "boss");
        assertEquals(PromptLabGateJobs.PASSED, done.status(), String.valueOf(done.error()));
        assertNull(done.step());
        assertEquals(9, done.stepIndex());
        assertThat(done.endedAt()).isNotNull();
        assertThat(done.error()).isNull();
        // 실제 시험은 모두 통과했지만 이 단계에서 "CLAUDE_API_KEY 없음 — Claude 단계 생략" 경고가 났다 → WARN
        assertEquals(PromptLabGate.STATE_WARN, step(done, "livetest").state());
        assertThat(step(done, "livetest").detail()).contains("4건 · 실패 0");
        assertEquals(PromptLabGate.STATE_WARN, step(done, "warnings").state());   // Claude 키 없음·섀도 미상 경고
        assertEquals(PromptLabGate.STATE_OK, step(done, "token").state());
        assertThat(done.steps()).noneMatch(s -> PromptLabGateJobs.STEP_PENDING.equals(s.state())
            || PromptLabGateJobs.STEP_RUNNING.equals(s.state()));
        assertEquals(4, liveCalls.get());
        // 토큰 의미는 그대로 — 같은 모드·같은 설정·base v0이면 저장 검사 통과
        String token = done.result().gateToken();
        assertThat(token).isNotBlank();
        assertEquals(done.configHash(), done.result().configHash());
        // [2단계 통합] 만료 = 시간대 없는 epoch ms + 응답 시점 남은 초(서버 시계 기준)
        assertEquals(now.get() + PromptLabGate.TOKEN_TTL_MS, done.result().expiresAtEpochMs());
        assertEquals(PromptLabGate.TOKEN_TTL_MS / 1000, done.tokenExpiresInSeconds());
        now.addAndGet(61_500);
        assertEquals(PromptLabGate.TOKEN_TTL_MS / 1000 - 62, jobs.get(first.jobId(), "boss").tokenExpiresInSeconds());   // 내림
        now.addAndGet(PromptLabGate.TOKEN_TTL_MS);
        assertEquals(0L, jobs.get(first.jobId(), "boss").tokenExpiresInSeconds());   // 지나면 0(음수 아님)
        now.addAndGet(-PromptLabGate.TOKEN_TTL_MS - 61_500);
        gate.verify("FREE", token, CFG, 0);
    }

    @Test
    void failedGate_isFailed_skipsRemainingSteps_noToken() throws Exception {
        PromptLabGateJobs jobs = direct();
        PromptLabConfig bad = cfg("{\"slots\":{\"BOOST\":{\"openrouter\":{\"model\":\"google/typo\"}}}}");
        when(tester.callOpenRouter(anyString(), anyString(), isNull(), any(), any(), eq("gate_ping"), isNull()))
            .thenReturn(new PromptLabTester.Result("openrouter", "openrouter", "google/typo", null, false, false, "", null,
                null, null, null, 300, -1, "4xx", "HTTP 400: model not found"));
        PromptLabGateJobs.GateJob j = jobs.submit("boss", "FREE", PromptLabGate.configHash("FREE", bad),
            (id, p) -> gate.run("FREE", bad, "boss", p));
        assertEquals(PromptLabGateJobs.FAILED, j.status());
        assertEquals(PromptLabGate.STATE_FAIL, step(j, "ping").state());
        assertEquals(PromptLabGate.STATE_SKIPPED, step(j, "livetest").state());
        assertEquals(PromptLabGate.STATE_SKIPPED, step(j, "token").state());
        assertNull(j.result().gateToken());
        assertEquals(0, liveCalls.get());
    }

    // ━━━━━━━━━━ 소유자·404 ━━━━━━━━━━

    @Test
    void otherAdmin_is403_unknownJob_is404() {
        PromptLabGateJobs jobs = direct();
        PromptLabGateJobs.GateJob j = jobs.submit("boss", "FREE", "h", (id, p) -> fake(true, null));
        assertEquals(PromptLabGateJobs.PASSED, jobs.get(j.jobId(), "boss").status());
        var get = assertThrows(BusinessException.class, () -> jobs.get(j.jobId(), "intruder"));
        assertEquals(ErrorCode.FORBIDDEN, get.getErrorCode());
        var cancel = assertThrows(BusinessException.class, () -> jobs.cancel(j.jobId(), "intruder"));
        assertEquals(ErrorCode.FORBIDDEN, cancel.getErrorCode());
        var missing = assertThrows(BusinessException.class, () -> jobs.get("no-such-job", "boss"));
        assertEquals(ErrorCode.NOT_FOUND, missing.getErrorCode());
        // 끝난 작업 취소는 그대로 돌려준다
        assertEquals(PromptLabGateJobs.PASSED, jobs.cancel(j.jobId(), "boss").status());
    }

    // ━━━━━━━━━━ 취소 ━━━━━━━━━━

    @Test
    void cancelWhileRunning_isCancelledAtOnce_stopsBeforeNextCall_noToken() throws Exception {
        PromptLabGateJobs jobs = pooled();
        PromptLabGateJobs.GateJob j = submitGate(jobs, "boss");
        assertTrue(entered.await(10, TimeUnit.SECONDS));
        PromptLabGateJobs.GateJob c = jobs.cancel(j.jobId(), "boss");
        assertEquals(PromptLabGateJobs.CANCELLED, c.status());
        assertEquals(PromptLabGateJobs.CANCEL_BY_ADMIN, c.error());
        assertThat(c.endedAt()).isNotNull();
        assertEquals(9, c.stepIndex());
        assertNull(c.step());
        // 종료 상태에 RUNNING 단계를 남기지 않는다(리뷰 중-1) — 진행 중이던 단계도 그 자리에서 SKIPPED
        assertThat(c.steps()).noneMatch(s -> PromptLabGateJobs.STEP_RUNNING.equals(s.state())
            || PromptLabGateJobs.STEP_PENDING.equals(s.state()));
        assertEquals(PromptLabGate.STATE_SKIPPED, step(c, "livetest").state());
        assertThat(step(c, "livetest").detail()).startsWith("1/4 · NORMAL").contains("취소 요청");
        assertThat(step(c, "livetest").endedAt()).isNotNull();
        assertEquals(PromptLabGate.STATE_SKIPPED, step(c, "warnings").state());
        assertEquals(PromptLabGate.STATE_SKIPPED, step(c, "token").state());

        release.countDown();   // 진행 중인 호출 하나는 끝까지 — 그다음 호출 전에 멈춘다
        ThreadPoolExecutor pool = pools.get(0);
        await(() -> pool.getActiveCount() == 0, "작업 스레드 정지");
        PromptLabGateJobs.GateJob after = jobs.get(j.jobId(), "boss");
        assertEquals(PromptLabGateJobs.CANCELLED, after.status());
        assertEquals(c.steps(), after.steps());   // 작업 스레드가 멈추며 단계를 덮어쓰지 않았다
        assertNull(after.result());
        assertEquals(1, liveCalls.get());
    }

    @Test
    void runPastDeadline_isError_andWorkerIsInterrupted() throws Exception {
        PromptLabGateJobs jobs = pooled();
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch interrupted = new CountDownLatch(1);
        PromptLabGateJobs.GateJob j = jobs.submit("boss", "FREE", "h", (id, p) -> {
            p.begin(PromptLabGate.STEP_MODE);
            started.countDown();
            try {
                new CountDownLatch(1).await(10, TimeUnit.SECONDS);   // 멈춘 스트림
            } catch (InterruptedException e) {
                interrupted.countDown();
                throw new IllegalStateException("interrupted", e);
            }
            return fake(true, "never");
        });
        assertTrue(started.await(10, TimeUnit.SECONDS));
        now.addAndGet(PromptLabGateJobs.MAX_RUN_MS);
        assertEquals(PromptLabGateJobs.RUNNING, jobs.get(j.jobId(), "boss").status());   // 상한 정각은 아직
        now.addAndGet(1);
        PromptLabGateJobs.GateJob over = jobs.get(j.jobId(), "boss");
        assertEquals(PromptLabGateJobs.ERROR, over.status());
        assertThat(over.error()).contains("상한");
        assertEquals(PromptLabGate.STATE_FAIL, step(over, "mode").state());
        assertEquals(PromptLabGate.STATE_SKIPPED, step(over, "token").state());
        assertTrue(interrupted.await(10, TimeUnit.SECONDS));
        await(() -> pools.get(0).getActiveCount() == 0, "작업 스레드 정지");
        PromptLabGateJobs.GateJob after = jobs.get(j.jobId(), "boss");
        assertEquals(PromptLabGateJobs.ERROR, after.status());
        assertThat(after.error()).contains("상한");   // 뒤늦은 예외가 오류 문구를 덮지 않는다
    }

    @Test
    void cancelledJobThatStillIssuedToken_revokesIt() {
        List<String> revoked = new ArrayList<>();
        PromptLabGateJobs jobs = new PromptLabGateJobs(Runnable::run, revoked::add, now::get);
        IdHolder id = new IdHolder();
        PromptLabGateJobs.GateJob j = jobs.submit("boss", "FREE", "h", (jobId, p) -> {
            id.value = jobId;
            jobs.cancel(jobId, "boss");   // 마지막 호출 중에 취소가 들어왔다
            return fake(true, "tok-late");
        });
        assertEquals(j.jobId(), id.value);
        assertEquals(PromptLabGateJobs.CANCELLED, j.status());
        assertThat(revoked).containsExactly("tok-late");
        assertNull(j.result());   // passed=true인데 토큰 없는 결과를 내보내지 않는다(리뷰 하-3)
    }

    private static final class IdHolder {
        String value;
    }

    @Test
    void queueFull_is429_cancellingQueuedJobFreesItsSlot_andItNeverRuns() throws Exception {
        PromptLabGateJobs jobs = pooled();
        CountDownLatch started = new CountDownLatch(2);
        CountDownLatch hold = new CountDownLatch(1);
        AtomicInteger ran = new AtomicInteger();
        PromptLabGateJobs.Work blocking = (id, p) -> {
            ran.incrementAndGet();
            started.countDown();
            try {
                assertTrue(hold.await(10, TimeUnit.SECONDS));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return fake(true, null);
        };
        List<PromptLabGateJobs.GateJob> submitted = new ArrayList<>();
        for (int i = 0; i < 2; i++) submitted.add(jobs.submit("admin" + i, "FREE", "h", blocking));
        assertTrue(started.await(10, TimeUnit.SECONDS));   // 스레드 2개 점유
        for (int i = 2; i < 6; i++) submitted.add(jobs.submit("admin" + i, "FREE", "h", blocking));   // 대기 4칸
        assertThat(submitted.subList(2, 6)).allMatch(j -> PromptLabGateJobs.QUEUED.equals(j.status()) && j.stepIndex() == 0);
        var full = assertThrows(RateLimitException.class, () -> jobs.submit("admin6", "FREE", "h", blocking));
        assertEquals(PromptLabGateJobs.RETRY_AFTER_SECONDS, full.getRetryAfterSeconds());
        assertEquals(6, jobs.size());   // 거절된 작업은 표에 남지 않는다
        // 실행 중인 같은 관리자·모드 작업은 새 작업이 거절되면 살아 있다(리뷰 하-1)
        assertThrows(RateLimitException.class, () -> jobs.submit("admin0", "FREE", "h", blocking));
        assertEquals(PromptLabGateJobs.RUNNING, jobs.get(submitted.get(0).jobId(), "admin0").status());
        assertEquals(6, jobs.size());

        PromptLabGateJobs.GateJob queued = jobs.cancel(submitted.get(3).jobId(), "admin3");
        assertEquals(PromptLabGateJobs.CANCELLED, queued.status());
        assertNull(queued.startedAt());
        assertThat(queued.steps()).allMatch(s -> PromptLabGate.STATE_SKIPPED.equals(s.state()));
        PromptLabGateJobs.GateJob seventh = jobs.submit("admin6", "FREE", "h", blocking);   // 비운 칸에 들어간다
        assertEquals(PromptLabGateJobs.QUEUED, seventh.status());

        hold.countDown();
        for (int i = 0; i < 6; i++) {
            if (i == 3) continue;
            String jobId = submitted.get(i).jobId(), owner = "admin" + i;
            await(() -> PromptLabGateJobs.PASSED.equals(jobs.get(jobId, owner).status()), "종료 " + owner);
        }
        await(() -> PromptLabGateJobs.PASSED.equals(jobs.get(seventh.jobId(), "admin6").status()), "일곱째 종료");
        assertEquals(6, ran.get());   // 취소된 대기 작업은 돌지 않았다
        assertEquals(PromptLabGateJobs.CANCELLED, jobs.get(queued.jobId(), "admin3").status());
    }

    @Test
    void oneActiveJobPerAdminAndMode_newSubmitCancelsThePreviousOne() throws Exception {
        PromptLabGateJobs jobs = pooled();
        CountDownLatch hold = new CountDownLatch(1);
        PromptLabGateJobs.Work blocking = (id, p) -> {
            try {
                assertTrue(hold.await(10, TimeUnit.SECONDS));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return fake(true, null);
        };
        PromptLabGateJobs.GateJob a = jobs.submit("boss", "FREE", "h1", blocking);
        PromptLabGateJobs.GateJob story = jobs.submit("boss", "STORY", "h2", blocking);
        PromptLabGateJobs.GateJob other = jobs.submit("ops2", "FREE", "h3", blocking);
        PromptLabGateJobs.GateJob b = jobs.submit("boss", "FREE", "h4", blocking);

        PromptLabGateJobs.GateJob aNow = jobs.get(a.jobId(), "boss");
        assertEquals(PromptLabGateJobs.CANCELLED, aNow.status());
        assertEquals(PromptLabGateJobs.CANCEL_SUPERSEDED, aNow.error());
        assertThat(jobs.get(story.jobId(), "boss").status()).isIn(PromptLabGateJobs.QUEUED, PromptLabGateJobs.RUNNING);   // 다른 모드
        assertThat(jobs.get(other.jobId(), "ops2").status()).isIn(PromptLabGateJobs.QUEUED, PromptLabGateJobs.RUNNING);  // 다른 관리자
        assertThat(jobs.get(b.jobId(), "boss").status()).isIn(PromptLabGateJobs.QUEUED, PromptLabGateJobs.RUNNING);
        hold.countDown();
        await(() -> PromptLabGateJobs.PASSED.equals(jobs.get(b.jobId(), "boss").status()), "새 작업 종료");
        assertEquals(PromptLabGateJobs.CANCELLED, jobs.get(a.jobId(), "boss").status());   // 끝난 뒤에도 덮어쓰지 않는다
    }

    // ━━━━━━━━━━ 보관·오류 ━━━━━━━━━━

    @Test
    void finishedJobs_areKept15Minutes_thenEvicted() {
        PromptLabGateJobs jobs = direct();
        PromptLabGateJobs.GateJob passed = jobs.submit("boss", "FREE", "h", (id, p) -> fake(true, null));
        PromptLabGateJobs.GateJob failed = jobs.submit("boss", "STORY", "h", (id, p) -> fake(false, null));
        assertEquals(PromptLabGateJobs.PASSED, passed.status());
        assertEquals(PromptLabGateJobs.FAILED, failed.status());
        now.addAndGet(PromptLabGateJobs.KEEP_MS);
        assertEquals(PromptLabGateJobs.PASSED, jobs.get(passed.jobId(), "boss").status());
        now.addAndGet(1);
        var gone = assertThrows(BusinessException.class, () -> jobs.get(passed.jobId(), "boss"));
        assertEquals(ErrorCode.NOT_FOUND, gone.getErrorCode());
        assertEquals(0, jobs.size());
    }

    @Test
    void unexpectedException_isError_withMessage_andOpenStepsClosed() {
        PromptLabGateJobs jobs = direct();
        PromptLabGateJobs.GateJob j = jobs.submit("boss", "FREE", "h", (id, p) -> {
            p.begin(PromptLabGate.STEP_MODE);
            p.end(PromptLabGate.STEP_MODE, PromptLabGate.STATE_OK, "FREE");
            p.begin(PromptLabGate.STEP_STATIC);
            throw new IllegalStateException("DB 끊김");
        });
        assertEquals(PromptLabGateJobs.ERROR, j.status());
        assertThat(j.error()).contains("DB 끊김");
        assertThat(j.endedAt()).isNotNull();
        assertEquals(PromptLabGate.STATE_OK, step(j, "mode").state());
        assertEquals(PromptLabGate.STATE_FAIL, step(j, "static").state());
        assertEquals(PromptLabGate.STATE_SKIPPED, step(j, "token").state());
        assertNull(j.result());
    }
}
