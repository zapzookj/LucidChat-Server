package com.spring.aichat.service.promptlab;

import com.spring.aichat.domain.chat.ChatRoom;
import com.spring.aichat.domain.promptlab.PromptLabVersion;
import com.spring.aichat.domain.promptlab.PromptLabVersionRepository;
import com.spring.aichat.dto.openai.OpenAiMessage;
import com.spring.aichat.external.ClaudeChatStreamClient.ClaudeCall;
import com.spring.aichat.service.prompt.fragment.PromptFragment;
import com.spring.aichat.service.prompt.fragment.PromptShadowComparator;
import com.spring.aichat.service.promptlab.PromptLabCatalog.BlockDef;
import com.spring.aichat.service.promptlab.PromptLabCatalog.ModeDef;
import com.spring.aichat.service.promptlab.PromptLabConfig.EffectiveSlot;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;
import java.util.function.UnaryOperator;

/**
 * [프롬프트 실험실 1c · spec §6 gate · docs/67 §2-5 저장 게이트 · 1단계 수리] 저장 버튼을 켜는 서버 게이트. 아래 단계를 순서대로 모두 통과해야
 * gateToken을 준다.
 *
 * <ol>
 *   <li><b>연결된 모드만</b> — [3단계] 자유·스토리·극장 배치 모두 연결. 극장 배치는 표본 = 최근 극장 방(없으면 내장 표본 {@link TheaterLabInputs}),
 *       오라클 = LegacyTheaterPromptAssembler + 생성기 이음(system·user 바이트), 핑 = 칸 모델이 이기는 칸만, 실제 시험 = completeJson +
 *       LlmSceneBatchOutput 파싱 + 씬 1개 이상.</li>
 *   <li><b>정적 검증</b> — {@link PromptLabValidator}(칸 코드 기본값·시크릿 모델 허용 목록 기준). 오류가 있으면 나머지를 하지 않는다.</li>
 *   <li><b>잠금 블록 정확히 1회</b> — 모든 조건 축 조합(자유 2^6·스토리 2^4)에서 잠금 블록이 id로 정확히 한 번 놓이는지 기호적으로,
 *       그리고 직접 쓰기 본문·추가 블록에 잠금 직접 쓰기 블록의 기본 본문이 복사돼 있지 않은지.</li>
 *   <li><b>표본 방 dry-run</b> — 모드별 최근 활성 방 최대 {@value PromptLabPreviewCollector#SAMPLE_ROOMS}개 × (시크릿 on/off[, 오프닝 on/off])를
 *       읽기 전용 트랜잭션에서 실제 조립. 설정 적용 단계의 렌더 예외 0, 실제 렌더에서 잠금 블록 본문 횟수 = 코드 경로.</li>
 *   <li><b>오라클 대조</b>(리뷰 중-2) — 같은 표본에서 <b>빈 설정</b> 렌더(실험실 경로의 기본 본문 = 0c 조각 경로)를 동결 오라클(Legacy*)과
 *       바이트 비교한다(0단계 섀도와 같은 비교). 라이브 버전이 생기면 그 모드는 섀도의 "불일치 시 오라클 대체"를 잃으므로, 조각 경로가
 *       오라클과 다르면 실패. 불일치면 한 번 다시 렌더해 같아지면 "불안정"(경고)으로 센다. 섀도 누적 관측이 부족하거나 불일치가 있었으면 경고.</li>
 *   <li><b>바뀐 칸 핑</b>(값싼 사전 확인) — 라이브 대비 실효값이 바뀐 칸마다 코드 기본값과 다른 단계를 고정 문장으로 1회 호출.
 *       모델 id·권한 오류를 비싼 시험 전에 거른다. 성공은 단계 설정으로 10분 캐시.</li>
 *   <li><b>표본 방 실제 프롬프트 시험</b>(리뷰 상-1) — 칸 실효 체인이 코드 기본값과 다른 모든 칸 + (블록·추가 블록·캐시 정책이 바뀌었으면) NORMAL 칸.
 *       그 모드의 표본 방(일반 칸 = 시크릿 실효 off 방, 시크릿 칸 = 시크릿 실효 on 방 — 없으면 그 칸 실패)에서 <b>실제로 조립한 메시지</b>로
 *       칸 체인의 각 단계(Claude가 있고 키가 있으면 Claude, 그리고 마지막 단계 OpenRouter)를 1회씩 호출한다({@link PromptLabTester}:
 *       폴백·서킷·쿨다운 없음). HTTP 성공 + 라이브 턴 파서 통과 + 씬 1개 이상이어야 한다. 성공은 (정규 설정 해시, 칸, 단계)로 10분 캐시.</li>
 * </ol>
 * gateToken = 서버 메모리 표(모드·설정 해시·baseVersion·만료 10분). 저장 시 같은 모드·같은 설정 해시인지 확인하고, 커밋 후 지운다(1회용).
 * 앱 컨테이너가 1개라 메모리 표로 충분하다 — 재시작하면 토큰은 사라지고 게이트를 다시 돌린다.
 *
 * <p>[2단계 · 비동기 게이트] HTTP 경로는 {@link PromptLabGateJobs}의 작업 스레드에서 {@link #run(String, PromptLabConfig, String, Progress)}를
 * 돌린다(요청 스레드·요청 트랜잭션 밖). 단계 키·이름은 {@link #STEPS}, 진행·취소는 {@link Progress}.
 */
@Slf4j
@Component
public class PromptLabGate {

    public static final long TOKEN_TTL_MS = 10 * 60_000L;
    public static final long PING_TTL_MS = 10 * 60_000L;
    public static final long LIVE_TTL_MS = 10 * 60_000L;
    static final int MAX_TICKETS = 200;
    static final int PROBE_MIN = 40;
    static final int PROBE_LEN = 80;
    static final int MAX_REPORTED_FAILURES = 30;
    /** 섀도 누적 관측 하한 — 기동 이후 이보다 적게 대조했으면 경고. */
    public static final long SHADOW_MIN_COMPARED = 500;

    /** 실제 프롬프트 시험의 이번 턴 유저 메시지(고정 — 모드 공통, 어떤 방에서도 자연스러운 문장). */
    public static final String LIVE_TEST_MESSAGE = "(주변을 천천히 둘러보며) 지금 뭐 하고 있었어?";
    public static final String PURPOSE_LIVE = "gate_live";

    static final List<OpenAiMessage> PING_MESSAGES = List.of(
        OpenAiMessage.system("This is an automated connectivity check for a chat model configuration. "
            + "Reply with exactly this JSON object and nothing else: {\"scenes\":[]}"),
        OpenAiMessage.user("ping"));

    private final PromptLabRuntime runtime;
    private final PromptLabVersionRepository versions;
    private final PromptLabPreviewCollector collector;
    private final PromptLabTester tester;
    private final SlotCodeDefaults codeDefaults;
    private final TransactionTemplate readOnlyTx;
    private final PromptLabDbWorker db;
    private final LongSupplier clock;
    /** 0단계 섀도 — 누적 관측 경고용(null = 상태 미상 경고). */
    private final PromptShadowComparator shadow;
    /** [3단계] 극장 배치 입력(실제 극장 방 / 내장 표본) — null이면 극장 dry-run·실제 시험은 미측정(실패). */
    private TheaterLabInputs theaterInputs;

    private final Map<String, Ticket> tickets = new ConcurrentHashMap<>();
    private final Map<String, Long> pingCache = new ConcurrentHashMap<>();   // 핑 성공 캐시: 단계 설정 키 → 만료 시각
    private final Map<String, Long> liveCache = new ConcurrentHashMap<>();   // 실제 프롬프트 시험 성공: 해시|칸|단계 → 만료 시각

    @Autowired
    public PromptLabGate(PromptLabRuntime runtime, PromptLabVersionRepository versions, PromptLabPreviewCollector collector,
                         PromptLabTester tester, SlotCodeDefaults codeDefaults, PlatformTransactionManager txm,
                         PromptLabDbWorker db, PromptShadowComparator shadow, TheaterLabInputs theaterInputs) {
        this(runtime, versions, collector, tester, codeDefaults, readOnly(txm), db, System::currentTimeMillis, shadow);
        this.theaterInputs = theaterInputs;
    }

    /** [3단계] 테스트용 — 극장 입력 수집기 주입. */
    PromptLabGate withTheaterInputs(TheaterLabInputs inputs) {
        this.theaterInputs = inputs;
        return this;
    }

    PromptLabGate(PromptLabRuntime runtime, PromptLabVersionRepository versions, PromptLabPreviewCollector collector,
                  PromptLabTester tester, SlotCodeDefaults codeDefaults, TransactionTemplate readOnlyTx, PromptLabDbWorker db,
                  LongSupplier clock) {
        this(runtime, versions, collector, tester, codeDefaults, readOnlyTx, db, clock, null);
    }

    PromptLabGate(PromptLabRuntime runtime, PromptLabVersionRepository versions, PromptLabPreviewCollector collector,
                  PromptLabTester tester, SlotCodeDefaults codeDefaults, TransactionTemplate readOnlyTx, PromptLabDbWorker db,
                  LongSupplier clock, PromptShadowComparator shadow) {
        this.runtime = runtime;
        this.versions = versions;
        this.collector = collector;
        this.tester = tester;
        this.codeDefaults = codeDefaults;
        this.readOnlyTx = readOnlyTx;
        this.db = db == null ? PromptLabDbWorker.direct() : db;
        this.clock = clock;
        this.shadow = shadow;
    }

