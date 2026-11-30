package com.spring.aichat.service.promptlab;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.spring.aichat.domain.chat.ChatRoom;
import com.spring.aichat.domain.promptlab.PromptLabVersion;
import com.spring.aichat.domain.promptlab.PromptLabVersionRepository;
import com.spring.aichat.dto.admin.promptlab.PromptLabDtos.*;
import com.spring.aichat.dto.openai.OpenAiMessage;
import com.spring.aichat.exception.BusinessException;
import com.spring.aichat.exception.ErrorCode;
import com.spring.aichat.exception.RateLimitException;
import com.spring.aichat.external.ClaudeChatStreamClient;
import com.spring.aichat.external.ClaudeChatStreamClient.ClaudeCall;
import com.spring.aichat.external.LlmCircuitBreaker;
import com.spring.aichat.security.ApiRateLimiter;
import com.spring.aichat.service.audit.AuditLogService;
import com.spring.aichat.service.prompt.fragment.PromptFragment;
import com.spring.aichat.service.prompt.fragment.PromptShadowComparator;
import com.spring.aichat.service.promptlab.PromptLabCatalog.BlockDef;
import com.spring.aichat.service.promptlab.PromptLabCatalog.ModeDef;
import com.spring.aichat.service.promptlab.PromptLabConfig.ClaudeStage;
import com.spring.aichat.service.promptlab.PromptLabConfig.EffectiveSlot;
import com.spring.aichat.service.promptlab.PromptLabConfig.OpenRouterStage;
import com.spring.aichat.service.theater.TheaterBatchGenerator;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.*;
import java.util.function.UnaryOperator;

/**
 * [프롬프트 실험실 1c · stage1 spec §6·§7 · docs/67 §2-5·§6·§7] 어드민 API 서비스 — 1a 버전 서비스 위에 권한·게이트·미리보기·시험·지표를 얹는다.
 *
 * <ul>
 *   <li><b>쓰기(라이브 저장·되돌리기·해제·재로드)</b>: env 허용 목록 {@code app.admin.prompt-publishers}(쉼표 구분 username, 빈 값 = 아무도 못 씀) → 아니면 403.
 *       한 트랜잭션 = 버전 행 + 감사(1a). 커밋 후: 런타임 교체(1a) + 바뀐 칸의 Claude 쿨다운 초기화(옛·새 키) + 게이트 토큰 소멸.</li>
 *   <li><b>조회·검증·게이트·미리보기·시험</b>: ADMIN 전체. 방 열람(미리보기·시험)과 게이트는 감사 로그에 남긴다(별도 트랜잭션, 열람 전에).</li>
 *   <li><b>미리보기</b>: 읽기 전용 트랜잭션 + {@link PromptLabPreviewCollector}(턴 함수 미사용). 닉네임·페르소나는 가린다.</li>
 *   <li><b>시험</b>: 관리자당 분당 5회. 수집(읽기 전용 트랜잭션)을 끝낸 뒤 트랜잭션 밖에서 {@link PromptLabTester}로 1회 호출(폴백·서킷·쿨다운 없음).</li>
 * </ul>
 */
@Slf4j
@Service
public class PromptLabAdminService {

    public static final String ACTION_ROOM_VIEW = "PROMPT_LAB_ROOM_VIEW";
    public static final String ACTION_TEST = "PROMPT_LAB_TEST";
    public static final String ACTION_GATE = "PROMPT_LAB_GATE";
    public static final String ACTION_RELOAD = "PROMPT_LAB_RELOAD";
    public static final String ACTION_SHADOW_TOGGLE = "PROMPT_LAB_SHADOW_TOGGLE";
    static final int TEST_LIMIT_PER_MIN = 5;
    static final int GATE_LIMIT_PER_MIN = 10;
    static final int MAX_MESSAGE = 4_000;
    private static final ObjectMapper JSON = new ObjectMapper();

    private final PromptLabVersionService versionService;
    private final PromptLabVersionRepository versions;
    private final PromptLabRuntime runtime;
    private final SlotCodeDefaults codeDefaults;
    private final PromptLabGate gate;
    private final PromptLabPreviewCollector collector;
    private final PromptLabTester tester;
    private final PromptLabMetricsService metrics;
    private final PromptLabRunRecorder recorder;
    private final ClaudeChatStreamClient claude;
    private final LlmCircuitBreaker circuit;
    private final ChatModelChain chain;
    private final PromptLabAssembler assembler;
    private final AuditLogService audit;
    private final ApiRateLimiter rateLimiter;
    private final TransactionTemplate tx;
    private final TransactionTemplate readOnlyTx;
    private final Set<String> publishers;
    private final PromptLabDbWorker db;
    /** 0단계 섀도(누적 표시·토글) — null이면 생략(테스트). */
    private final PromptShadowComparator shadow;
    /** [2단계] 비동기 게이트 작업 표. */
    private final PromptLabGateJobs gateJobs;
    /** [3단계] 극장 배치 미리보기·시험 입력(실제 극장 방 / 내장 표본) — null이면 극장 미리보기·시험 400. */
    private final TheaterLabInputs theaterInputs;

    @SuppressWarnings("java:S107")
    public PromptLabAdminService(PromptLabVersionService versionService, PromptLabVersionRepository versions,
                                 PromptLabRuntime runtime, SlotCodeDefaults codeDefaults, PromptLabGate gate,
                                 PromptLabPreviewCollector collector, PromptLabTester tester, PromptLabMetricsService metrics,
                                 PromptLabRunRecorder recorder, ClaudeChatStreamClient claude, LlmCircuitBreaker circuit,
                                 ChatModelChain chain, PromptLabAssembler assembler, AuditLogService audit,
                                 ApiRateLimiter rateLimiter, PlatformTransactionManager txm,
                                 String publishers, PromptLabDbWorker db,
                                 PromptShadowComparator shadow, PromptLabGateJobs gateJobs) {
        this(versionService, versions, runtime, codeDefaults, gate, collector, tester, metrics, recorder, claude, circuit, chain,
            assembler, audit, rateLimiter, txm, publishers, db, shadow, gateJobs, null);
    }

    @SuppressWarnings("java:S107")
    @org.springframework.beans.factory.annotation.Autowired
    public PromptLabAdminService(PromptLabVersionService versionService, PromptLabVersionRepository versions,
                                 PromptLabRuntime runtime, SlotCodeDefaults codeDefaults, PromptLabGate gate,
                                 PromptLabPreviewCollector collector, PromptLabTester tester, PromptLabMetricsService metrics,
                                 PromptLabRunRecorder recorder, ClaudeChatStreamClient claude, LlmCircuitBreaker circuit,
                                 ChatModelChain chain, PromptLabAssembler assembler, AuditLogService audit,
                                 ApiRateLimiter rateLimiter, PlatformTransactionManager txm,
                                 @Value("${app.admin.prompt-publishers:}") String publishers, PromptLabDbWorker db,
                                 PromptShadowComparator shadow, PromptLabGateJobs gateJobs, TheaterLabInputs theaterInputs) {
        this.theaterInputs = theaterInputs;
        this.gateJobs = gateJobs;
        this.versionService = versionService;
        this.versions = versions;
        this.runtime = runtime;
        this.codeDefaults = codeDefaults;
        this.gate = gate;
        this.collector = collector;
        this.tester = tester;
        this.metrics = metrics;
        this.recorder = recorder;
        this.claude = claude;
        this.circuit = circuit;
        this.chain = chain;
        this.assembler = assembler;
        this.audit = audit;
        this.rateLimiter = rateLimiter;
        this.tx = new TransactionTemplate(txm);
        this.readOnlyTx = PromptLabGate.readOnly(txm);
        this.publishers = parsePublishers(publishers);
        this.db = db == null ? PromptLabDbWorker.direct() : db;
        this.shadow = shadow;
        log.info("🧪 [PROMPT-LAB] 발행 허용 목록 {}명{}", this.publishers.size(),
            this.publishers.isEmpty() ? " — PROMPT_LAB_PUBLISHERS 비어 있음: 라이브 저장·되돌리기·해제 불가" : "");
    }

    static Set<String> parsePublishers(String csv) {
        Set<String> s = new LinkedHashSet<>();
        if (csv == null) return Collections.unmodifiableSet(s);
        for (String p : csv.split(",")) if (!p.isBlank()) s.add(p.trim());
        return Collections.unmodifiableSet(s);
    }