    static TransactionTemplate readOnly(PlatformTransactionManager txm) {
        if (txm == null) return null;
        TransactionTemplate t = new TransactionTemplate(txm);
        t.setReadOnly(true);
        return t;
    }

    // ━━━━━━━━━━ 진행 단계 (비동기 게이트 작업 · 2단계) ━━━━━━━━━━

    public static final String STEP_MODE = "mode";
    public static final String STEP_STATIC = "static";
    public static final String STEP_COLLECT = "collect";
    public static final String STEP_LOCKED = "locked";
    public static final String STEP_DRYRUN = "dryrun";
    public static final String STEP_PING = "ping";
    public static final String STEP_LIVETEST = "livetest";
    public static final String STEP_WARNINGS = "warnings";
    public static final String STEP_TOKEN = "token";

    /** 단계 키 → 화면 이름(실행 순서). */
    public static final Map<String, String> STEPS;

    static {
        LinkedHashMap<String, String> m = new LinkedHashMap<>();
        m.put(STEP_MODE, "연결된 모드 확인");
        m.put(STEP_STATIC, "정적 검증");
        m.put(STEP_COLLECT, "표본 방 수집");
        m.put(STEP_LOCKED, "출력 형식 1회");
        m.put(STEP_DRYRUN, "표본 dry-run·오라클 대조");
        m.put(STEP_PING, "바뀐 칸 핑");
        m.put(STEP_LIVETEST, "표본 방 실제 시험");
        m.put(STEP_WARNINGS, "경고 정리");
        m.put(STEP_TOKEN, "토큰 발급");
        STEPS = Collections.unmodifiableMap(m);
    }

    public static final String STATE_OK = "OK";
    public static final String STATE_WARN = "WARN";
    public static final String STATE_FAIL = "FAIL";
    public static final String STATE_SKIPPED = "SKIPPED";

    /**
     * 게이트 진행 기록기 — 단계 시작·세부·종료를 받고, 취소 여부를 알려 준다. 게이트는 단계 사이와 LLM 호출 사이에
     * {@link #cancelled()}를 보고 참이면 {@link Cancelled}를 던진다(진행 중인 호출 하나는 끝까지 기다린다 — best-effort).
     * 기본 구현은 아무것도 하지 않는다(동기 호출·테스트).
     */
    public interface Progress {
        Progress NONE = new Progress() {};

        default void begin(String step) {}

        default void detail(String step, String detail) {}

        default void end(String step, String state, String detail) {}

        default boolean cancelled() {
            return false;
        }

        /**
         * 표본 방이 정해진 뒤, 표본 방 대화를 외부 LLM으로 보내기 <b>전</b>(감사용 — 열린 항목 #4). 예외를 던지면 게이트가 멈춘다.
         *
         * @param dryRunRoomIds   dry-run·오라클 대조에 쓴 방
         * @param liveTestRoomIds 실제 프롬프트 시험에 쓸 방(시크릿 실효 off·on 순, 없으면 빠짐)
         */
        default void samples(List<Long> dryRunRoomIds, List<Long> liveTestRoomIds) {}

        /** {@code base}를 그대로 넘기고 {@link #samples}만 {@code onSamples}로 보내는 기록기. */
        static Progress withSamples(Progress base, java.util.function.BiConsumer<List<Long>, List<Long>> onSamples) {
            Progress b = base == null ? NONE : base;
            return new Progress() {
                @Override public void begin(String step) { b.begin(step); }
                @Override public void detail(String step, String detail) { b.detail(step, detail); }
                @Override public void end(String step, String state, String detail) { b.end(step, state, detail); }
                @Override public boolean cancelled() { return b.cancelled(); }
                @Override public void samples(List<Long> dry, List<Long> live) {
                    b.samples(dry, live);
                    if (onSamples != null) onSamples.accept(dry, live);
                }
            };
        }
    }

    /** 취소 요청을 단계·호출 사이에서 발견했다 — 게이트를 그 자리에서 멈춘다(토큰 없음). */
    public static final class Cancelled extends RuntimeException {
        public Cancelled() {
            super("게이트 취소됨", null, false, false);
        }
    }

    private static void checkpoint(Progress p) {
        if (p.cancelled()) throw new Cancelled();
    }

    /** 취소 확인 → 단계 시작. */
    private static void begin(Progress p, String step) {
        checkpoint(p);
        p.begin(step);
    }

    // ━━━━━━━━━━ 결과 타입 ━━━━━━━━━━

    /** 게이트 통과 기록 — 모드·설정 해시·게이트 시점 라이브 번호(baseVersion)에 묶인다(리뷰 하-2). */
    record Ticket(String mode, String configHash, int baseVersion, long expiresAt, String gatedBy) {}

    /**
     * 실제 프롬프트 시험 표본 1벌(시크릿 실효 상태별). messages가 null이면 {@code missing}이 사유.
     * [3단계] 극장 배치: messages = [system, user], {@code sampleId} = 내장 표본(실제 방이면 null),
     * {@code codeModelNormal/Boost} = 그 칸이었다면의 리졸버 모델.
     */
    record LiveSample(Long roomId, List<OpenAiMessage> messages, UnaryOperator<String> mask, String missing, String sampleId,
                      String codeModelNormal, String codeModelBoost) {
        LiveSample(Long roomId, List<OpenAiMessage> messages, UnaryOperator<String> mask, String missing) {
            this(roomId, messages, mask, missing, null, null, null);
        }
    }

    /** [3단계] 극장 배치 DB 부분 — dry-run 결과 + 실제 시험 표본(키 false 하나 — 극장은 시크릿 칸이 없다). */
    private record TheaterPart(DryRun dry, Map<Boolean, LiveSample> samples) {}

    /** 요청 스레드 밖(DB 워커)에서 모은 것. */
    private record DbPart(int baseVersion, PromptLabConfig liveCfg, DryRun dry, Map<Boolean, LiveSample> samples) {}

    public record PingResult(String slot, String stage, String model, boolean ok, boolean cached, long latencyMs,
                             String errorKind, String error) {}

    public record LockedCheck(boolean ok, int combinations, List<String> problems) {}

    public record RoomFailure(Long roomId, String variant, String phase, String error) {}

    /**
     * @param renders           설정 적용까지 간 조립 수
     * @param renderExceptions  설정 적용 단계 예외(게이트 실패)
     * @param codeErrors        코드 경로 자체의 조립 예외(설정 탓 아님 — 보고만)
     * @param lockedMismatches  실제 렌더에서 잠금 블록 본문 횟수가 코드 경로와 다른 조립 수(게이트 실패)
     * @param oracleCompared    빈 설정 렌더 대 동결 오라클 비교를 마친 수(일치·불일치·불안정)
     * @param oracleMismatches  다시 렌더해도 오라클과 다른 수(게이트 실패)
     * @param oracleUnstable    처음엔 달랐지만 다시 렌더하니 같아진 수(입력이 렌더 사이에 바뀜 — 경고)
     * @param oracleErrors      오라클 렌더 예외(대조 불가 — 절반을 넘거나 비교 0건이면 미측정 = 실패)
     * @param axesSeen          축마다 표본에서 본 값(true/false) — 조건 축을 덮었는지
     * @param roomIds           표본 방 id(감사·화면 — 2단계)
     * @param sampleIds         [3단계] 극장 배치 내장 표본 id(실제 극장 방이 없을 때 — 자유·스토리는 빈 목록)
     */
    public record DryRun(boolean skipped, int sampledRooms, int renders, int renderExceptions, int codeErrors,
                         int lockedMismatches, int oracleCompared, int oracleMismatches, int oracleUnstable, int oracleErrors,
                         Map<String, List<Boolean>> axesSeen, List<RoomFailure> failures, String note, List<Long> roomIds,
                         List<String> sampleIds) {
        public DryRun(boolean skipped, int sampledRooms, int renders, int renderExceptions, int codeErrors,
                      int lockedMismatches, int oracleCompared, int oracleMismatches, int oracleUnstable, int oracleErrors,
                      Map<String, List<Boolean>> axesSeen, List<RoomFailure> failures, String note, List<Long> roomIds) {
            this(skipped, sampledRooms, renders, renderExceptions, codeErrors, lockedMismatches, oracleCompared, oracleMismatches,
                oracleUnstable, oracleErrors, axesSeen, failures, note, roomIds, List.of());
        }
    }

    /**
     * 실제 프롬프트 시험 1건. {@code ok} = HTTP 성공(정상 종료) + 라이브 파서 통과 + 씬 1개 이상.
     * {@code stage} "-"는 호출하지 못한 칸(표본 방 없음 등 — 실패).
     */
    public record LiveTest(String slot, String stage, String model, Long roomId, boolean ok, Boolean liveParsed,
                           Integer scenes, boolean cached, long latencyMs, String stopReason, String errorKind, String error) {}

    /**
     * @param expiresAt        토큰 만료 — 서버 시간대 {@code LocalDateTime}(오프셋 없음, 표시용으로만 남긴다)
     * @param expiresAtEpochMs [2단계 통합] 같은 만료 시각의 epoch 밀리초(시간대 모호성 없음). 토큰이 없으면 null.
     *                         화면은 {@code GateJob.tokenExpiresInSeconds}(응답 시점 남은 초 — 시계 차이 무관)를 우선 쓴다.
     */
    public record GateResult(String mode, boolean passed, String gateToken, LocalDateTime expiresAt, String configHash,
                             int baseVersion, PromptLabValidator.Result validation, List<String> changedSlots,
                             LockedCheck locked, DryRun dryRun, List<PingResult> pings, List<String> liveTestSlots,
                             List<LiveTest> liveTests, List<String> warnings, List<String> failures, Long expiresAtEpochMs) {

        /** 같은 결과에서 토큰만 뺀 것 — 취소된 작업이 끝내 통과해도 토큰은 내보내지 않는다. */
        public GateResult withoutToken() {
            return new GateResult(mode, passed, null, null, configHash, baseVersion, validation, changedSlots, locked, dryRun,
                pings, liveTestSlots, liveTests, warnings, failures, null);
        }
    }

    // ━━━━━━━━━━ 게이트 ━━━━━━━━━━

    /** 설정 해시 — 키를 정렬한 정규 JSON(리뷰 하-12)의 SHA-256 앞 16자 + 모드. */
    public static String configHash(String mode, PromptLabConfig cfg) {
        return PromptLabCatalog.sha(mode + "\u0000" + PromptLabJson.canonical(cfg));
    }

    /** 게이트·저장이 가능한 모드 — [3단계] 극장 배치까지 세 모드 모두 런타임이 연결됐다. */
    public static boolean connected(String mode) {
        return PromptLabCatalog.mode(mode) != null;
    }

    static boolean theater(String mode) {
        return PromptLabCatalog.THEATER_BATCH.equals(mode);
    }

    public GateResult run(String mode, PromptLabConfig cfg, String username) {
        return run(mode, cfg, username, Progress.NONE);
    }

    /**
     * 게이트 본체. {@code progress}로 단계({@link #STEPS})의 시작·세부·종료를 알리고, 단계·호출 사이에서 취소를 확인한다
     * (취소면 {@link Cancelled}). 시작하지 않은 단계(앞 단계 실패·대상 없음)는 SKIPPED로 끝낸다.
     */
    public GateResult run(String mode, PromptLabConfig cfg, String username, Progress progress) {
        Progress p = progress == null ? Progress.NONE : progress;
        String hash = configHash(mode, cfg);
        List<String> failures = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        begin(p, STEP_MODE);
        if (!connected(mode)) {
            String why = "모르는 모드: " + mode;
            failures.add(why);
            p.end(STEP_MODE, STATE_FAIL, why);
            return new GateResult(mode, false, null, null, hash, 0, null, List.of(), null, null, List.of(), List.of(),
                List.of(), warnings, failures, null);
        }
        p.end(STEP_MODE, STATE_OK, mode);
        ModeDef def = PromptLabCatalog.mode(mode);
        Map<String, EffectiveSlot> cd = runtime.codeDefaults(mode);

        begin(p, STEP_STATIC);
        PromptLabValidator.Result validation = PromptLabValidator.validate(mode, cfg, cd, runtime.secretPolicy());
        if (!validation.ok()) {
            failures.add("정적 검증 오류 " + validation.errors().size() + "건");
            int base = db.call(() -> versions.findTopByModeOrderByVersionNoDesc(mode).map(PromptLabVersion::getVersionNo).orElse(0));
            p.end(STEP_STATIC, STATE_FAIL, "오류 " + validation.errors().size() + "건 · 경고 " + validation.warnings().size() + "건");
            return new GateResult(mode, false, null, null, hash, base, validation, List.of(), null, null, List.of(), List.of(),
                List.of(), warnings, failures, null);
        }
        p.end(STEP_STATIC, validation.warnings().isEmpty() ? STATE_OK : STATE_WARN, "오류 0건 · 경고 " + validation.warnings().size() + "건");
        List<String> liveSlots = liveTestSlots(mode, cfg);
        Set<Boolean> needSecret = new TreeSet<>();
        for (String s : liveSlots) needSecret.add(def.secretSlots().contains(s));

        // DB(라이브 읽기·표본 dry-run·시험 표본 조립)는 워커 스레드에서 — 호출 스레드가 LLM 호출 동안 커넥션을 쥐지 않게(리뷰 중-1)
        begin(p, STEP_COLLECT);
        DbPart part = db.call(() -> {
            PromptLabVersion live = versions.findTopByModeOrderByVersionNoDesc(mode).orElse(null);
            if (theater(mode)) {   // [3단계] 극장 배치 — 실제 극장 방(없으면 내장 표본) dry-run + 실제 시험 표본 1벌
                TheaterPart tp = theaterPart(cfg, !needSecret.isEmpty());
                return new DbPart(live == null ? 0 : live.getVersionNo(), liveConfig(live), tp.dry(), tp.samples());
            }
            DryRun dry = dryRun(mode, cfg);
            Map<Boolean, LiveSample> samples = needSecret.isEmpty() ? Map.of() : liveSamples(mode, cfg, needSecret);
            return new DbPart(live == null ? 0 : live.getVersionNo(), liveConfig(live), dry, samples);
        });
        int baseVersion = part.baseVersion();
        List<Long> dryRoomIds = part.dry().roomIds() == null ? List.of() : part.dry().roomIds();
        List<Long> liveRoomIds = new ArrayList<>();
        List<String> missingSamples = new ArrayList<>();
        for (LiveSample s : part.samples().values()) {
            if (s.roomId() != null && !liveRoomIds.contains(s.roomId())) liveRoomIds.add(s.roomId());
            if (s.messages() == null) missingSamples.add(s.missing());
        }
        p.samples(Collections.unmodifiableList(new ArrayList<>(dryRoomIds)), Collections.unmodifiableList(liveRoomIds));   // 감사 — 표본 대화가 외부 LLM으로 나가기 전에
        List<String> sampleIds = part.dry().sampleIds() == null ? List.of() : part.dry().sampleIds();
        List<String> liveSampleIds = new ArrayList<>();
        for (LiveSample s : part.samples().values()) if (s.sampleId() != null) liveSampleIds.add(s.sampleId());
        p.end(STEP_COLLECT, missingSamples.isEmpty() ? STATE_OK : STATE_WARN, "라이브 v" + baseVersion + " · dry-run 표본 방 "
            + dryRoomIds + (sampleIds.isEmpty() ? "" : " · 내장 표본 " + sampleIds)
            + (needSecret.isEmpty() ? " · 실제 시험 대상 칸 없음" : " · 실제 시험 표본 방 " + liveRoomIds
                + (liveSampleIds.isEmpty() ? "" : " · 실제 시험 내장 표본 " + liveSampleIds))
            + (missingSamples.isEmpty() ? "" : " · 표본 부족 " + missingSamples.size() + "건"));
        List<String> changedSlots = PromptLabVersionService.diff(mode, part.liveCfg(), cfg, cd).changedSlots();

        begin(p, STEP_LOCKED);
        LockedCheck locked = lockedCheck(def, cfg);
        if (!locked.ok()) failures.add("잠금 블록 검사 실패 " + locked.problems().size() + "건");
        p.end(STEP_LOCKED, locked.ok() ? STATE_OK : STATE_FAIL,
            "조건 조합 " + locked.combinations() + " · 문제 " + locked.problems().size() + "건");

        begin(p, STEP_DRYRUN);
        int before = failures.size();
        DryRun dry = part.dry();
        if (dry.renderExceptions() > 0) failures.add("표본 dry-run 렌더 예외 " + dry.renderExceptions() + "건");
        if (dry.lockedMismatches() > 0) failures.add("표본 dry-run 잠금 블록 횟수 불일치 " + dry.lockedMismatches() + "건");
        if (dry.oracleMismatches() > 0)
            failures.add("빈 설정 렌더 ≠ 동결 오라클 " + dry.oracleMismatches() + "건 — 조각 경로(0c 리팩터) 결함 의심(이 설정과 무관). "
                + "라이브 버전이 생기면 이 모드는 섀도의 오라클 대체를 잃으므로 저장하지 않는다");
        if (dry.oracleUnstable() > 0)
            warnings.add("오라클 대조 불안정 " + dry.oracleUnstable() + "건 — 두 렌더 사이에 입력이 바뀌었다(다시 렌더하니 일치)");
        String unmeasured = unmeasured(dry);
        if (unmeasured != null) failures.add(unmeasured);
        p.end(STEP_DRYRUN, failures.size() > before ? STATE_FAIL : dry.oracleUnstable() > 0 ? STATE_WARN : STATE_OK,
            "방 " + dry.sampledRooms() + " · 조립 " + dry.renders() + " · 렌더 예외 " + dry.renderExceptions() + " · 잠금 불일치 "
                + dry.lockedMismatches() + " · 오라클 대조 " + dry.oracleCompared() + "(불일치 " + dry.oracleMismatches() + " · 불안정 "
                + dry.oracleUnstable() + " · 오류 " + dry.oracleErrors() + ")" + (unmeasured == null ? "" : " · " + unmeasured));

        List<PingResult> pings = List.of();
        if (failures.isEmpty()) {
            begin(p, STEP_PING);
            pings = ping(mode, cfg, cd, changedSlots, baseVersion, p);
            long bad = pings.stream().filter(x -> !x.ok()).count();
            if (bad > 0) failures.add("바뀐 칸 핑 실패 " + bad + "건");
            p.end(STEP_PING, bad > 0 ? STATE_FAIL : STATE_OK, pings.isEmpty() ? "바뀐 모델 단계 없음 — 호출 0회"
                : pings.size() + "건 · 실패 " + bad + " · 캐시 " + pings.stream().filter(PingResult::cached).count());
        } else {
            p.end(STEP_PING, STATE_SKIPPED, "앞 단계 실패");
        }

        List<LiveTest> liveTests = List.of();
        if (failures.isEmpty() && !liveSlots.isEmpty()) {
            begin(p, STEP_LIVETEST);
            int warned = warnings.size();
            liveTests = liveTest(mode, cfg, cd, hash, liveSlots, part.samples(), warnings, p);
            long bad = liveTests.stream().filter(t -> !t.ok()).count();
            if (bad > 0) failures.add("표본 방 실제 프롬프트 시험 실패 " + bad + "건(응답이 라이브 파서를 통과하고 씬 1개 이상이어야 한다)");
            p.end(STEP_LIVETEST, bad > 0 ? STATE_FAIL : warnings.size() > warned ? STATE_WARN : STATE_OK,
                "칸 " + liveSlots + " · " + liveTests.size() + "건 · 실패 " + bad + " · 캐시 "
                    + liveTests.stream().filter(LiveTest::cached).count());
        } else {
            p.end(STEP_LIVETEST, STATE_SKIPPED, !failures.isEmpty() ? "앞 단계 실패" : "시험 대상 칸 없음(칸·프롬프트가 코드값)");
        }

        begin(p, STEP_WARNINGS);
        if (SlotCodeDefaults.changesPrompt(cfg)) {
            List<String> untested = new ArrayList<>(def.slots());
            untested.removeAll(liveSlots);
            if (!untested.isEmpty())
                warnings.add("미측정: 바뀐 프롬프트를 " + untested + " 칸 모델로는 실제 시험하지 않았다(칸 설정이 코드값이라 시험 대상 밖)"
                    + " — 저장 후 조기 경보(" + PromptLabEarlyWatch.MIN_TURNS + "턴·" + (int) (PromptLabEarlyWatch.RATE_THRESHOLD * 100)
                    + "%)를 확인하라");
        }
        shadowWarnings(mode, warnings);
        p.end(STEP_WARNINGS, warnings.isEmpty() ? STATE_OK : STATE_WARN, "경고 " + warnings.size() + "건");

        boolean passed = failures.isEmpty();
        String token = null;
        LocalDateTime expiresAt = null;
        Long expiresAtEpochMs = null;
        if (passed) {
            begin(p, STEP_TOKEN);   // 마지막 취소 확인 — 취소된 작업에는 토큰을 만들지 않는다
            long exp = clock.getAsLong() + TOKEN_TTL_MS;
            token = UUID.randomUUID().toString();
            issue(token, new Ticket(mode, hash, baseVersion, exp, username));
            expiresAt = LocalDateTime.ofInstant(Instant.ofEpochMilli(exp), ZoneId.systemDefault());
            expiresAtEpochMs = exp;
            p.end(STEP_TOKEN, STATE_OK, "유효 " + TOKEN_TTL_MS / 60_000 + "분 · 1회용 · 라이브 v" + baseVersion + " 기준");
        } else {
            p.end(STEP_TOKEN, STATE_SKIPPED, "실패 " + failures.size() + "건 — 토큰 없음");
        }
        log.info("🧪 [PROMPT-LAB] 게이트 {} {} by {} | 칸 {} · dry-run 방 {}·조립 {}·예외 {}·잠금 불일치 {}·오라클 {}/{} · 핑 {}건 · 실제 시험 {}건 | {}",
            mode, passed ? "통과" : "실패", username, changedSlots, dry.sampledRooms(), dry.renders(), dry.renderExceptions(),
            dry.lockedMismatches(), dry.oracleMismatches(), dry.oracleCompared(), pings.size(), liveTests.size(), failures);
        return new GateResult(mode, passed, token, expiresAt, hash, baseVersion, validation, changedSlots, locked, dry, pings,
            liveSlots, liveTests, warnings, failures, expiresAtEpochMs);
    }