    public boolean isPublisher(String username) {
        return username != null && publishers.contains(username);
    }

    private void requirePublisher(String username) {
        if (!isPublisher(username)) throw new PromptLabExceptions.NotPublisher(username);
    }

    // ━━━━━━━━━━ 공통 ━━━━━━━━━━

    static ModeDef requireMode(String mode) {
        ModeDef def = PromptLabCatalog.mode(mode);
        if (def == null)
            throw new BusinessException(ErrorCode.BAD_REQUEST, "모르는 모드: " + mode + " (허용: " + PromptLabCatalog.modes() + ")");
        return def;
    }

    /** 요청 config → 설정(엄격). null·JSON null이면 null. 해석 실패는 400(details.errors = CONFIG_PARSE). */
    static PromptLabConfig parseConfig(JsonNode node) {
        if (node == null || node.isNull() || node.isMissingNode()) return null;
        try {
            return PromptLabJson.fromTree(node);
        } catch (IllegalArgumentException e) {
            throw new PromptLabExceptions.Invalid(new PromptLabValidator.Result(
                List.of(new PromptLabValidator.Issue(PromptLabValidator.ERROR, "CONFIG_PARSE", "config", e.getMessage())),
                List.of()));
        }
    }

    private PromptLabVersion liveRow(String mode) {
        return versions.findTopByModeOrderByVersionNoDesc(mode).orElse(null);
    }

    private static PromptLabConfig configOf(PromptLabVersion v) {
        if (v == null || v.isClear() || v.getConfigJson() == null) return PromptLabConfig.empty();
        try {
            return PromptLabJson.parse(v.getConfigJson());
        } catch (IllegalArgumentException e) {
            return PromptLabConfig.empty();
        }
    }

    private static JsonNode tree(String json) {
        if (json == null) return null;
        try {
            return JSON.readTree(json);
        } catch (Exception e) {
            return JSON.getNodeFactory().textNode(json);
        }
    }

    /**
     * 감사 — 열람·시험·게이트·재로드는 별도 트랜잭션으로 먼저 남긴다(열람이 실패해도 시도는 남는다).
     * DB 워커 스레드에서 쓴다 — 요청 스레드가 open-in-view로 커넥션을 쥔 채 LLM을 기다리지 않게(리뷰 중-1).
     */
    private void auditAction(String username, String action, String targetType, String targetId, String summary,
                             Map<String, Object> detail) {
        String json = PromptLabJson.write(detail);
        db.run(() -> tx.executeWithoutResult(s -> audit.record(null, username, action, targetType, targetId,
            clip(summary, 500), json)));
    }

    private static String clip(String s, int max) {
        return s == null || s.length() <= max ? s : s.substring(0, max);
    }