    private static PromptLabConfig liveConfig(PromptLabVersion live) {
        if (live == null || live.isClear() || live.getConfigJson() == null) return PromptLabConfig.empty();
        try {
            return PromptLabJson.parse(live.getConfigJson());
        } catch (IllegalArgumentException e) {
            return PromptLabConfig.empty();
        }
    }

    // ━━━━━━━━━━ 토큰 ━━━━━━━━━━

    private void issue(String token, Ticket t) {
        long now = clock.getAsLong();
        tickets.values().removeIf(x -> x.expiresAt() <= now);
        if (tickets.size() >= MAX_TICKETS) {
            tickets.entrySet().stream().min(Comparator.comparingLong(e -> e.getValue().expiresAt()))
                .ifPresent(e -> tickets.remove(e.getKey()));
        }
        tickets.put(token, t);
    }

    /** 저장 직전 검사. 통과하지 못하면 {@link PromptLabExceptions.GateRequired}(400). 지우지는 않는다({@link #consume}이 커밋 후). */
    public void verify(String mode, String token, PromptLabConfig cfg, int baseVersion) {
        if (token == null || token.isBlank())
            throw new PromptLabExceptions.GateRequired(PromptLabExceptions.GateRequired.MISSING, "게이트 토큰이 없다 — 저장 전에 게이트를 통과해야 한다");
        Ticket t = tickets.get(token);
        if (t == null || t.expiresAt() <= clock.getAsLong())
            throw new PromptLabExceptions.GateRequired(PromptLabExceptions.GateRequired.EXPIRED,
                "게이트 토큰이 만료됐거나 모르는 토큰이다(유효 " + TOKEN_TTL_MS / 60_000 + "분, 서버 재시작 시 소멸) — 게이트를 다시 돌린다");
        if (!t.mode().equals(mode) || !t.configHash().equals(configHash(mode, cfg)))
            throw new PromptLabExceptions.GateRequired(PromptLabExceptions.GateRequired.MISMATCH,
                "게이트를 통과한 설정과 저장하려는 설정이 다르다 — 바뀐 설정으로 게이트를 다시 돌린다");
        if (t.baseVersion() != baseVersion)
            throw new PromptLabExceptions.GateRequired(PromptLabExceptions.GateRequired.MISMATCH,
                "게이트는 v" + t.baseVersion() + " 기준으로 돌았다(저장 기반 v" + baseVersion + ") — 라이브 대비 바뀐 칸이 달라졌을 수 있어 다시 돌린다");
    }

    public void consume(String token) {
        if (token != null) tickets.remove(token);
    }

    /** 최소 코드 경로 조립 성공 비율 — 이보다 낮으면 dry-run이 설정을 거의 재지 못한 것이다. */
    static final double MIN_MEASURED_RATIO = 0.5;

    /**
     * [리뷰 중-3] dry-run이 설정을 실제로 재지 못했으면(표본 방 0개, 조립 0건, 코드 경로 오류가 절반 초과) 통과로 세지 않는다 — "미측정".
     * [1단계 수리 · 중-2] 오라클 대조도 같다 — 비교 0건이거나 오라클 오류가 절반을 넘으면 미측정. 극장 배치는 생략이 정상이라 제외.
     */
    static String unmeasured(DryRun dry) {
        if (dry == null || dry.skipped()) return null;
        if (dry.sampledRooms() == 0) return "표본 dry-run 미측정 — 표본 방이 없다";
        int attempts = dry.renders() + dry.codeErrors();
        if (dry.renders() == 0) return "표본 dry-run 미측정 — 조립된 변형이 0건(코드 경로 오류 " + dry.codeErrors() + "건)";
        if (attempts > 0 && (double) dry.renders() / attempts < MIN_MEASURED_RATIO)
            return "표본 dry-run 미측정 — 코드 경로 조립 오류가 절반을 넘는다(" + dry.codeErrors() + "/" + attempts + ")";
        int oracleAttempts = dry.oracleCompared() + dry.oracleErrors();
        if (dry.oracleCompared() == 0)
            return "오라클 대조 미측정 — 빈 설정 렌더를 동결 오라클과 한 건도 비교하지 못했다(오라클 오류 " + dry.oracleErrors() + "건)";
        if ((double) dry.oracleCompared() / oracleAttempts < MIN_MEASURED_RATIO)
            return "오라클 대조 미측정 — 오라클 렌더 오류가 절반을 넘는다(" + dry.oracleErrors() + "/" + oracleAttempts + ")";
        return null;
    }

    // ━━━━━━━━━━ 2. 잠금 블록 정확히 1회 (기호적) ━━━━━━━━━━

    static LockedCheck lockedCheck(ModeDef def, PromptLabConfig cfg) {
        List<String> problems = new ArrayList<>();
        List<String> axes = new ArrayList<>(def.axes());
        int combos = 1 << axes.size();
        List<PromptFragment> stub = new ArrayList<>();
        for (BlockDef b : def.blocks()) stub.add(new PromptFragment(b.id(), b.kind(), b.group(), b.sep(), "x"));
        for (int mask = 0; mask < combos && problems.size() < MAX_REPORTED_FAILURES; mask++) {
            Set<String> on = new HashSet<>();
            for (int i = 0; i < axes.size(); i++) if ((mask & (1 << i)) != 0) on.add(axes.get(i));
            List<PromptFragment> applied;
            try {
                applied = PromptLabAssembler.apply(def.mode(), stub, on, cfg, id -> Map.of());
            } catch (RuntimeException e) {
                problems.add("조건 " + on + ": 적용 예외 " + e.getMessage());
                continue;
            }
            Map<String, Integer> count = new HashMap<>();
            for (PromptFragment f : applied) count.merge(f.id(), 1, Integer::sum);
            for (BlockDef b : def.blocks()) {
                if (!b.locked()) continue;
                int n = count.getOrDefault(b.id(), 0);
                if (n != 1) problems.add("조건 " + on + ": 잠금 블록 " + b.id() + "가 " + n + "회");
            }
        }
        // 잠금 직접 쓰기 블록의 기본 본문이 다른 본문에 복사돼 있으면 출력 계약이 두 번 들어간다
        for (BlockDef b : def.blocks()) {
            if (!b.locked() || !b.isText()) continue;
            String probe = probe(def.templates().get(b.id()));
            if (probe == null) continue;
            cfg.blocks().forEach((id, ov) -> {
                if (ov != null && ov.text() != null && ov.text().contains(probe))
                    problems.add("block:" + id + " 본문에 잠금 블록 " + b.id() + "의 기본 본문이 들어 있다");
            });
            for (PromptLabConfig.AddedBlock a : cfg.added())
                if (a != null && a.text() != null && a.text().contains(probe))
                    problems.add("added:" + a.id() + " 본문에 잠금 블록 " + b.id() + "의 기본 본문이 들어 있다");
        }
        return new LockedCheck(problems.isEmpty(), combos, problems);
    }

    /** 본문 대표 조각 — 앞뒤 공백을 뺀 앞 80자(40자 미만 본문은 판정하지 않는다). */
    static String probe(String text) {
        if (text == null) return null;
        String s = text.strip();
        if (s.length() < PROBE_MIN) return null;
        return s.substring(0, Math.min(PROBE_LEN, s.length()));
    }

    static int occurrences(Collection<String> haystacks, String needle) {
        int n = 0;
        for (String h : haystacks) {
            if (h == null) continue;
            int from = 0;
            while ((from = h.indexOf(needle, from)) >= 0) {
                n++;
                from += needle.length();
            }
        }
        return n;
    }

    // ━━━━━━━━━━ 3. 표본 방 dry-run + 오라클 대조 ━━━━━━━━━━

    DryRun dryRun(String mode, PromptLabConfig cfg) {
        if (theater(mode)) return theaterPart(cfg, false).dry();
        if (readOnlyTx == null) return runDry(mode, cfg);
        return readOnlyTx.execute(s -> runDry(mode, cfg));
    }

    /** dry-run 집계(변형 1벌씩 더해 간다). */
    private static final class Acc {
        int renders, renderEx, codeErr, lockedMis, oracleCompared, oracleMis, oracleUnstable, oracleErr;
    }

    private DryRun runDry(String mode, PromptLabConfig cfg) {
        ModeDef def = PromptLabCatalog.mode(mode);
        List<ChatRoom> rooms;
        try {
            rooms = collector.sampleRooms(mode, PromptLabPreviewCollector.SAMPLE_ROOMS);
        } catch (RuntimeException e) {
            // 표본 조회 실패는 설정 탓이 아니지만 검증을 못 했으니 실패로 센다
            return new DryRun(false, 0, 0, 1, 0, 0, 0, 0, 0, 0, Map.of(),
                List.of(new RoomFailure(null, "-", "sample", e.toString())), "표본 방 조회 실패", List.of());
        }
        Acc acc = new Acc();
        Map<String, Set<Boolean>> seen = new LinkedHashMap<>();
        for (String a : def.axes()) seen.put(a, new TreeSet<>());
        List<RoomFailure> failures = new ArrayList<>();
        boolean story = PromptLabCatalog.STORY.equals(mode);
        for (ChatRoom room : rooms) {
            for (boolean secret : new boolean[]{false, true}) {
                for (boolean opening : story ? new boolean[]{false, true} : new boolean[]{false}) {
                    String variant = "secret=" + secret + (story ? ",opening=" + opening : "");
                    PromptLabPreviewCollector.Input in;
                    try {
                        in = collector.collect(mode, room, secret, opening, null);
                    } catch (RuntimeException | StackOverflowError e) {
                        acc.codeErr++;
                        addFailure(failures, new RoomFailure(room.getId(), variant, "code", brief(e)));
                        continue;
                    }
                    for (String a : def.axes()) seen.get(a).add(in.axes().contains(a));
                    oracleCheck(mode, room, variant, secret, opening, in, acc, failures);
                    List<PromptFragment> lab;
                    try {
                        lab = PromptLabAssembler.apply(mode, in.defaults(), in.axes(), cfg, in.vars());
                        acc.renders++;
                    } catch (RuntimeException | StackOverflowError e) {
                        acc.renders++;
                        acc.renderEx++;
                        addFailure(failures, new RoomFailure(room.getId(), variant, "lab", brief(e)));
                        continue;
                    }
                    Collection<String> codeGroups = PromptLabPreviewCollector.join(mode, in.defaults()).values();
                    Collection<String> labGroups = PromptLabPreviewCollector.join(mode, lab).values();
                    for (PromptFragment f : in.defaults()) {
                        BlockDef b = def.block(f.id());
                        if (b == null || !b.locked()) continue;
                        String p = probe(f.text());
                        if (p == null) continue;
                        int c = occurrences(codeGroups, p), l = occurrences(labGroups, p);
                        if (c != l) {
                            acc.lockedMis++;
                            addFailure(failures, new RoomFailure(room.getId(), variant, "locked",
                                b.id() + " 본문 " + l + "회(코드 경로 " + c + "회)"));
                        }
                    }
                }
            }
        }
        Map<String, List<Boolean>> axesSeen = new LinkedHashMap<>();
        seen.forEach((k, v) -> axesSeen.put(k, List.copyOf(v)));
        String note = rooms.isEmpty() ? "표본 방 없음 — dry-run으로 확인하지 못했다" : null;
        List<Long> roomIds = new ArrayList<>();
        for (ChatRoom r : rooms) roomIds.add(r.getId());
        return new DryRun(false, rooms.size(), acc.renders, acc.renderEx, acc.codeErr, acc.lockedMis, acc.oracleCompared,
            acc.oracleMis, acc.oracleUnstable, acc.oracleErr, axesSeen, failures, note, Collections.unmodifiableList(roomIds));
    }

    /** 빈 설정(오버라이드 0개)으로 실험실 경로를 렌더한 그룹 텍스트 — 라이브 버전이 생겼을 때 이 모드의 기본 본문. */
    static LinkedHashMap<String, String> emptyConfigRender(String mode, PromptLabPreviewCollector.Input in) {
        return PromptLabPreviewCollector.join(mode,
            PromptLabAssembler.apply(mode, in.defaults(), in.axes(), PromptLabConfig.empty(), in.vars()));
    }

    /**
     * [1단계 수리 · 리뷰 중-2] 빈 설정 렌더 대 동결 오라클 바이트 비교(0단계 섀도와 같은 비교). 다르면 한 번 다시 수집·렌더해 같아지면 불안정,
     * 여전히 다르면 불일치(게이트 실패). 오라클 렌더 예외는 대조 불가로 센다.
     */
    private void oracleCheck(String mode, ChatRoom room, String variant, boolean secret, boolean opening,
                             PromptLabPreviewCollector.Input in, Acc acc, List<RoomFailure> failures) {
        LinkedHashMap<String, String> fragments, oracle;
        try {
            fragments = emptyConfigRender(mode, in);
        } catch (RuntimeException | StackOverflowError e) {
            return;   // 조각 경로 렌더 자체가 실패 — 아래 설정 적용 단계가 렌더 예외로 센다
        }
        try {
            oracle = collector.oracle(in);
            if (oracle == null) throw new IllegalStateException("오라클 결과 없음");
        } catch (RuntimeException | StackOverflowError e) {
            acc.oracleErr++;
            addFailure(failures, new RoomFailure(room.getId(), variant, "oracle_error", brief(e)));
            return;
        }
        acc.oracleCompared++;
        if (fragments.equals(oracle)) return;
        String firstDiff = PromptLabAdminService.firstDiff(oracle, fragments);
        boolean stableAgain = false;
        try {
            PromptLabPreviewCollector.Input again = collector.collect(mode, room, secret, opening, null);
            stableAgain = emptyConfigRender(mode, again).equals(collector.oracle(again));
        } catch (RuntimeException | StackOverflowError ignored) {
            // 다시 렌더하지 못하면 불일치로 남긴다(보수적)
        }
        if (stableAgain) {
            acc.oracleUnstable++;
            addFailure(failures, new RoomFailure(room.getId(), variant, "oracle_unstable", "첫 차이 " + firstDiff + " — 다시 렌더하니 일치"));
        } else {
            acc.oracleMis++;
            addFailure(failures, new RoomFailure(room.getId(), variant, "oracle", "빈 설정 렌더 ≠ 오라클, 첫 차이 " + firstDiff));
        }
    }

    // ━━━━━━━━━━ [3단계] 극장 배치 dry-run · 오라클 대조 · 실제 시험 표본 ━━━━━━━━━━