    private static void afterCommit(Runnable r) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    r.run();
                }
            });
        } else {
            r.run();
        }
    }

    // ━━━━━━━━━━ GET defaults ━━━━━━━━━━

    public DefaultsResponse defaults(String mode) {
        ModeDef def = requireMode(mode);
        Map<String, String> hashes = PromptLabCatalog.baseHashes(mode);
        List<BlockInfo> blocks = new ArrayList<>();
        for (int i = 0; i < def.blocks().size(); i++) {
            BlockDef b = def.blocks().get(i);
            blocks.add(new BlockInfo(b.id(), b.kind(), b.group(), b.sep(), b.locked(),
                b.isText() ? def.templates().get(b.id()) : null, i, hashes.get(b.id())));
        }
        Map<String, EffectiveSlot> cd = runtime.codeDefaults(mode);
        boolean theater = PromptLabCatalog.THEATER_BATCH.equals(mode);
        List<SlotInfo> slots = new ArrayList<>();
        for (String slot : def.slots()) {
            EffectiveSlot e = cd == null ? null : cd.get(slot);
            Map<String, Object> or = e == null ? null : openRouterView(e.openrouter());
            if (theater && or != null) {
                or.put("characterModelOverride", e.characterModelOverride());
                or.put("modelDisplay", "캐릭터 llm_model_name(TheaterModelResolver — 방·화자마다 다르다)");
            }
            slots.add(new SlotInfo(slot, def.defaultParents().get(slot), e == null ? null : claudeView(e.claude()),
                or, sources(mode, slot), cd == null ? "코드값 미상 — 설정 값만 검증한다" : null));
        }
        List<String> notes = theater ? List.of(THEATER_APPLY_NOTE,
            "칸은 NORMAL·BOOST(부스트 = 유저 boostMode). BOOST는 NORMAL의 temperature·maxTokens만 상속하고 "
                + "characterModelOverride·openrouter.model은 상속하지 않는다 — 부스트에도 칸 모델을 쓰려면 BOOST에 직접 지정. "
                + "시크릿 칸 없음 — 극장 시크릿은 호출부에서 false 고정",
            "Claude 단계 없음 — 극장 배치는 OpenRouter completeJson(비스트리밍·json_object·잘림 1회 재시도, 상한 16384) 한 단계",
            "칸에서 바꿀 수 있는 값: characterModelOverride·openrouter.model·temperature·maxTokens(2048~16384, 4000 미만은 잘림 경고). "
                + "characterModelOverride=false(기본)면 모델은 지금처럼 캐릭터 llm_model_name — 칸 모델은 무시된다",
            "user 메시지 = th.trigger(끌 수 없음·본문 편집 가능). 최근 씬 기억 = th.recent_scenes(D 끝, 앞 구분자 \\n\\n). "
                + "system = S + \\n\\n + D + \\n\\n + O",
            "실험실 호출이 실패하거나(HTTP·네트워크) 응답이 파싱·검증(씬 1개 이상)을 통과하지 못하면 그 배치는 운영 코드 경로로 1회 다시 만든다")
            : List.of(
            "칸 기본 상속은 inherit를 쓰지 않는다 — 명시 inherit는 부모 실효값(Claude 단계 포함)을 그대로 물려받아 의미가 다르다",
            "SECRET·SECRET_BOOST는 Claude 단계를 쓸 수 없다(상속 결과에서도 제거)",
            "claude.thinking null = 자동(모델명 규칙: Haiku만 disabled) — 설정에 thinking을 적으면 모델을 바꿔도 따라가지 않는다");
        List<SampleInfo> samples = theater
            ? TheaterLabInputs.samples().stream().map(s -> new SampleInfo(s.id(), s.label())).toList() : List.of();
        return new DefaultsResponse(mode, def.groups(), def.cachedGroup(), blocks, List.copyOf(def.axes()),
            List.copyOf(def.perTurnAxes()), List.copyOf(def.variables()), slots, List.copyOf(def.secretSlots()),
            def.claudeAllowed(), hashes, notes, runtime.secretPolicy().prefixes(), theater ? Boolean.FALSE : null, samples,
            theater ? THEATER_APPLY_NOTE : null);
    }

    /** [3단계] 극장 배치 적용 시점 — 캐시는 비우지 않는다(이미 과금된 배치). */
    public static final String THEATER_APPLY_NOTE = "저장한 설정은 다음 배치 생성부터 적용된다 — 이미 만들어 둔 배치(최대 6시간 캐시)는 "
        + "이전 설정으로 서빙된다(캐시를 비우면 이미 낸 배치에 다시 과금되므로 비우지 않는다)";

    static Map<String, Object> claudeView(ClaudeStage c) {
        if (c == null) return null;
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("model", c.model());
        m.put("thinking", c.thinking());
        m.put("thinkingDisplay", c.thinking() != null ? c.thinking()
            : c.model() == null ? "자동(모델명 규칙)" : "자동(모델명 규칙 → " + ClaudeChatStreamClient.defaultThinking(c.model()) + ")");
        m.put("effort", c.effort());
        m.put("maxTokens", c.maxTokens());
        return m;
    }

    static Map<String, Object> openRouterView(OpenRouterStage o) {
        if (o == null) return null;
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("model", o.model());
        m.put("temperature", o.temperature());
        m.put("frequencyPenalty", o.frequencyPenalty());
        m.put("presencePenalty", o.presencePenalty());
        m.put("maxTokens", o.maxTokens());
        m.put("jsonMode", o.jsonMode());
        m.put("reasoningEffort", o.reasoningEffort());
        m.put("routing", o.routing());
        return m;
    }

    /** 칸 기본값 출처(키 이름만 — 값은 모델 ID 외에는 내보내지 않는다). */
    static Map<String, String> sources(String mode, String slot) {
        Map<String, String> m = new LinkedHashMap<>();
        if (PromptLabCatalog.THEATER_BATCH.equals(mode)) {
            m.put("claude", "없음(극장 배치는 OpenRouter completeJson 전용)");
            m.put("openrouter.model", "TheaterModelResolver — 캐릭터 llm_model_name 우선(어드민 캐릭터 편집), 비었을 때만 "
                + (PromptLabCatalog.BOOST.equals(slot) ? "부스트·분기 직후·마지막 챕터 → openai.pro-model" : "분기 직후·마지막 챕터 → openai.pro-model, 그 외 openai.model"));
            m.put("characterModelOverride", "실험실 칸 옵션(기본 false = 위 리졸버 그대로)"
                + (PromptLabCatalog.BOOST.equals(slot) ? " — NORMAL에서 상속하지 않는다(모델도 마찬가지). BOOST에 직접 지정" : ""));
            m.put("openrouter.temperature/maxTokens", "TheaterBatchGenerator 상수 0.9 / 4000 (잘림 재시도 예산 min(max(2×, +4096), 16384))");
            m.put("openrouter.jsonMode", "json_object 고정(바꿀 수 없음)");
            return m;
        }
        boolean boost = PromptLabCatalog.BOOST.equals(slot) || PromptLabCatalog.SECRET_BOOST.equals(slot);
        boolean secret = PromptLabCatalog.SECRET.equals(slot) || PromptLabCatalog.SECRET_BOOST.equals(slot);
        String max = PromptLabCatalog.STORY.equals(mode) ? "8192" : "6144";
        if (secret) {
            m.put("claude", "없음(시크릿 칸 — 이용정책상 Claude 미사용, 코드 가드)");
        } else {
            m.put("claude.model", boost ? "claude-console.boost-model (yml/.env, 공란 = Claude 단계 없음)" : "claude-console.model (yml/.env)");
            m.put("claude.thinking", "코드 규칙(ClaudeChatStreamClient: 모델명이 claude-haiku면 disabled, 그 외 adaptive)");
            m.put("claude.effort", boost ? "claude-console.boost-effort" : "claude-console.effort");
            m.put("claude.maxTokens", "서비스 상수 " + max + " (사고 켜짐이면 +4096을 붙여 전송)");
        }
        m.put("openrouter.model", boost ? "openai.pro-model (yml/.env, BoostModeResolver)" : "openai.model (yml/.env, BoostModeResolver)");
        m.put("openrouter.temperature/frequencyPenalty/presencePenalty", "서비스 상수 0.8 / 0.3 / 0.15");
        m.put("openrouter.maxTokens", "서비스 상수 " + max);
        m.put("openrouter.jsonMode", "서비스 상수 json_object");
        m.put("openrouter.routing", "코드(google_circuit — AI Studio 1차·TTFT 2초 초과면 Vertex, LlmCircuitBreaker)");
        return m;
    }

    // ━━━━━━━━━━ GET live ━━━━━━━━━━

    public LiveResponse live(String mode, String username) {
        requireMode(mode);
        PromptLabVersion v = liveRow(mode);
        PromptLabRuntime.ModeStatus st = runtime.status(mode);
        List<CodeDefaultChange> changed = new ArrayList<>();
        List<String> newBlocks = new ArrayList<>();
        List<String> removedBlocks = new ArrayList<>();
        if (v != null && !v.isClear() && v.getBaseHashesJson() != null) {
            Map<String, String> saved = savedHashes(v.getBaseHashesJson());
            Map<String, String> now = PromptLabCatalog.baseHashes(mode);
            PromptLabConfig cfg = configOf(v);
            for (String id : cfg.blocks().keySet()) {
                String a = saved.get(id), b = now.get(id);
                if (!Objects.equals(a, b)) changed.add(new CodeDefaultChange(id, a, b));
            }
            for (String id : now.keySet()) if (!saved.isEmpty() && !saved.containsKey(id)) newBlocks.add(id);
            for (String id : saved.keySet()) if (!now.containsKey(id)) removedBlocks.add(id);
        }
        List<PromptLabMetrics.Alert> alerts = metrics.alerts(mode);
        return new LiveResponse(mode, v == null ? 0 : v.getVersionNo(), v == null ? null : v.getId(),
            v == null ? null : v.getKind(), v == null ? null : tree(v.getConfigJson()), v == null ? null : v.getSavedBy(),
            v == null ? null : v.getReason(), v == null ? null : v.getCreatedAt(),
            st != null && st.applied(), st != null && st.degraded(), st == null ? null : st.degradedReason(),
            runtime.isEnabled(), changed, newBlocks, removedBlocks, alerts, isPublisher(username), shadowOf(mode));
    }

    /** [1단계 수리 · 리뷰 중-2] 모드의 섀도 누적(기동 이후) — 라이브 버전이 있는 모드는 섀도가 대조하지 않는다. */
    private Map<String, Object> shadowOf(String mode) {
        if (shadow == null) return null;
        try {
            Map<String, Object> m = new LinkedHashMap<>(shadow.sinceBoot(PromptLabGate.shadowKey(mode)));
            m.put("minComparedForGate", PromptLabGate.SHADOW_MIN_COMPARED);
            return m;
        } catch (RuntimeException e) {
            return Map.of("error", String.valueOf(e.getMessage()));
        }
    }

    /**
     * [1단계 수리 · 리뷰 하-7] 섀도 대조 켜기·끄기 — 0단계 "불일치 시 오라클 대체" 안전망을 바꾸는 운영 쓰기라 발행자 전용 + 감사.
     */
    public Map<String, Object> setShadow(boolean enabled, String username) {
        requirePublisher(username);
        if (shadow == null) throw new BusinessException(ErrorCode.BAD_REQUEST, "섀도 대조기가 없다");
        Object before = shadow.snapshot().get("enabled");
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("from", before);
        d.put("to", enabled);
        auditAction(username, ACTION_SHADOW_TOGGLE, PromptLabVersionService.AUDIT_TARGET_TYPE, "shadow",
            "프롬프트 섀도 대조 " + (enabled ? "켜기" : "끄기") + "(오라클 대체 안전망)", d);
        return shadow.setEnabled(enabled);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, String> savedHashes(String json) {
        try {
            return JSON.readValue(json, LinkedHashMap.class);
        } catch (Exception e) {
            return Map.of();
        }
    }

    // ━━━━━━━━━━ GET versions ━━━━━━━━━━

    public Page<VersionSummary> versions(String mode, int page, int size) {
        requireMode(mode);
        return versions.findByModeOrderByVersionNoDesc(mode,
                PageRequest.of(Math.max(page, 0), Math.min(Math.max(size, 1), 100)))
            .map(v -> new VersionSummary(v.getId(), v.getMode(), v.getVersionNo(), v.getKind(), v.getSavedBy(), v.getReason(),
                v.getCreatedAt()));
    }

    public VersionDetail version(long id) {
        PromptLabVersion v = versions.findById(id)
            .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND, "버전 없음: " + id));
        return new VersionDetail(v.getId(), v.getMode(), v.getVersionNo(), v.getKind(), tree(v.getConfigJson()),
            tree(v.getBaseHashesJson()), v.getSavedBy(), v.getReason(), v.getCreatedAt());
    }

    // ━━━━━━━━━━ POST validate ━━━━━━━━━━

    public ValidateResponse validate(String mode, JsonNode configNode) {
        requireMode(mode);
        PromptLabConfig cfg;
        try {
            cfg = parseConfig(configNode);
        } catch (PromptLabExceptions.Invalid e) {
            return new ValidateResponse(mode, false, e.result().errors(), e.result().warnings(), null, null);
        }
        if (cfg == null) cfg = PromptLabConfig.empty();
        PromptLabValidator.Result r = PromptLabValidator.validate(mode, cfg, runtime.codeDefaults(mode), runtime.secretPolicy());
        PromptLabVersion live = liveRow(mode);
        PromptLabVersionService.Diff diff = null;
        if (r.ok()) {
            try {
                diff = PromptLabVersionService.diff(mode, configOf(live), cfg, runtime.codeDefaults(mode));
            } catch (RuntimeException ignored) { }
        }
        return new ValidateResponse(mode, r.ok(), r.errors(), r.warnings(), live == null ? 0 : live.getVersionNo(), diff);
    }

    // ━━━━━━━━━━ POST gate ━━━━━━━━━━

    /**
     * [2단계 · 비동기] 게이트 작업을 만들어 돌려준다(HTTP 202). LLM 없이 끝나는 검사(모드·극장 배치·설정 해석·config 없음·분당 횟수)는
     * 여기서 바로 400·429. 실행기가 가득 차면 429. 감사는 작업 스레드에서 남긴다 — 시작 1행(작업 id·설정 해시)과,
     * 표본 방이 정해진 뒤 표본 대화가 외부 LLM으로 나가기 전에 1행(작업 id·dry-run 방·실제 시험 방, phase=samples).
     */
    public PromptLabGateJobs.GateJob gate(String mode, JsonNode configNode, String username) {
        // [2단계 통합 리뷰 중-3] 게이트는 저장 전 절차라 발행자 전용 — 비발행자는 편집·미리보기·1턴 시험까지(리드 결정).
        // 실제 모델을 여러 번 부르고 실행기(스레드 2·대기 4)를 같이 쓰므로 비발행자가 발행자의 게이트를 429로 밀어내지 못하게 한다.
        requirePublisher(username);
        requireMode(mode);
        PromptLabConfig cfg = parseConfig(configNode);
        if (cfg == null) throw new BusinessException(ErrorCode.BAD_REQUEST, "config 필요 — 운영 코드 경로로 돌아가려면 해제(clear)를 쓴다");
        if (rateLimiter.isRateLimited("prompt-lab-gate", username, GATE_LIMIT_PER_MIN, 60))
            throw new RateLimitException("게이트는 관리자당 분당 " + GATE_LIMIT_PER_MIN + "회까지(실제 모델 핑 포함)", 60);
        String hash = PromptLabGate.configHash(mode, cfg);
        return gateJobs.submit(username, mode, hash, (jobId, progress) -> {
            Map<String, Object> d = new LinkedHashMap<>();
            d.put("jobId", jobId);
            d.put("phase", "start");
            d.put("mode", mode);
            d.put("configHash", hash);
            auditAction(username, ACTION_GATE, PromptLabVersionService.AUDIT_TARGET_TYPE, mode,
                mode + " 저장 게이트 실행(작업 " + jobId + " — 표본 방 dry-run·바뀐 칸 핑·표본 방 실제 시험)", d);
            return gate.run(mode, cfg, username, PromptLabGate.Progress.withSamples(progress, (dryRooms, liveRooms) -> {
                Map<String, Object> s = new LinkedHashMap<>();
                s.put("jobId", jobId);
                s.put("phase", "samples");
                s.put("mode", mode);
                s.put("configHash", hash);
                s.put("dryRunRoomIds", dryRooms);
                s.put("liveTestRoomIds", liveRooms);
                auditAction(username, ACTION_GATE, PromptLabVersionService.AUDIT_TARGET_TYPE, mode,
                    mode + " 저장 게이트 표본 방(작업 " + jobId + ") dry-run " + dryRooms + " · 실제 시험 " + liveRooms, s);
            }));
        });
    }

    /** [2단계] 게이트 작업 조회 — 없거나 만료 404, 다른 관리자 것 403. */
    public PromptLabGateJobs.GateJob gateJob(String jobId, String username) {
        return gateJobs.get(jobId, username);
    }

    /** [2단계] 게이트 작업 취소(best-effort — 다음 단계·다음 LLM 호출 전에 멈춘다). */
    public PromptLabGateJobs.GateJob cancelGate(String jobId, String username) {
        return gateJobs.cancel(jobId, username);
    }

    // ━━━━━━━━━━ PUT live / POST revert / POST clear ━━━━━━━━━━

    public PublishResponse publish(PublishRequest req, String username) {
        requirePublisher(username);
        String mode = req.mode();
        requireMode(mode);
        PromptLabConfig cfg = parseConfig(req.config());
        if (cfg == null) throw new BusinessException(ErrorCode.BAD_REQUEST, "config 필요 — 운영 코드 경로로 돌아가려면 해제(clear)를 쓴다");
        requireReason(req.reason());
        if (req.baseVersion() == null) throw new BusinessException(ErrorCode.BAD_REQUEST, "baseVersion 필요");
        int live = versionService.liveVersionNo(mode);
        if (req.baseVersion() != live) throw new PromptLabExceptions.Conflict(mode, req.baseVersion(), live);
        gate.verify(mode, req.gateToken(), cfg, req.baseVersion());
        return write(mode, username, () -> versionService.save(mode, req.baseVersion(), cfg, req.reason(), username),
            () -> gate.consume(req.gateToken()));
    }

    public PublishResponse revert(RevertRequest req, String username) {
        requirePublisher(username);
        requireMode(req.mode());
        requireReason(req.reason());
        if (req.versionId() == null || req.baseVersion() == null)
            throw new BusinessException(ErrorCode.BAD_REQUEST, "versionId·baseVersion 필요");
        return write(req.mode(), username,
            () -> versionService.revert(req.mode(), req.versionId(), req.baseVersion(), req.reason(), username), null);
    }

    public PublishResponse clear(ClearRequest req, String username) {
        requirePublisher(username);
        requireMode(req.mode());
        requireReason(req.reason());
        if (req.baseVersion() == null) throw new BusinessException(ErrorCode.BAD_REQUEST, "baseVersion 필요");
        return write(req.mode(), username,
            () -> versionService.clear(req.mode(), req.baseVersion(), req.reason(), username), null);
    }

    /** 사유 선검사(버전 서비스와 같은 규칙) — 게이트·409보다 먼저 400을 준다. */
    private static void requireReason(String reason) {
        String r = reason == null ? "" : reason.trim();
        if (r.codePointCount(0, r.length()) < PromptLabVersionService.MIN_REASON)
            throw new BusinessException(ErrorCode.BAD_REQUEST, "사유는 " + PromptLabVersionService.MIN_REASON + "자 이상");
    }

    /**
     * 한 트랜잭션: (이전 라이브 읽기) → 버전 서비스(행 + 감사 + afterCommit 런타임 교체). 커밋 후: 바뀐 칸 쿨다운 초기화 + onCommit.
     */
    private PublishResponse write(String mode, String username, java.util.function.Supplier<PromptLabVersionService.Result> op,
                                  Runnable onCommit) {
        return tx.execute(s -> {
            PromptLabConfig before = configOf(liveRow(mode));
            PromptLabVersionService.Result r = op.get();
            PromptLabConfig after = configOf(r.version());
            List<ClaudeChatStreamClient.CooldownKey> keys = cooldownKeys(mode, r.diff().changedSlots(), before, after);
            afterCommit(() -> {
                try {
                    claude.resetCooldowns(keys);
                    if (!keys.isEmpty()) log.info("🧪 [PROMPT-LAB] {} v{} 바뀐 칸 Claude 쿨다운 초기화 {}", mode, r.version().getVersionNo(), keys);
                } catch (RuntimeException e) {
                    log.warn("🧪 [PROMPT-LAB] 쿨다운 초기화 실패(무해): {}", e.toString());
                }
                if (onCommit != null) onCommit.run();
            });
            return new PublishResponse(mode, r.version().getId(), r.version().getVersionNo(), r.version().getKind(),
                r.previousVersionNo(), r.diff(), r.validation().warnings(), keys.stream().map(Object::toString).toList());
        });
    }

    /**
     * 바뀐 칸의 옛·새 실효 Claude 단계 쿨다운 키(같은 키 중복 제거). <b>코드 기본 키(자유·스토리 모든 칸)는 뺀다</b>(리뷰 하-3) —
     * 그 키의 쿨다운은 실험실 설정이 아니라 Anthropic 상태(과부하·지연)가 쌓은 것이고 다른 모드와 공유하므로, 지우면 과부하 중에 헛시도만 는다.
     * 계산 실패는 빈 목록(무해).
     */
    List<ClaudeChatStreamClient.CooldownKey> cooldownKeys(String mode, List<String> slots, PromptLabConfig before,
                                                          PromptLabConfig after) {
        Map<String, EffectiveSlot> cd = runtime.codeDefaults(mode);
        if (cd == null || codeDefaults == null || slots == null || slots.isEmpty()) return List.of();
        Set<ClaudeChatStreamClient.CooldownKey> keys = new LinkedHashSet<>();
        for (PromptLabConfig c : List.of(before, after)) {
            Map<String, EffectiveSlot> eff;
            try {
                eff = SlotResolver.resolve(mode, c.slots(), cd);
            } catch (RuntimeException e) {
                eff = cd;
            }
            for (String slot : slots) {
                try {
                    ClaudeCall call = codeDefaults.claudeCall(mode, slot, eff.get(slot));
                    if (call != null) keys.add(call.cooldownKey());
                } catch (RuntimeException ignored) { }
            }
        }
        for (String m : List.of(PromptLabCatalog.FREE, PromptLabCatalog.STORY)) {
            Map<String, EffectiveSlot> d = runtime.codeDefaults(m);
            if (d == null) continue;
            d.forEach((slot, e) -> {
                try {
                    ClaudeCall call = codeDefaults.claudeCall(m, slot, e);
                    if (call != null) keys.remove(call.cooldownKey());
                } catch (RuntimeException ignored) { }
            });
        }
        return List.copyOf(keys);
    }

    /** POST reload — DB에서 라이브를 다시 읽는다(일시 DB 오류로 정상 스냅샷을 강등하지 않는다). 발행자 전용. */
    public PromptLabRuntime.ModeStatus reload(String mode, String username) {
        requirePublisher(username);
        requireMode(mode);
        PromptLabRuntime.ModeStatus st = runtime.reload(mode);
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("mode", mode);
        if (st != null) {
            d.put("liveVersionNo", st.liveVersionNo());
            d.put("applied", st.applied());
            d.put("degraded", st.degraded());
        }
        auditAction(username, ACTION_RELOAD, PromptLabVersionService.AUDIT_TARGET_TYPE, mode, mode + " 런타임 재로드", d);
        return st;
    }

    // ━━━━━━━━━━ POST preview ━━━━━━━━━━

    private record Prepared(String mode, String slot, boolean secret, boolean boost, PromptLabConfig cfg,
                            PromptLabPreviewCollector.Input input, LinkedHashMap<String, String> codeGroups,
                            LinkedHashMap<String, String> labGroups, List<PromptFragment> lab, UnaryOperator<String> mask,
                            boolean roomSecretActive, List<OpenAiMessage> messages) {}

    private static String requireSlot(ModeDef def, String slot) {
        if (slot == null || !def.slots().contains(slot))
            throw new BusinessException(ErrorCode.BAD_REQUEST, "모르는 칸: " + slot + " (허용: " + def.slots() + ")");
        return slot;
    }

    /** 요청 설정 검증(오류면 400 + 이슈 목록). null이면 서버 기본 구성(빈 설정). */
    private PromptLabConfig validatedOrEmpty(String mode, JsonNode node) {
        PromptLabConfig cfg = parseConfig(node);
        if (cfg == null) return null;
        PromptLabValidator.Result r = PromptLabValidator.validate(mode, cfg, runtime.codeDefaults(mode), runtime.secretPolicy());
        if (!r.ok()) throw new PromptLabExceptions.Invalid(r);
        return cfg;
    }

    /** 읽기 전용 트랜잭션에서 방·조립 입력·(시험이면) 메시지를 모은다. */
    private Prepared prepare(String mode, Long roomId, String slot, PromptLabConfig cfg, boolean opening, Long speakerId,
                             String testMessage) {
        boolean secret = PromptLabCatalog.SECRET.equals(slot) || PromptLabCatalog.SECRET_BOOST.equals(slot);
        boolean boost = PromptLabCatalog.BOOST.equals(slot) || PromptLabCatalog.SECRET_BOOST.equals(slot);
        PromptLabConfig apply = cfg == null ? PromptLabConfig.empty() : cfg;
        java.util.function.Supplier<Prepared> work = () -> {
            ChatRoom room = collector.loadRoom(roomId);
            String roomMode = PromptLabPreviewCollector.modeOf(room);
            if (roomMode == null)
                throw new BusinessException(ErrorCode.BAD_REQUEST, "극장 방은 실험실 범위 밖이다(항상 운영 코드 경로): " + roomId);
            if (!roomMode.equals(mode))
                throw new BusinessException(ErrorCode.BAD_REQUEST, "이 방은 " + roomMode + " 모드다(요청 " + mode + ")");
            // [1단계 수리 · 리뷰 중-3] 칸의 시크릿 여부 = 방의 시크릿 실효 상태(운영 턴과 같은 판정)여야 한다 — 시크릿 방 대화가
            // 일반 칸(Claude 직결·일반 칸 모델)으로 나가는 시험 경로를 닫는다. 미리보기도 같은 규칙(그 방이 실제로 쓰는 칸만).
            boolean roomSecret;
            try {
                roomSecret = collector.effectiveSecret(mode, room);
            } catch (RuntimeException e) {   // 캐릭터 없는 방 등 — 판정 못 하면 400(모르는 채로 칸을 허용하지 않는다)
                throw new BusinessException(ErrorCode.BAD_REQUEST, "이 방의 시크릿 실효 상태를 판정할 수 없다(" + e.getClass().getSimpleName() + ") — 실험실 미리보기·시험 불가: " + roomId);
            }
            if (roomSecret != secret)
                throw new BusinessException(ErrorCode.BAD_REQUEST, "이 방의 시크릿 실효 상태는 " + (roomSecret ? "켜짐" : "꺼짐")
                    + "이다 — " + (roomSecret ? "SECRET·SECRET_BOOST" : "NORMAL·BOOST") + " 칸만 쓸 수 있다(요청 칸 " + slot + ")");
            PromptLabPreviewCollector.Input in = collector.collect(mode, room, secret, opening, speakerId);
            LinkedHashMap<String, String> code = PromptLabPreviewCollector.join(mode, in.defaults());
            List<PromptFragment> lab;
            try {
                lab = PromptLabAssembler.apply(mode, in.defaults(), in.axes(), apply, in.vars());
            } catch (RuntimeException e) {
                throw new BusinessException(ErrorCode.BAD_REQUEST, "이 설정으로 조립하다 예외: " + e.getMessage());
            }
            LinkedHashMap<String, String> labGroups = PromptLabPreviewCollector.join(mode, lab);
            List<OpenAiMessage> msgs = testMessage == null ? null
                : collector.messages(in, labGroups, apply.m1CachePolicy(), testMessage);
            return new Prepared(mode, slot, secret, boost, cfg, in, code, labGroups, lab, collector.masker(room),
                roomSecret, msgs);
        };
        return readOnlyTx == null ? work.get() : readOnlyTx.execute(s -> work.get());
    }

    public PreviewResponse preview(PreviewRequest req, String username) {
        ModeDef def = requireMode(req.mode());
        if (PromptLabCatalog.THEATER_BATCH.equals(req.mode())) return previewTheater(def, req, username);
        if (req.sampleId() != null)
            throw new BusinessException(ErrorCode.BAD_REQUEST, "sampleId는 THEATER_BATCH 전용이다(자유·스토리는 roomId)");
        String slot = requireSlot(def, req.slot());
        PromptLabConfig cfg = validatedOrEmpty(req.mode(), req.config());
        if (req.roomId() == null) throw new BusinessException(ErrorCode.BAD_REQUEST, "roomId 필요");
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("kind", "preview");
        d.put("mode", req.mode());
        d.put("roomId", req.roomId());
        d.put("slot", slot);
        d.put("config", cfg == null ? "server_default" : PromptLabGate.configHash(req.mode(), cfg));
        auditAction(username, ACTION_ROOM_VIEW, "CHAT_ROOM", String.valueOf(req.roomId()),
            "프롬프트 실험실 미리보기 — 방 " + req.roomId() + " " + req.mode() + "/" + slot, d);

        Prepared p = prepare(req.mode(), req.roomId(), slot, cfg, Boolean.TRUE.equals(req.opening()), req.speakerId(), null);
        UnaryOperator<String> mask = p.mask();
        List<GroupText> groups = new ArrayList<>();
        for (Map.Entry<String, String> e : p.labGroups().entrySet()) {
            String text = e.getValue();
            groups.add(new GroupText(e.getKey(), mask.apply(text), text.length(),
                !Objects.equals(text, p.codeGroups().get(e.getKey()))));
        }
        Boolean identical = null;
        String firstDiff = null;
        boolean empty = cfg == null || PromptLabJson.write(cfg).equals(PromptLabJson.write(PromptLabConfig.empty()));
        if (empty) {
            identical = p.labGroups().equals(p.codeGroups());
            if (!identical) firstDiff = firstDiff(p.codeGroups(), p.labGroups());
        }
        PromptLabValidator.Result v = cfg == null ? null : PromptLabValidator.validate(req.mode(), cfg, runtime.codeDefaults(req.mode()), runtime.secretPolicy());
        List<String> notes = new ArrayList<>();
        notes.add("대화 기록 블록: 운영 턴은 최근 20건(Mongo chat_logs)을 system 그룹 사이에 넣는다 — 1단계 미리보기는 system 부분만 보여 준다");
        notes.add("RAG 장기 기억은 조회하지 않는다(외부 임베딩 호출) — 기억 블록의 기억 부분은 비어 있다");
        notes.add("닉네임·페르소나는 가렸다(정확 일치 치환 — 대화 기록 속 자유 텍스트는 가리지 못한다)");
        notes.add("칸의 시크릿 여부는 방의 시크릿 실효 상태(운영 턴과 같은 판정)와 같아야 한다 — roomSecretActive = 실효 상태");
        return new PreviewResponse(req.mode(), req.roomId(), slot, p.roomSecretActive(), List.copyOf(p.input().axes()), groups,
            blockStates(def, p.input(), p.cfg(), p.lab()), chainView(req.mode(), slot, p.secret(), p.boost(), cfg),
            identical, firstDiff, v == null ? List.of() : v.warnings(), notes);
    }

    static String firstDiff(Map<String, String> code, Map<String, String> lab) {
        for (String g : code.keySet()) {
            String a = code.get(g), b = lab.get(g);
            if (Objects.equals(a, b)) continue;
            if (a == null || b == null) return g + "@0";
            int n = Math.min(a.length(), b.length()), i = 0;
            while (i < n && a.charAt(i) == b.charAt(i)) i++;
            return g + "@" + i;
        }
        return null;
    }

    static List<BlockState> blockStates(ModeDef def, PromptLabPreviewCollector.Input in, PromptLabConfig cfg,
                                        List<PromptFragment> lab) {
        return blockStates(in.defaults(), in.axes(), cfg, lab);
    }

    static List<BlockState> blockStates(List<PromptFragment> defaults, Set<String> axes, PromptLabConfig cfg,
                                        List<PromptFragment> lab) {
        Set<String> placed = new HashSet<>();
        for (PromptFragment f : lab) if (f.present()) placed.add(f.id());
        List<BlockState> out = new ArrayList<>();
        PromptLabConfig c = cfg == null ? PromptLabConfig.empty() : cfg;
        for (PromptFragment f : defaults) {
            PromptLabConfig.BlockOverride ov = c.blocks().get(f.id());
            String state;
            if (ov != null && Boolean.FALSE.equals(ov.enabled())) state = "off";
            else if (ov != null && !PromptLabAssembler.conditionsHold(ov.conditions(), axes)) state = "out_condition";
            else if (!f.present() || !placed.contains(f.id())) state = "out_code";
            else state = "in";
            String group = ov != null && ov.group() != null ? ov.group() : f.group();
            out.add(new BlockState(f.id(), group, state, false, ov != null));
        }
        for (PromptLabConfig.AddedBlock a : c.added()) {
            String state = Boolean.FALSE.equals(a.enabled()) ? "off"
                : !PromptLabAssembler.conditionsHold(a.conditions(), axes) ? "out_condition"
                : placed.contains(a.id()) ? "in" : "out_code";
            out.add(new BlockState(a.id(), a.group(), state, true, true));
        }
        return out;
    }

    /** 칸 실효 체인(설정 null = 코드 기본값). labStages = 코드 기본값과 다른 단계. */
    ChainView chainView(String mode, String slot, boolean secret, boolean boost, PromptLabConfig cfg) {
        Map<String, EffectiveSlot> cd = runtime.codeDefaults(mode);
        if (cd == null) return new ChainView(slot, secret, boost, null, "코드값 미상", null, List.of());
        EffectiveSlot code = cd.get(slot);
        EffectiveSlot eff = cfg == null ? code : SlotResolver.resolve(mode, cfg.slots(), cd).get(slot);
        ClaudeCall call = codeDefaults.claudeCall(mode, slot, eff);
        ClaudeCall codeCall = codeDefaults.claudeCall(mode, slot, code);
        String note = secret ? "시크릿 칸 — Claude 단계 없음(코드 가드)" : call == null ? "이 칸에는 Claude 단계가 없다"
            : !claude.enabled() ? "CLAUDE_API_KEY 없음 — 운영 턴은 Claude를 건너뛴다" : null;
        Map<String, Object> cl = null;
        if (call != null && !secret) {
            cl = new LinkedHashMap<>();
            cl.put("model", call.model());
            cl.put("thinking", call.thinking());
            cl.put("effort", call.effort());
            cl.put("maxTokens", call.maxTokens());
        }
        List<String> labStages = new ArrayList<>();
        if (cl != null && !Objects.equals(call, codeCall)) labStages.add("claude");
        if (!Objects.equals(eff.openrouter(), code.openrouter())) labStages.add("openrouter");
        return new ChainView(slot, secret, boost, cl, note, openRouterView(eff.openrouter()), labStages);
    }

    // ━━━━━━━━━━ POST test ━━━━━━━━━━

    public TestResponse test(TestRequest req, String username) {
        ModeDef def = requireMode(req.mode());
        if (PromptLabCatalog.THEATER_BATCH.equals(req.mode())) return testTheater(def, req, username);
        if (req.sampleId() != null)
            throw new BusinessException(ErrorCode.BAD_REQUEST, "sampleId는 THEATER_BATCH 전용이다(자유·스토리는 roomId)");
        String slot = requireSlot(def, req.slot());
        if (req.roomId() == null) throw new BusinessException(ErrorCode.BAD_REQUEST, "roomId 필요");
        if (req.message() == null || req.message().isBlank())
            throw new BusinessException(ErrorCode.BAD_REQUEST, "message 필요(이번 턴 유저 메시지)");
        if (req.message().length() > MAX_MESSAGE)
            throw new BusinessException(ErrorCode.BAD_REQUEST, "message는 " + MAX_MESSAGE + "자까지");
        String stage = req.stage();
        if (stage != null && !PromptLabTester.STAGE_CLAUDE.equals(stage) && !PromptLabTester.STAGE_OPENROUTER.equals(stage))
            throw new BusinessException(ErrorCode.BAD_REQUEST, "stage는 claude | openrouter | 생략(칸 체인의 첫 단계)");
        PromptLabConfig cfg = validatedOrEmpty(req.mode(), req.config());
        if (rateLimiter.isRateLimited("prompt-lab-test", username, TEST_LIMIT_PER_MIN, 60))
            throw new RateLimitException("시험 호출은 관리자당 분당 " + TEST_LIMIT_PER_MIN + "회까지", 60);
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("kind", "test");
        d.put("mode", req.mode());
        d.put("roomId", req.roomId());
        d.put("slot", slot);
        d.put("stage", stage);
        d.put("config", cfg == null ? "server_default" : PromptLabGate.configHash(req.mode(), cfg));
        auditAction(username, ACTION_TEST, "CHAT_ROOM", String.valueOf(req.roomId()),
            "프롬프트 실험실 시험 호출 — 방 " + req.roomId() + " " + req.mode() + "/" + slot, d);

        // 수집은 DB 워커 스레드의 읽기 전용 트랜잭션에서 — 끝나면 커넥션이 풀로 돌아간다(엔티티가 아닌 메시지·가림 함수만 가져다 쓴다)
        Prepared p = db.call(() -> prepare(req.mode(), req.roomId(), slot, cfg, Boolean.TRUE.equals(req.opening()),
            req.speakerId(), req.message()));
        // ── 여기부터 트랜잭션 밖(LLM 호출 중 DB 연결을 잡지 않는다) ──
        Map<String, EffectiveSlot> cd = runtime.codeDefaults(req.mode());
        EffectiveSlot eff = cfg == null ? cd.get(slot) : SlotResolver.resolve(req.mode(), cfg.slots(), cd).get(slot);
        ClaudeCall call = codeDefaults.claudeCall(req.mode(), slot, eff);
        boolean secretSlot = def.secretSlots().contains(slot);
        String chosen = stage != null ? stage
            : call != null && !secretSlot && claude.enabled() ? PromptLabTester.STAGE_CLAUDE : PromptLabTester.STAGE_OPENROUTER;
        List<String> notes = new ArrayList<>();
        notes.add("폴백 없음 — 고른 단계 하나만 호출했다(서킷·쿨다운 미기록, 실행 기록 kind=TEST)");
        if (stage == null && call != null && !secretSlot && !claude.enabled())
            notes.add("CLAUDE_API_KEY 없음 — 칸의 첫 단계(Claude) 대신 OpenRouter를 호출했다");
        PromptLabTester.Result r = PromptLabTester.STAGE_CLAUDE.equals(chosen)
            ? tester.callClaude(req.mode(), slot, null, call, secretSlot, p.messages(), "admin_test", p.mask())
            : tester.callOpenRouter(req.mode(), slot, null, eff.openrouter(), p.messages(), "admin_test", p.mask());
        return new TestResponse(req.mode(), req.roomId(), slot, r.stage(), r.provider(), r.requestModel(), r.responseModel(),
            r.ok(), r.parsed(), r.text(), r.stopReason(), r.inputTokens(), r.outputTokens(), r.cachedTokens(), r.latencyMs(),
            r.ttftMs(), r.errorKind(), r.error(), p.messages() == null ? 0 : p.messages().size(), notes, r.liveParsed(),
            r.sceneCount());
    }

    // ━━━━━━━━━━ [3단계] 극장 배치 미리보기·시험 ━━━━━━━━━━

    /** 읽기 전용 트랜잭션에서 만든 극장 배치 미리보기·시험 재료 — 엔티티는 밖으로 내보내지 않는다(문자열·가림 함수만). */
    private record TheaterPrepared(LinkedHashMap<String, String> codeGroups, LinkedHashMap<String, String> labGroups,
                                   TheaterLabPrompt.Messages codeMessages, TheaterLabPrompt.Messages labMessages,
                                   List<BlockState> blocks, TheaterInfo info, SlotCodeDefaults.TheaterParams params,
                                   String codeModel, UnaryOperator<String> mask, String key) {}

    private void requireTheaterTarget(Long roomId, String sampleId) {
        if (theaterInputs == null) throw new BusinessException(ErrorCode.BAD_REQUEST, "극장 입력 수집기가 없다");
        if (roomId == null && (sampleId == null || sampleId.isBlank()))
            throw new BusinessException(ErrorCode.BAD_REQUEST, "roomId 또는 sampleId 필요(극장 방이 드물면 GET defaults의 samples)");
        if (roomId != null && sampleId != null)
            throw new BusinessException(ErrorCode.BAD_REQUEST, "roomId와 sampleId 중 하나만");
        if (sampleId != null && TheaterLabInputs.samples().stream().noneMatch(s -> s.id().equals(sampleId)))
            throw new BusinessException(ErrorCode.BAD_REQUEST, "모르는 sampleId: " + sampleId + " (허용: "
                + TheaterLabInputs.samples().stream().map(TheaterLabInputs.SampleInfo::id).toList() + ")");
    }

    /** 극장 열람 감사 — 실제 방은 CHAT_ROOM, 내장 표본은 PROMPT_LAB_SAMPLE. */
    private void auditTheater(String username, String action, String kind, Long roomId, String sampleId, String slot,
                              PromptLabConfig cfg, String stage) {
        String mode = PromptLabCatalog.THEATER_BATCH;
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("kind", kind);
        d.put("mode", mode);
        if (roomId != null) d.put("roomId", roomId);
        if (sampleId != null) d.put("sampleId", sampleId);
        d.put("slot", slot);
        if (stage != null) d.put("stage", stage);
        d.put("config", cfg == null ? "server_default" : PromptLabGate.configHash(mode, cfg));
        String what = roomId != null ? "방 " + roomId : "내장 표본 " + sampleId;
        auditAction(username, action, roomId != null ? "CHAT_ROOM" : "PROMPT_LAB_SAMPLE",
            roomId != null ? String.valueOf(roomId) : sampleId,
            "프롬프트 실험실 " + ("test".equals(kind) ? "시험 호출" : "미리보기") + " — " + what + " " + mode + "/" + slot, d);
    }

    private TheaterPrepared prepareTheater(Long roomId, String sampleId, Long speakerId, String slot, PromptLabConfig cfg) {
        String mode = PromptLabCatalog.THEATER_BATCH;
        boolean boost = PromptLabCatalog.BOOST.equals(slot);
        PromptLabConfig apply = cfg == null ? PromptLabConfig.empty() : cfg;
        java.util.function.Supplier<TheaterPrepared> work = () -> {
            TheaterLabInputs.Input in = roomId != null ? theaterInputs.room(roomId, speakerId) : theaterInputs.sample(sampleId);
            List<PromptFragment> defaults = theaterInputs.defaults(in);
            List<PromptFragment> lab;
            try {
                lab = theaterInputs.apply(in, apply);
            } catch (RuntimeException e) {
                throw new BusinessException(ErrorCode.BAD_REQUEST, "이 설정으로 조립하다 예외: " + e.getMessage());
            }
            TheaterLabPrompt.Messages labMsgs = TheaterLabPrompt.compose(lab);
            TheaterLabPrompt.Messages codeMsgs = theaterInputs.code(in);
            Map<String, EffectiveSlot> cd = runtime.codeDefaults(mode);
            EffectiveSlot eff = cfg == null ? cd.get(slot) : SlotResolver.resolve(mode, cfg.slots(), cd).get(slot);
            String codeModel = theaterInputs.codeModel(in, boost);
            SlotCodeDefaults.TheaterParams params = SlotCodeDefaults.theaterParams(eff, codeModel);
            UnaryOperator<String> mask = theaterInputs.masker(in);
            TheaterBatchGenerator.LabInput l = in.lab();
            var st = l.state();
            var ctx = l.ctx();
            TheaterInfo info = new TheaterInfo(in.sampleId(), in.synthetic() ? in.label() : null, in.roomId(),
                l.speaker().getName(), l.speaker().getSlug(), l.speakerDecision(),
                st.getCurrentAct() == null ? 0 : st.getCurrentAct().getNumber(), st.getCurrentChapter(), st.getCurrentBatchId(),
                st.getScenesInCurrentChapter(), st.getChapterTargetScenes(),
                ctx.allAffections() == null ? 0 : ctx.allAffections().size(), l.targetSize(), l.branchLevel(),
                l.directorCommandActive(), l.branchContextActive(),
                ctx.rollingSummary() != null && !ctx.rollingSummary().isBlank(),
                l.recentScenes() != null && !l.recentScenes().isBlank(), l.justBranched(), l.isLastChapter(),
                codeModel, params.model(), params.labModel(), params.maxTokens(), params.temperature(),
                labMsgs.system().length(), mask.apply(labMsgs.user()));
            return new TheaterPrepared(PromptLabPreviewCollector.join(mode, defaults), PromptLabPreviewCollector.join(mode, lab),
                codeMsgs, labMsgs, blockStates(defaults, Set.of(), cfg, lab), info, params, codeModel, mask, in.key());
        };
        return readOnlyTx == null ? work.get() : readOnlyTx.execute(s -> work.get());
    }

    private static ChainView theaterChain(String slot, TheaterPrepared p) {
        Map<String, Object> or = new LinkedHashMap<>();
        or.put("model", p.params().model());
        or.put("modelSource", p.params().labModel() ? "slot(characterModelOverride)" : "character(TheaterModelResolver)");
        or.put("characterModel", p.codeModel());
        or.put("temperature", p.params().temperature());
        or.put("maxTokens", p.params().maxTokens());
        or.put("jsonMode", SlotCodeDefaults.JSON_OBJECT);
        boolean differs = !Objects.equals(p.params().model(), p.codeModel())
            || p.params().maxTokens() != SlotCodeDefaults.THEATER_MAX_TOKENS
            || Double.compare(p.params().temperature(), SlotCodeDefaults.THEATER_TEMPERATURE) != 0;
        return new ChainView(slot, false, PromptLabCatalog.BOOST.equals(slot), null,
            "극장 배치는 OpenRouter completeJson 전용 — Claude 단계 없음", or, differs ? List.of("openrouter") : List.of());
    }

    private PreviewResponse previewTheater(ModeDef def, PreviewRequest req, String username) {
        String mode = req.mode();
        String slot = requireSlot(def, req.slot());
        PromptLabConfig cfg = validatedOrEmpty(mode, req.config());
        requireTheaterTarget(req.roomId(), req.sampleId());
        auditTheater(username, ACTION_ROOM_VIEW, "preview", req.roomId(), req.sampleId(), slot, cfg, null);

        TheaterPrepared p = prepareTheater(req.roomId(), req.sampleId(), req.speakerId(), slot, cfg);
        UnaryOperator<String> mask = p.mask();
        List<GroupText> groups = new ArrayList<>();
        for (Map.Entry<String, String> e : p.labGroups().entrySet()) {
            String text = e.getValue();
            groups.add(new GroupText(e.getKey(), mask.apply(text), text.length(),
                !Objects.equals(text, p.codeGroups().get(e.getKey()))));
        }
        Boolean identical = null;
        String firstDiff = null;
        boolean empty = cfg == null || PromptLabJson.write(cfg).equals(PromptLabJson.write(PromptLabConfig.empty()));
        if (empty) {
            identical = p.labMessages().equals(p.codeMessages());
            if (!identical) firstDiff = firstDiff(PromptLabGate.messagesMap(p.codeMessages()), PromptLabGate.messagesMap(p.labMessages()));
        }
        PromptLabValidator.Result v = cfg == null ? null : PromptLabValidator.validate(mode, cfg, runtime.codeDefaults(mode), runtime.secretPolicy());
        List<String> notes = new ArrayList<>();
        notes.add("system = S + \\n\\n + D + \\n\\n + O, user = U(th.trigger) — 운영 TheaterBatchGenerator와 같은 이음");
        notes.add("1회용 값(분기 컨텍스트·감독 명령·화자 hint)은 peek만 했다 — 실제 다음 배치는 그대로 쓴다. 읽기 전용(쓰기 0)");
        if (req.roomId() != null) {
            notes.add("화자 결정: " + p.info().speakerDecision() + " — seeded_random이면 시드 고정 결과다(실제 배치는 Act 1~3 다인 히로인에서 다를 수 있다)");
            notes.add("아바타 이름·페르소나·닉네임은 가렸다(정확 일치 치환)");
        } else {
            notes.add("내장 표본 — DB의 공식 시드 캐릭터·월드로 만든 가상 세션(저장하지 않는다)");
            if (req.speakerId() != null) notes.add("speakerId는 실제 방에서만 쓴다 — 내장 표본은 정해진 화자");
        }
        if (boostKeepsCodeModel(cfg)) notes.add(PromptLabValidator.BOOST_KEEPS_NOTE);
        notes.add(THEATER_APPLY_NOTE);
        return new PreviewResponse(mode, req.roomId(), slot, false, List.of(), groups, p.blocks(), theaterChain(slot, p),
            identical, firstDiff, v == null ? List.of() : v.warnings(), notes, req.sampleId(), p.info());
    }

    /** [리드 결정 중-1] NORMAL 칸 모델이 이기는데 BOOST는 코드 경로 모델(캐릭터/pro) 그대로인지 — 안내 한 줄용. */
    private boolean boostKeepsCodeModel(PromptLabConfig cfg) {
        if (cfg == null || cfg.slots().isEmpty()) return false;
        try {
            Map<String, EffectiveSlot> eff = SlotResolver.resolve(PromptLabCatalog.THEATER_BATCH, cfg.slots(),
                runtime.codeDefaults(PromptLabCatalog.THEATER_BATCH));
            return eff.get(PromptLabCatalog.NORMAL).labModelWins() && !eff.get(PromptLabCatalog.BOOST).labModelWins();
        } catch (RuntimeException e) {
            return false;
        }
    }

    private TestResponse testTheater(ModeDef def, TestRequest req, String username) {
        String mode = req.mode();
        String slot = requireSlot(def, req.slot());
        if (req.stage() != null && !PromptLabTester.STAGE_OPENROUTER.equals(req.stage()))
            throw new BusinessException(ErrorCode.BAD_REQUEST, "극장 배치 stage는 openrouter | 생략(Claude 단계 없음)");
        requireTheaterTarget(req.roomId(), req.sampleId());
        PromptLabConfig cfg = validatedOrEmpty(mode, req.config());
        if (rateLimiter.isRateLimited("prompt-lab-test", username, TEST_LIMIT_PER_MIN, 60))
            throw new RateLimitException("시험 호출은 관리자당 분당 " + TEST_LIMIT_PER_MIN + "회까지", 60);
        auditTheater(username, ACTION_TEST, "test", req.roomId(), req.sampleId(), slot, cfg, PromptLabTester.STAGE_OPENROUTER);

        // 수집은 DB 워커 스레드의 읽기 전용 트랜잭션에서 — 끝나면 커넥션이 풀로 돌아간다(문자열·가림 함수만 가져다 쓴다)
        TheaterPrepared p = db.call(() -> prepareTheater(req.roomId(), req.sampleId(), req.speakerId(), slot, cfg));
        // ── 여기부터 트랜잭션 밖 ──
        PromptLabTester.Result r = tester.callTheater(slot, null, p.params().model(), p.labMessages().system(),
            p.labMessages().user(), p.params().maxTokens(), p.params().temperature(), "admin_test", p.mask(), "test:" + p.key());
        List<String> notes = new ArrayList<>();
        notes.add("운영 배치와 같은 completeJson 1회(잘림이면 클라이언트 규칙대로 1회 재시도) — 코드 경로 폴백 없음, 실행 기록 kind=TEST");
        notes.add("통과 기준(게이트와 같다): HTTP 성공 + LlmSceneBatchOutput 파싱 + 씬 1개 이상(liveParsed·sceneCount)");
        if (req.message() != null && !req.message().isBlank())
            notes.add("message는 쓰지 않았다 — 극장 배치의 user 메시지는 th.trigger 블록이다");
        if (req.roomId() == null && req.speakerId() != null) notes.add("speakerId는 실제 방에서만 쓴다 — 내장 표본은 정해진 화자");
        if (boostKeepsCodeModel(cfg)) notes.add(PromptLabValidator.BOOST_KEEPS_NOTE);
        return new TestResponse(mode, req.roomId(), slot, r.stage(), r.provider(), r.requestModel(), r.responseModel(), r.ok(),
            r.parsed(), r.text(), r.stopReason(), r.inputTokens(), r.outputTokens(), r.cachedTokens(), r.latencyMs(), r.ttftMs(),
            r.errorKind(), r.error(), 2, notes, r.liveParsed(), r.sceneCount(), req.sampleId(), p.info());
    }

    // ━━━━━━━━━━ GET metrics / status ━━━━━━━━━━

    public MetricsResponse metrics(String mode, Integer versionNo) {
        requireMode(mode);
        int v = versionNo != null ? versionNo : versionService.liveVersionNo(mode);
        return new MetricsResponse(metrics.report(mode, v), status());
    }

    public StatusResponse status() {
        Map<String, Object> c = new LinkedHashMap<>();
        c.put("state", String.valueOf(circuit.getState()));
        c.put("consecutiveFailures", circuit.getConsecutiveFailures());
        c.put("summary", circuit.getStatusSummary());
        Map<String, Long> af = new LinkedHashMap<>();
        for (String m : PromptLabCatalog.modes()) af.put(m, assembler.failureCount(m));
        Map<String, Object> sh = null;
        if (shadow != null) {
            sh = new LinkedHashMap<>();
            for (String m : PromptLabCatalog.modes()) sh.put(m, shadowOf(m));
            sh.put("enabled", shadow.snapshot().get("enabled"));
        }
        return new StatusResponse(runtime.statuses(), c, claude.enabled(), claude.keyCooldownRemainingMs(),
            claude.cooldownStatuses(), recorder.stats(), af, chain.resolveFailureCount(), sh);
    }
}