    /**
     * 극장 배치 표본 — 최근 극장 방(최대 {@value TheaterLabInputs#SAMPLE_ROOMS}, 하나도 안 모이면 내장 표본 전부)을 읽기 전용 트랜잭션에서
     * 모아(1회용 값 peek·화자 시드 고정) ① 빈 설정 렌더(system·user) ↔ 동결 오라클(Legacy + 생성기 이음) 바이트 대조,
     * ② 이 설정 적용 렌더 예외, ③ 잠금 블록 본문 횟수를 센다. {@code needLive}면 실제 시험용 메시지 1벌도 만든다.
     */
    private TheaterPart theaterPart(PromptLabConfig cfg, boolean needLive) {
        if (readOnlyTx == null) return runTheaterPart(cfg, needLive);
        // [리뷰 하-1] 방별 수집 실패(@Transactional 빈 예외)는 바깥 읽기 전용 트랜잭션을 rollback-only로 만든다 — 방마다 잡아 두었으니
        //   커밋 단계의 UnexpectedRollbackException은 버린다(읽기 전용이라 되돌릴 쓰기가 없다). 작업이 끝나지 못했으면 그대로 던진다.
        java.util.concurrent.atomic.AtomicReference<TheaterPart> out = new java.util.concurrent.atomic.AtomicReference<>();
        try {
            readOnlyTx.executeWithoutResult(s -> out.set(runTheaterPart(cfg, needLive)));
        } catch (org.springframework.transaction.UnexpectedRollbackException e) {
            if (out.get() == null) throw e;
            log.warn("🧪 [PROMPT-LAB] 극장 게이트 표본 수집 중 일부 방 예외로 읽기 전용 트랜잭션이 rollback-only — 결과는 그대로 쓴다: {}", e.getMessage());
        }
        return out.get();
    }

    private TheaterPart runTheaterPart(PromptLabConfig cfg, boolean needLive) {
        String mode = PromptLabCatalog.THEATER_BATCH;
        ModeDef def = PromptLabCatalog.mode(mode);
        if (theaterInputs == null) {
            String why = "극장 입력 수집기 없음 — dry-run·실제 시험을 하지 못했다";
            return new TheaterPart(new DryRun(false, 0, 0, 0, 0, 0, 0, 0, 0, 0, Map.of(), List.of(), why, List.of(), List.of()),
                needLive ? Map.of(false, new LiveSample(null, null, null, why)) : Map.of());
        }
        TheaterLabInputs.Collected col;
        try {
            col = theaterInputs.gateInputs(TheaterLabInputs.SAMPLE_ROOMS);
        } catch (RuntimeException e) {
            return new TheaterPart(new DryRun(false, 0, 0, 1, 0, 0, 0, 0, 0, 0, Map.of(),
                List.of(new RoomFailure(null, "-", "sample", e.toString())), "극장 표본 조회 실패", List.of(), List.of()),
                needLive ? Map.of(false, new LiveSample(null, null, null, "극장 표본 조회 실패: " + brief(e))) : Map.of());
        }
        Acc acc = new Acc();
        List<RoomFailure> failures = new ArrayList<>();
        for (String err : col.errors()) {
            acc.codeErr++;
            addFailure(failures, new RoomFailure(null, "-", "code", err.length() > 300 ? err.substring(0, 300) : err));
        }
        List<Long> roomIds = new ArrayList<>();
        List<String> sampleIds = new ArrayList<>();
        for (TheaterLabInputs.Input in : col.inputs()) {
            if (in.roomId() != null) roomIds.add(in.roomId());
            if (in.sampleId() != null) sampleIds.add(in.sampleId());
            theaterOracleCheck(in, acc, failures);
            List<PromptFragment> lab;
            try {
                lab = theaterInputs.apply(in, cfg);
                acc.renders++;
            } catch (RuntimeException | StackOverflowError e) {
                acc.renders++;
                acc.renderEx++;
                addFailure(failures, new RoomFailure(in.roomId(), in.key(), "lab", brief(e)));
                continue;
            }
            List<PromptFragment> defaults = theaterInputs.defaults(in);
            Collection<String> codeGroups = PromptLabPreviewCollector.join(mode, defaults).values();
            Collection<String> labGroups = PromptLabPreviewCollector.join(mode, lab).values();
            for (PromptFragment f : defaults) {
                BlockDef b = def.block(f.id());
                if (b == null || !b.locked()) continue;
                String pr = probe(f.text());
                if (pr == null) continue;
                int c = occurrences(codeGroups, pr), l = occurrences(labGroups, pr);
                if (c != l) {
                    acc.lockedMis++;
                    addFailure(failures, new RoomFailure(in.roomId(), in.key(), "locked", b.id() + " 본문 " + l + "회(코드 경로 " + c + "회)"));
                }
            }
        }
        String note = col.inputs().isEmpty() ? "극장 표본 없음 — dry-run으로 확인하지 못했다"
            : col.synthetic() ? "실제 극장 방이 없어 내장 표본 " + sampleIds.size() + "개로 확인했다" : null;
        DryRun dry = new DryRun(false, col.inputs().size(), acc.renders, acc.renderEx, acc.codeErr, acc.lockedMis,
            acc.oracleCompared, acc.oracleMis, acc.oracleUnstable, acc.oracleErr, Map.of(), failures, note,
            Collections.unmodifiableList(roomIds), Collections.unmodifiableList(sampleIds));
        if (!needLive) return new TheaterPart(dry, Map.of());
        return new TheaterPart(dry, Map.of(false, theaterLiveSample(col, cfg)));
    }

    /** 빈 설정 렌더(system·user) ↔ 동결 오라클. 다르면 같은 입력을 다시 모아 재대조 — 같아지면 불안정, 여전히 다르면 불일치. */
    private void theaterOracleCheck(TheaterLabInputs.Input in, Acc acc, List<RoomFailure> failures) {
        Map<String, String> fragments, oracle;
        try {
            fragments = messagesMap(TheaterLabPrompt.compose(theaterInputs.apply(in, PromptLabConfig.empty())));
        } catch (RuntimeException | StackOverflowError e) {
            return;   // 조각 경로 렌더 자체가 실패 — 아래 설정 적용 단계가 렌더 예외로 센다
        }
        try {
            oracle = messagesMap(theaterInputs.oracle(in));
        } catch (RuntimeException | StackOverflowError e) {
            acc.oracleErr++;
            addFailure(failures, new RoomFailure(in.roomId(), in.key(), "oracle_error", brief(e)));
            return;
        }
        acc.oracleCompared++;
        if (fragments.equals(oracle)) return;
        String firstDiff = PromptLabAdminService.firstDiff(oracle, fragments);
        boolean stableAgain = false;
        try {
            TheaterLabInputs.Input again = in.roomId() != null ? theaterInputs.room(in.roomId(), null) : theaterInputs.sample(in.sampleId());
            stableAgain = messagesMap(TheaterLabPrompt.compose(theaterInputs.apply(again, PromptLabConfig.empty())))
                .equals(messagesMap(theaterInputs.oracle(again)));
        } catch (RuntimeException | StackOverflowError ignored) {
            // 다시 렌더하지 못하면 불일치로 남긴다(보수적)
        }
        if (stableAgain) {
            acc.oracleUnstable++;
            addFailure(failures, new RoomFailure(in.roomId(), in.key(), "oracle_unstable", "첫 차이 " + firstDiff + " — 다시 렌더하니 일치"));
        } else {
            acc.oracleMis++;
            addFailure(failures, new RoomFailure(in.roomId(), in.key(), "oracle", "빈 설정 렌더 ≠ 오라클, 첫 차이 " + firstDiff));
        }
    }

    static LinkedHashMap<String, String> messagesMap(TheaterLabPrompt.Messages m) {
        LinkedHashMap<String, String> out = new LinkedHashMap<>();
        out.put("system", m.system());
        out.put("user", m.user());
        return out;
    }

    /** 실제 시험용 극장 표본 1벌 — 이 설정으로 조립한 [system, user]와 칸별 코드 모델. */
    private LiveSample theaterLiveSample(TheaterLabInputs.Collected col, PromptLabConfig cfg) {
        TheaterLabInputs.Input in = theaterInputs.liveTestInput(col);
        if (in == null) return new LiveSample(null, null, null, "극장 표본 없음 — 실제 시험을 하지 못했다");
        try {
            TheaterLabPrompt.Messages m = TheaterLabPrompt.compose(theaterInputs.apply(in, cfg));
            return new LiveSample(in.roomId(), List.of(OpenAiMessage.system(m.system()), OpenAiMessage.user(m.user())),
                theaterInputs.masker(in), null, in.sampleId(), theaterInputs.codeModel(in, false), theaterInputs.codeModel(in, true));
        } catch (RuntimeException | StackOverflowError e) {
            return new LiveSample(in.roomId(), null, null, in.key() + " 조립 실패: " + brief(e), in.sampleId(), null, null);
        }
    }

    private static void addFailure(List<RoomFailure> list, RoomFailure f) {
        if (list.size() < MAX_REPORTED_FAILURES) list.add(f);
    }

    private static String brief(Throwable e) {
        String s = e.getClass().getSimpleName() + ": " + e.getMessage();
        return s.length() > 300 ? s.substring(0, 300) : s;
    }

    /** 섀도 누적 관측 경고(실패 아님) — 기동 이후 대조 {@value #SHADOW_MIN_COMPARED}턴 미만이거나 불일치가 있었으면. */
    void shadowWarnings(String mode, List<String> warnings) {
        if (shadow == null) {
            warnings.add("섀도 관측 상태 미상 — 0단계 섀도 대조 누적을 확인하지 못했다");
            return;
        }
        Map<String, Object> b;
        try {
            b = shadow.sinceBoot(shadowKey(mode));
        } catch (RuntimeException e) {
            warnings.add("섀도 관측 상태 조회 실패: " + e.getMessage());
            return;
        }
        // 오라클 예외 턴은 대조한 것이 아니다 — 누적 대조 수에서 뺀다(수리 리뷰 하-2)
        long compared = Math.max(0, num(b.get("compared")) - num(b.get("errors")));
        long mismatched = num(b.get("mismatched")), unstable = num(b.get("unstable"));
        if (mismatched > 0)
            warnings.add("섀도(기동 이후) " + mode + " 불일치 " + mismatched + "건 — 조각 경로가 오라클과 다른 턴이 있었다. "
                + "라이브 버전이 생기면 이 모드는 오라클 대체를 잃는다(GET /shadow의 recent 확인 권장)");
        if (compared < SHADOW_MIN_COMPARED)
            warnings.add("섀도(기동 이후) " + mode + " 대조 " + compared + "턴 < " + SHADOW_MIN_COMPARED
                + " — 관측 부족(불안정 " + unstable + "건). 라이브 버전이 있는 모드는 섀도가 대조하지 않는다");
    }

    private static long num(Object o) {
        return o instanceof Number n ? n.longValue() : 0;
    }

    /** 섀도 대조기의 모드 키 — 극장 배치는 "THEATER"(0d 섀도가 쓰는 이름). */
    public static String shadowKey(String mode) {
        return theater(mode) ? "THEATER" : mode;
    }

    // ━━━━━━━━━━ 4. 바뀐 칸 핑 (값싼 사전 확인) ━━━━━━━━━━

    /** 계획된 호출 1건 — 진행 표시({@code i/n · 칸 · 모델})용 이름과 실행. */
    private record Planned<T>(String slot, String model, java.util.function.Supplier<T> call) {}

    /** 계획한 호출을 순서대로 — 호출마다 그 전에 취소를 확인하고(첫 호출 포함, 리뷰 하-4) 진행 세부를 갱신한다. */
    private static <T> List<T> runPlanned(String step, List<Planned<T>> plan, Progress p) {
        List<T> out = new ArrayList<>();
        for (int i = 0; i < plan.size(); i++) {
            checkpoint(p);
            Planned<T> c = plan.get(i);
            p.detail(step, (i + 1) + "/" + plan.size() + " · " + c.slot() + " · " + (c.model() == null ? "-" : c.model()));
            out.add(c.call().get());
        }
        return out;
    }

    List<PingResult> ping(String mode, PromptLabConfig cfg, Map<String, EffectiveSlot> cd, List<String> changedSlots,
                          int baseVersion, Progress progress) {
        ModeDef def = PromptLabCatalog.mode(mode);
        Map<String, EffectiveSlot> eff;
        try {
            eff = SlotResolver.resolve(mode, cfg.slots(), cd);
        } catch (RuntimeException e) {
            return List.of(new PingResult("*", "-", null, false, false, 0, "resolve", e.getMessage()));
        }
        List<Planned<PingResult>> plan = new ArrayList<>();
        for (String slot : changedSlots) {
            EffectiveSlot e = eff.get(slot);
            if (e == null) continue;
            if (theater(mode)) {
                // [3단계] 극장 배치: 칸 모델이 실제로 이기는 칸만 핑한다(우선 해제가 꺼져 있으면 모델은 방마다 캐릭터 모델 — 운영에서 이미 쓰는 것).
                // temperature·maxTokens 변경은 실제 시험이 잰다.
                if (!e.labModelWins()) continue;
                SlotCodeDefaults.TheaterParams tp = SlotCodeDefaults.theaterParams(e, null);
                plan.add(new Planned<>(slot, tp.model(), () -> pingTheater(slot, tp)));
                continue;
            }
            EffectiveSlot code = cd == null ? null : cd.get(slot);
            boolean secretSlot = def.secretSlots().contains(slot);
            if (def.claudeAllowed() && !secretSlot && codeDefaults != null) {
                ClaudeCall call = codeDefaults.claudeCall(mode, slot, e);
                ClaudeCall codeCall = code == null ? null : codeDefaults.claudeCall(mode, slot, code);
                if (call != null && !call.equals(codeCall))
                    plan.add(new Planned<>(slot, call.model(), () -> pingClaude(mode, slot, call, baseVersion)));
            }
            PromptLabConfig.OpenRouterStage or = e.openrouter();
            if (or != null && or.model() != null && (code == null || !or.equals(code.openrouter())))
                plan.add(new Planned<>(slot, or.model(), () -> pingOpenRouter(mode, slot, or, baseVersion)));
        }
        return runPlanned(STEP_PING, plan, progress == null ? Progress.NONE : progress);
    }

    private PingResult pingClaude(String mode, String slot, ClaudeCall call, int baseVersion) {
        String key = "claude|" + call;
        if (cached(pingCache, key)) return new PingResult(slot, PromptLabTester.STAGE_CLAUDE, call.model(), true, true, 0, null, null);
        PromptLabTester.Result r = tester.callClaude(mode, slot, null, call, false, PING_MESSAGES, "gate_ping", null);
        PingResult p = new PingResult(slot, PromptLabTester.STAGE_CLAUDE, call.model(), r.ok(), false, r.latencyMs(),
            r.errorKind(), r.error());
        if (p.ok()) remember(pingCache, key, PING_TTL_MS);
        return p;
    }

    /** [3단계] 극장 배치 핑 — 운영 배치와 같은 completeJson(칸의 모델·예산·온도), 고정 문장. */
    private PingResult pingTheater(String slot, SlotCodeDefaults.TheaterParams tp) {
        String key = "theater|" + tp.model() + "|" + tp.maxTokens() + "|" + tp.temperature();
        if (cached(pingCache, key)) return new PingResult(slot, PromptLabTester.STAGE_OPENROUTER, tp.model(), true, true, 0, null, null);
        PromptLabTester.Result r = tester.callTheater(slot, null, tp.model(), PING_MESSAGES.get(0).content(),
            PING_MESSAGES.get(1).content(), tp.maxTokens(), tp.temperature(), "gate_ping", null, "gate:ping");
        PingResult p = new PingResult(slot, PromptLabTester.STAGE_OPENROUTER, tp.model(), r.ok(), false, r.latencyMs(),
            r.errorKind(), r.error());
        if (p.ok()) remember(pingCache, key, PING_TTL_MS);
        return p;
    }

    private PingResult pingOpenRouter(String mode, String slot, PromptLabConfig.OpenRouterStage or, int baseVersion) {
        String key = "openrouter|" + PromptLabJson.write(or);
        if (cached(pingCache, key)) return new PingResult(slot, PromptLabTester.STAGE_OPENROUTER, or.model(), true, true, 0, null, null);
        PromptLabTester.Result r = tester.callOpenRouter(mode, slot, null, or, PING_MESSAGES, "gate_ping", null);
        PingResult p = new PingResult(slot, PromptLabTester.STAGE_OPENROUTER, or.model(), r.ok(), false, r.latencyMs(),
            r.errorKind(), r.error());
        if (p.ok()) remember(pingCache, key, PING_TTL_MS);
        return p;
    }

    // ━━━━━━━━━━ 5. 표본 방 실제 프롬프트 시험 ━━━━━━━━━━

    /**
     * 실제 프롬프트 시험 대상 칸 — 칸 실효 체인이 코드 기본값과 다른 모든 칸, 그리고 프롬프트(블록·추가 블록·캐시 정책)가 바뀌었으면 NORMAL.
     * 모드의 칸 순서.
     */
    List<String> liveTestSlots(String mode, PromptLabConfig cfg) {
        ModeDef def = PromptLabCatalog.mode(mode);
        Set<String> s = new LinkedHashSet<>();
        if (codeDefaults != null) s.addAll(codeDefaults.slotsDifferingFromCode(mode, cfg));
        else if (!cfg.slots().isEmpty()) s.addAll(def.slots());   // 코드값 미상 — 칸 설정이 있으면 모두(보수적)
        if (SlotCodeDefaults.changesPrompt(cfg)) s.add(PromptLabCatalog.NORMAL);
        // [수리 리뷰 중-1] 시크릿일 때만 놓이는 블록(id에 secret)·시크릿 조건 블록을 바꿨으면 일반 방 시험으로는 원리적으로 못 본다 → SECRET도
        if (touchesSecretPrompt(cfg)) s.add(PromptLabCatalog.SECRET);
        List<String> out = new ArrayList<>();
        for (String slot : def.slots()) if (s.contains(slot)) out.add(slot);
        return out;
    }

    /**
     * 프롬프트 변경이 시크릿 경로에 닿는지 — 시크릿 전용 블록(id에 "secret": v1.secret_mode·v1.stat_system_secret·v2.role_secret·
     * v2.principles_secret)을 바꿨거나, 블록·추가 블록에 시크릿 축 조건("secret")을 걸었으면 참.
     */
    static boolean touchesSecretPrompt(PromptLabConfig cfg) {
        if (cfg == null) return false;
        for (Map.Entry<String, PromptLabConfig.BlockOverride> e : cfg.blocks().entrySet()) {
            if (e.getKey().contains(PromptLabCatalog.AXIS_SECRET)) return true;
            if (e.getValue() != null && hasSecretCondition(e.getValue().conditions())) return true;
        }
        for (PromptLabConfig.AddedBlock a : cfg.added())
            if (a != null && hasSecretCondition(a.conditions())) return true;
        return false;
    }

    private static boolean hasSecretCondition(List<String> conditions) {
        return conditions != null && conditions.contains(PromptLabCatalog.AXIS_SECRET);
    }

    /**
     * 시크릿 실효 상태별 표본 1벌 — 표본 방을 찾아 이 설정으로 실제 조립한 메시지(대화 기록 + 고정 유저 문장)와 가림 함수를 만든다.
     * 읽기 전용 트랜잭션(DB 워커 스레드). 방이 없거나 조립이 실패하면 사유만 싣는다(그 상태의 칸은 시험 실패).
     */
    Map<Boolean, LiveSample> liveSamples(String mode, PromptLabConfig cfg, Set<Boolean> states) {
        java.util.function.Supplier<Map<Boolean, LiveSample>> work = () -> {
            Map<Boolean, LiveSample> out = new LinkedHashMap<>();
            for (Boolean secret : states) out.put(secret, liveSample(mode, cfg, secret));
            return out;
        };
        return readOnlyTx == null ? work.get() : readOnlyTx.execute(s -> work.get());
    }

    private LiveSample liveSample(String mode, PromptLabConfig cfg, boolean secret) {
        String what = secret ? "시크릿 실효 on" : "시크릿 실효 off";
        ChatRoom room;
        try {
            room = collector.liveTestRoom(mode, secret);
        } catch (RuntimeException e) {
            return new LiveSample(null, null, null, what + " 표본 방 조회 실패: " + brief(e));
        }
        if (room == null)
            return new LiveSample(null, null, null, "표본 방 없음 — " + mode + "에 " + what + " 방이 없어 "
                + (secret ? "시크릿 칸(SECRET·SECRET_BOOST)" : "일반 칸(NORMAL·BOOST)") + "을 실제 프롬프트로 시험하지 못했다");
        try {
            PromptLabPreviewCollector.Input in = collector.collect(mode, room, secret, false, null);
            List<PromptFragment> lab = PromptLabAssembler.apply(mode, in.defaults(), in.axes(), cfg, in.vars());
            LinkedHashMap<String, String> groups = PromptLabPreviewCollector.join(mode, lab);
            List<OpenAiMessage> msgs = collector.messages(in, groups, cfg.m1CachePolicy(), LIVE_TEST_MESSAGE);
            if (msgs == null || msgs.isEmpty()) return new LiveSample(room.getId(), null, null, "표본 방 메시지 조립 결과가 비었다");
            return new LiveSample(room.getId(), List.copyOf(msgs), collector.masker(room), null);
        } catch (RuntimeException | StackOverflowError e) {
            return new LiveSample(room.getId(), null, null, "표본 방 " + room.getId() + " 조립 실패: " + brief(e));
        }
    }

    List<LiveTest> liveTest(String mode, PromptLabConfig cfg, Map<String, EffectiveSlot> cd, String hash, List<String> slots,
                            Map<Boolean, LiveSample> samples, List<String> warnings, Progress progress) {
        ModeDef def = PromptLabCatalog.mode(mode);
        Map<String, EffectiveSlot> eff;
        try {
            eff = SlotResolver.resolve(mode, cfg.slots(), cd);
        } catch (RuntimeException e) {
            return List.of(new LiveTest("*", "-", null, null, false, null, null, false, 0, null, "resolve", e.getMessage()));
        }
        SecretModelPolicy policy = runtime.secretPolicy() == null ? SecretModelPolicy.DEFAULT : runtime.secretPolicy();
        List<Planned<LiveTest>> plan = new ArrayList<>();
        boolean claudeNoted = false;
        for (String slot : slots) {
            boolean secretSlot = def.secretSlots().contains(slot);
            LiveSample s = samples == null ? null : samples.get(secretSlot);
            if (s == null || s.messages() == null) {
                LiveTest missing = new LiveTest(slot, "-", null, s == null ? null : s.roomId(), false, null, null, false, 0, null,
                    "no_sample", s == null ? "표본 없음" : s.missing());
                plan.add(new Planned<>(slot, "표본 없음", () -> missing));
                continue;
            }
            EffectiveSlot e = eff.get(slot);
            if (e == null) continue;
            if (theater(mode)) {
                // [3단계] 극장 배치: 그 칸이었다면의 실제 요청(칸 모델이 이기면 그것, 아니면 표본 화자의 캐릭터 모델) 1회
                String codeModel = PromptLabCatalog.BOOST.equals(slot) ? s.codeModelBoost() : s.codeModelNormal();
                SlotCodeDefaults.TheaterParams tp = SlotCodeDefaults.theaterParams(e, codeModel);
                plan.add(new Planned<>(slot, tp.model(), () -> liveTheater(slot, tp, s, hash)));
                continue;
            }
            // 운영 턴과 같은 체인: Claude 단계(일반 칸·키 있음) → 마지막 단계 OpenRouter(파싱 폴백이 없는 단계)
            ClaudeCall call = secretSlot || !def.claudeAllowed() || codeDefaults == null ? null : codeDefaults.claudeCall(mode, slot, e);
            if (call != null) {
                if (tester.claudeEnabled()) plan.add(new Planned<>(slot, call.model(), () -> liveClaude(mode, slot, call, s, hash)));
                else if (!claudeNoted) {
                    warnings.add("CLAUDE_API_KEY 없음 — Claude 단계는 실제 시험을 생략했다(운영 턴도 Claude를 건너뛴다)");
                    claudeNoted = true;
                }
            }
            PromptLabConfig.OpenRouterStage or = e.openrouter();
            EffectiveSlot code = cd == null ? null : cd.get(slot);
            if (secretSlot && code != null && !Objects.equals(or, code.openrouter()) && !policy.allows(or.model()))
                or = code.openrouter();   // 런타임 이중 방어와 같은 판정(검증기가 먼저 막는다)
            PromptLabConfig.OpenRouterStage stage = or;
            plan.add(new Planned<>(slot, stage == null ? null : stage.model(), () -> liveOpenRouter(mode, slot, stage, s, hash)));
        }
        return runPlanned(STEP_LIVETEST, plan, progress == null ? Progress.NONE : progress);
    }

    private LiveTest liveClaude(String mode, String slot, ClaudeCall call, LiveSample s, String hash) {
        String key = hash + "|" + slot + "|" + PromptLabTester.STAGE_CLAUDE;
        if (cached(liveCache, key))
            return new LiveTest(slot, PromptLabTester.STAGE_CLAUDE, call.model(), s.roomId(), true, true, null, true, 0, null, null, null);
        PromptLabTester.Result r = tester.callClaude(mode, slot, null, call, false, s.messages(), PURPOSE_LIVE, s.mask());
        LiveTest t = liveResult(slot, PromptLabTester.STAGE_CLAUDE, call.model(), s.roomId(), r);
        if (t.ok()) remember(liveCache, key, LIVE_TTL_MS);
        return t;
    }

    private LiveTest liveOpenRouter(String mode, String slot, PromptLabConfig.OpenRouterStage or, LiveSample s, String hash) {
        String key = hash + "|" + slot + "|" + PromptLabTester.STAGE_OPENROUTER;
        if (cached(liveCache, key))
            return new LiveTest(slot, PromptLabTester.STAGE_OPENROUTER, or.model(), s.roomId(), true, true, null, true, 0, null, null, null);
        PromptLabTester.Result r = tester.callOpenRouter(mode, slot, null, or, s.messages(), PURPOSE_LIVE, s.mask());
        LiveTest t = liveResult(slot, PromptLabTester.STAGE_OPENROUTER, or.model(), s.roomId(), r);
        if (t.ok()) remember(liveCache, key, LIVE_TTL_MS);
        return t;
    }

    /** [3단계] 극장 배치 실제 시험 1회 — 운영 파서(LlmSceneBatchOutput) 통과 + 씬 1개 이상이어야 통과. */
    private LiveTest liveTheater(String slot, SlotCodeDefaults.TheaterParams tp, LiveSample s, String hash) {
        String key = hash + "|" + slot + "|" + PromptLabTester.STAGE_OPENROUTER;
        if (cached(liveCache, key))
            return new LiveTest(slot, PromptLabTester.STAGE_OPENROUTER, tp.model(), s.roomId(), true, true, null, true, 0, null, null, null);
        String runKey = "gate:" + (s.sampleId() != null ? "sample:" + s.sampleId() : "room:" + s.roomId());
        PromptLabTester.Result r = tester.callTheater(slot, null, tp.model(), s.messages().get(0).content(),
            s.messages().get(1).content(), tp.maxTokens(), tp.temperature(), PURPOSE_LIVE, s.mask(), runKey);
        LiveTest t = liveResult(slot, PromptLabTester.STAGE_OPENROUTER, tp.model(), s.roomId(), r);
        if (t.ok()) remember(liveCache, key, LIVE_TTL_MS);
        return t;
    }

    private static LiveTest liveResult(String slot, String stage, String model, Long roomId, PromptLabTester.Result r) {
        boolean ok = r != null && r.liveUsable();
        String kind = r == null ? "no_result" : r.errorKind() != null ? r.errorKind()
            : !Boolean.TRUE.equals(r.liveParsed()) ? "parse" : ok ? null : "no_scenes";
        return new LiveTest(slot, stage, model, roomId, ok, r == null ? null : r.liveParsed(), r == null ? null : r.sceneCount(),
            false, r == null ? 0 : r.latencyMs(), r == null ? null : r.stopReason(), kind, r == null ? "시험 결과 없음" : r.error());
    }

    // ━━━━━━━━━━ 캐시 ━━━━━━━━━━

    private void remember(Map<String, Long> cache, String key, long ttl) {
        long now = clock.getAsLong();
        if (cache.size() >= MAX_TICKETS) cache.values().removeIf(exp -> exp <= now);
        if (cache.size() < MAX_TICKETS * 5) cache.put(key, now + ttl);
    }

    /** 같은 키의 성공이 유효 시간 안에 있었는지(성공만 캐시한다). */
    private boolean cached(Map<String, Long> cache, String key) {
        Long exp = cache.get(key);
        if (exp == null) return false;
        if (exp <= clock.getAsLong()) {
            cache.remove(key);
            return false;
        }
        return true;
    }
}
