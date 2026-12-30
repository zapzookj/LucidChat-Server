package com.spring.aichat.service.llmroute;

import com.spring.aichat.config.ClaudeConsoleProperties;
import com.spring.aichat.domain.llmroute.LlmRouteVersion;
import com.spring.aichat.domain.llmroute.LlmRouteVersionRepository;
import com.spring.aichat.dto.openai.OpenAiChatRequest;
import com.spring.aichat.dto.openai.OpenAiMessage;
import com.spring.aichat.external.ClaudeChatStreamClient;
import com.spring.aichat.external.ClaudeChatStreamClient.ClaudeCall;
import com.spring.aichat.external.GoogleAiClient;
import com.spring.aichat.external.GoogleAiClient.GoogleCall;
import com.spring.aichat.external.OpenRouterStreamClient;
import com.spring.aichat.service.audit.AuditLogService;
import com.spring.aichat.service.llmroute.LlmRouteConfig.Step;
import com.spring.aichat.service.llmroute.LlmRouteValidator.Issue;
import com.spring.aichat.service.promptlab.PromptLabAdminService;
import com.spring.aichat.service.promptlab.PromptLabCatalog;
import com.spring.aichat.service.promptlab.PromptLabConfig.EffectiveSlot;
import com.spring.aichat.service.promptlab.PromptLabRuntime;
import com.spring.aichat.service.promptlab.SlotCodeDefaults;
import com.spring.aichat.service.promptlab.SlotResolver;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * [LLM 라우팅 · docs/74 §4·§5] 어드민 조회·검증·연결 시험·저장·되돌리기.
 *
 * <p>저장 순서: 발행자 확인 → 낙관적 잠금(baseVersion = 라이브) → 정적 검증 → <b>새로 들어온 (프로바이더, 모델)마다 실제 호출 1회</b>
 * → 버전 행 삽입 → 커밋 뒤 메모리 교체 → 감사. 연결 시험에서 설정 오류가 확실한 것(키·권한·없는 모델·잘못된 요청 = 4xx)은 저장을 막고,
 * 일시 장애(429·5xx·시간 초과·네트워크)는 경고만 달고 저장한다 — 장애 중에 폴백 순위를 바꾸는 저장을 막으면 안 된다.
 * 연결 시험은 운영 쿨다운·서킷을 읽지도 쓰지도 않는다.
 */
@Slf4j
@Service
public class LlmRouteAdminService {

    public record SaveRequest(Integer baseVersion, LlmRouteConfig config, String reason) {}
    public record RevertRequest(Long versionId, Integer baseVersion, String reason) {}
    public record PingRequest(String provider, String model, String thinking) {}

    /** 화면 자동완성용 추천 모델 — 고정 목록이 아니다(직접 입력 가능). 2026-12-15 AI Studio models.list·운영 설정 기준. */
    private static final Map<String, List<String>> SUGGESTED = Map.of(
        LlmRouteConfig.CLAUDE, List.of("claude-sonnet-5-5", "claude-haiku-5-5", "claude-opus-5-5"),
        LlmRouteConfig.GOOGLE, List.of("gemini-helium", "gemini-4-neon", "gemini-3-flash-preview", "gemini-3.1-pro-preview", "gemini-3.8-flash",
            "gemini-3.6-flash", "gemini-3.5-flash-lite"),
        LlmRouteConfig.OPENROUTER, List.of("google/gemini-3-flash-preview", "google/gemini-3.1-pro-preview",
            "google/gemini-3.8-flash"));

    private static final List<OpenAiMessage> PING_MESSAGES = List.of(
        OpenAiMessage.system("Connectivity check. Reply with the JSON object {\"scenes\":[]} and nothing else."),
        OpenAiMessage.user("ping"));

    private final LlmRouteRuntime runtime;
    private final LlmRouteVersionRepository repository;
    private final LlmRouteStats stats;
    private final ClaudeChatStreamClient claude;
    private final GoogleAiClient google;
    private final OpenRouterStreamClient openRouter;
    private final ClaudeConsoleProperties claudeProps;
    private final SlotCodeDefaults codeDefaults;
    private final PromptLabRuntime labRuntime;
    private final PromptLabAdminService labAdmin;
    private final AuditLogService audit;
    private final TransactionTemplate tx;

    public LlmRouteAdminService(LlmRouteRuntime runtime, LlmRouteVersionRepository repository, LlmRouteStats stats,
                                ClaudeChatStreamClient claude, GoogleAiClient google, OpenRouterStreamClient openRouter,
                                ClaudeConsoleProperties claudeProps, SlotCodeDefaults codeDefaults,
                                PromptLabRuntime labRuntime, PromptLabAdminService labAdmin, AuditLogService audit,
                                PlatformTransactionManager txm) {
        this.runtime = runtime;
        this.repository = repository;
        this.stats = stats;
        this.claude = claude;
        this.google = google;
        this.openRouter = openRouter;
        this.claudeProps = claudeProps;
        this.codeDefaults = codeDefaults;
        this.labRuntime = labRuntime;
        this.labAdmin = labAdmin;
        this.audit = audit;
        this.tx = new TransactionTemplate(txm);
    }

    // ━━━━━━━━━━ 조회 ━━━━━━━━━━

    public Map<String, Object> state(String username) {
        LlmRouteRuntime.State st = runtime.state();
        Map<String, LlmRouteStats.Row> rows = stats.snapshot();
        List<Map<String, Object>> points = new ArrayList<>();
        for (LlmRouteCatalog.Point p : LlmRouteCatalog.points()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("key", p.key());
            m.put("group", p.group());
            m.put("label", p.label());
            m.put("secret", p.secret());
            m.put("codePath", codePath(p));
            m.put("steps", st.stored().routes().getOrDefault(p.key(), List.of()));
            m.put("applied", st.routes().containsKey(p.key()));
            m.put("stats", rows.get(p.key()));
            points.add(m);
        }
        LlmRouteValidator.Availability av = runtime.availability();
        List<Map<String, Object>> providers = new ArrayList<>();
        for (String id : LlmRouteConfig.PROVIDERS) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", id);
            m.put("keyPresent", av.has(id));
            m.put("models", SUGGESTED.get(id));
            providers.add(m);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("enabled", runtime.isEnabled());
        out.put("versionNo", st.versionNo());
        out.put("savedBy", st.savedBy());
        out.put("savedAt", st.savedAt());
        out.put("reason", st.reason());
        out.put("degradedReason", st.degradedReason());
        out.put("dropped", st.dropped());
        out.put("publisher", labAdmin.isPublisher(username));
        out.put("providers", providers);
        out.put("thinkingLevels", List.of("minimal", "low", "medium", "high", "xhigh"));
        out.put("points", points);
        out.put("statsSince", stats.startedAt());
        out.put("googleCooldowns", google.cooldownStatus());
        return out;
    }

    /** 설정이 비었을 때 이 호출 지점이 타는 경로 — 프롬프트 실험실 라이브 칸 설정까지 반영한 실효값. */
    private List<Map<String, Object>> codePath(LlmRouteCatalog.Point p) {
        List<Map<String, Object>> out = new ArrayList<>();
        Step first = runtime.defaultFirst(p.secret(), PromptLabCatalog.BOOST.equals(p.slot()));
        if (first != null) out.add(Map.of("provider", first.provider(), "model", first.model()));
        try {
            Map<String, EffectiveSlot> d = codeDefaults.forMode(p.mode());
            EffectiveSlot eff = d.get(p.slot());
            PromptLabRuntime.LiveSnapshot live = labRuntime.snapshot(p.mode());
            if (live != null && live.config() != null && !live.config().slots().isEmpty())
                eff = SlotResolver.resolve(p.mode(), live.config().slots(), d).get(p.slot());
            ClaudeCall call = p.secret() ? null : codeDefaults.claudeCall(p.mode(), p.slot(), eff);
            if (call != null && claude.enabled()) out.add(Map.of("provider", LlmRouteConfig.CLAUDE, "model", call.model()));
            out.add(Map.of("provider", LlmRouteConfig.OPENROUTER, "model", String.valueOf(eff.openrouter().model())));
        } catch (RuntimeException e) {
            log.debug("🧭 [LLM-ROUTE] 코드 경로 표시 실패 {}: {}", p.key(), e.toString());
        }
        return out;
    }

    public List<Map<String, Object>> versions() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (LlmRouteVersion v : repository.findTop50ByOrderByVersionNoDesc()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", v.getId());
            m.put("versionNo", v.getVersionNo());
            m.put("kind", v.getKind());
            m.put("changedPoints", v.getChangedPoints());
            m.put("savedBy", v.getSavedBy());
            m.put("reason", v.getReason());
            m.put("createdAt", v.getCreatedAt());
            try {
                m.put("config", LlmRouteRuntime.JSON.readValue(v.getConfigJson(), LlmRouteConfig.class));
            } catch (Exception e) {
                m.put("config", null);
            }
            out.add(m);
        }
        return out;
    }

    public Map<String, Object> validate(LlmRouteConfig cfg) {
        List<Issue> issues = LlmRouteValidator.validate(cfg == null ? LlmRouteConfig.empty() : cfg,
            runtime.availability(), runtime.secretPolicy());
        return Map.of("ok", issues.isEmpty(), "issues", issues);
    }

    // ━━━━━━━━━━ 연결 시험 ━━━━━━━━━━

    /** @return ok(응답 받음) · blocking(설정 오류가 확실 — 저장 차단 사유) · reason · latencyMs · model */
    public Map<String, Object> ping(PingRequest req, String username) {
        Step s = new Step(req.provider(), req.model(), req.thinking());
        // 유료 실제 호출이다 — 발행자만, 그리고 저장과 같은 정적 검증(모델 이름 꼴·사고 수준·키)을 통과한 것만 보낸다
        if (!labAdmin.isPublisher(username)) return pingRefused(s, "권한 없음(PROMPT_LAB_PUBLISHERS)");
        List<Issue> issues = LlmRouteValidator.validate(
            new LlmRouteConfig(Map.of(LlmRouteCatalog.points().get(0).key(), List.of(s))), runtime.availability(), runtime.secretPolicy());
        if (!issues.isEmpty()) return pingRefused(s, issues.get(0).message());
        Map<String, Object> r = pingStep(s);
        log.info("🧭 [LLM-ROUTE] ping by {} | {} {} → {}", username, s.provider(), s.model(), r);
        return r;
    }

    private static Map<String, Object> pingRefused(Step s, String why) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("provider", s.provider());
        m.put("model", s.model());
        m.put("thinking", s.thinking());   // 화면이 (프로바이더, 모델, 사고 수준)으로 결과를 칸에 붙인다
        m.put("ok", false);
        m.put("blocking", true);
        m.put("reason", why);
        m.put("latencyMs", 0);
        return m;
    }

    Map<String, Object> pingStep(Step s) {
        long start = System.currentTimeMillis();
        boolean ok = false, blocking = false;
        String reason = null;
        try {
            switch (String.valueOf(s.provider())) {
                case LlmRouteConfig.CLAUDE -> {
                    ClaudeChatStreamClient.TestResult t = claude.testStream(
                        new ClaudeCall(s.model(), null, claudeProps.effort(), 256), PING_MESSAGES, 30_000);
                    ok = t.completed();
                    reason = ok ? null : t.failureReason() + (t.error() == null ? "" : " — " + t.error());
                    blocking = !ok && Set.of(ClaudeChatStreamClient.FAIL_AUTH, ClaudeChatStreamClient.FAIL_CREDIT,
                        ClaudeChatStreamClient.FAIL_4XX, "disabled").contains(String.valueOf(t.failureReason()));
                }
                case LlmRouteConfig.GOOGLE -> {
                    GoogleAiClient.Attempt a = google.tryStream(new GoogleCall(s.model(), s.thinking(), 256, true),
                        PING_MESSAGES, null, null, false, false);
                    // 응답을 받았으면(잘림·빈 응답 포함) 연결은 된 것이다 — 채팅 계약 판정은 실제 턴에서 한다
                    ok = a.succeeded() || (a.httpStatus() != null && a.httpStatus() == 200);
                    reason = ok ? null : a.failureReason();
                    blocking = !ok && Set.of(GoogleAiClient.FAIL_AUTH, GoogleAiClient.FAIL_4XX, GoogleAiClient.FAIL_SKIPPED)
                        .contains(String.valueOf(a.failureReason()));
                }
                case LlmRouteConfig.OPENROUTER -> {
                    try {
                        // 런타임과 같은 고정: Google 모델은 서킷 라우팅(AI Studio 고정)으로 나간다 — 시험도 같은 경로여야 한다
                        Map<String, Object> pin = s.model().toLowerCase(java.util.Locale.ROOT).startsWith("google/")
                            ? com.spring.aichat.external.LlmCircuitBreaker.providerRouting(
                                com.spring.aichat.external.LlmCircuitBreaker.PROVIDER_AI_STUDIO) : null;
                        openRouter.streamCompletion(new OpenAiChatRequest(s.model(), PING_MESSAGES, null, true, null, null,
                            pin, OpenRouterStreamClient.NO_RESPONSE_FORMAT, 256), null, null, 0);
                        ok = true;
                    } catch (OpenRouterStreamClient.HttpStatusException h) {
                        reason = "HTTP " + h.statusCode();
                        blocking = h.statusCode() >= 400 && h.statusCode() < 500 && h.statusCode() != 408 && h.statusCode() != 429;
                    }
                }
                default -> {
                    reason = "모르는 프로바이더";
                    blocking = true;
                }
            }
        } catch (Exception e) {
            reason = e.getClass().getSimpleName() + ": " + e.getMessage();
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("provider", s.provider());
        m.put("model", s.model());
        m.put("thinking", s.thinking());   // 화면이 (프로바이더, 모델, 사고 수준)으로 결과를 칸에 붙인다
        m.put("ok", ok);
        m.put("blocking", blocking);
        m.put("reason", reason);
        m.put("latencyMs", System.currentTimeMillis() - start);
        return m;
    }

    // ━━━━━━━━━━ 저장·되돌리기 ━━━━━━━━━━

    public ResponseEntity<Map<String, Object>> save(SaveRequest req, String username) {
        LlmRouteConfig cfg = req.config() == null ? LlmRouteConfig.empty() : req.config();
        return store(cfg, req.baseVersion(), req.reason(), username, LlmRouteVersion.KIND_SAVE, true);
    }

    public ResponseEntity<Map<String, Object>> revert(RevertRequest req, String username) {
        LlmRouteConfig cfg;
        String kind;
        if (req.versionId() == null || req.versionId() == 0) {
            cfg = LlmRouteConfig.empty();
            kind = LlmRouteVersion.KIND_CLEAR;
        } else {
            LlmRouteVersion v = repository.findById(req.versionId()).orElse(null);
            if (v == null) return error(404, "NOT_FOUND", "그 버전이 없습니다", List.of());
            try {
                cfg = LlmRouteRuntime.JSON.readValue(v.getConfigJson(), LlmRouteConfig.class);
            } catch (Exception e) {
                return error(400, "INVALID_CONFIG", "그 버전 설정을 읽을 수 없습니다", List.of());
            }
            kind = LlmRouteVersion.KIND_REVERT;
        }
        // 되돌리기는 연결 시험을 하지 않는다 — 장애 중 탈출 경로가 외부 호출에 막히면 안 된다(정적 검증은 한다)
        return store(cfg, req.baseVersion(), req.reason(), username, kind, false);
    }

    private ResponseEntity<Map<String, Object>> store(LlmRouteConfig cfg, Integer baseVersion, String reason, String username,
                                                      String kind, boolean pingNew) {
        if (!labAdmin.isPublisher(username))
            return error(403, "NOT_PUBLISHER", "라우팅을 바꿀 권한이 없습니다(PROMPT_LAB_PUBLISHERS)", List.of());
        if (!runtime.isEnabled())
            return error(400, "ROUTING_DISABLED", "LLM_ROUTING_ENABLED=false — 저장해도 적용되지 않아 막았습니다", List.of());
        if (reason == null || reason.isBlank()) return error(400, "REASON_REQUIRED", "사유를 적어 주세요", List.of());
        // 기동 때 DB 로드가 실패했던 경우(강등) 메모리 버전이 DB보다 낮아 저장이 계속 409가 된다 — 저장 전에 한 번 다시 읽는다
        if (runtime.state().degradedReason() != null) runtime.reload();
        LlmRouteRuntime.State cur = runtime.state();
        if (baseVersion == null || baseVersion != cur.versionNo())
            return error(409, "VERSION_CONFLICT", "그사이 v" + cur.versionNo() + "이 저장됐습니다 — 새로 고친 뒤 다시 하세요", List.of());
        List<Issue> issues = LlmRouteValidator.validate(cfg, runtime.availability(), runtime.secretPolicy());
        if (!issues.isEmpty()) return error(400, "INVALID_CONFIG", "고쳐야 할 항목이 있습니다", issues);

        Set<String> changed = new LinkedHashSet<>();
        for (LlmRouteCatalog.Point p : LlmRouteCatalog.points())
            if (!Objects.equals(cfg.routes().get(p.key()), cur.stored().routes().get(p.key()))) changed.add(p.key());
        if (changed.isEmpty() && !LlmRouteVersion.KIND_CLEAR.equals(kind))
            return error(400, "NO_CHANGE", "바뀐 것이 없습니다", List.of());

        List<Map<String, Object>> pings = new ArrayList<>();
        if (pingNew) {
            Set<String> known = new LinkedHashSet<>();
            cur.stored().routes().values().forEach(l -> l.forEach(s -> known.add(pair(s))));
            Set<String> tested = new LinkedHashSet<>();
            List<Issue> blocked = new ArrayList<>();
            for (String key : changed) {
                List<Step> steps = cfg.routes().getOrDefault(key, List.of());
                for (int i = 0; i < steps.size(); i++) {
                    Step s = steps.get(i);
                    if (known.contains(pair(s)) || !tested.add(pair(s))) continue;
                    Map<String, Object> r = pingStep(s);
                    pings.add(r);
                    if (Boolean.TRUE.equals(r.get("blocking")))
                        blocked.add(new Issue(key, i + 1, "PING_FAILED", (i + 1) + "순위 " + s.provider() + " " + s.model()
                            + ": 연결 시험 실패(" + r.get("reason") + ")"));
                }
            }
            if (!blocked.isEmpty()) {
                Map<String, Object> body = errorBody("PING_FAILED", "연결 시험에서 설정 오류가 확인돼 저장하지 않았습니다", blocked);
                body.put("pings", pings);
                return ResponseEntity.status(400).body(body);
            }
        }

        String json;
        try {
            json = LlmRouteRuntime.JSON.writeValueAsString(cfg);
        } catch (Exception e) {
            return error(400, "INVALID_CONFIG", "설정을 저장 형식으로 바꾸지 못했습니다", List.of());
        }
        String changedCsv = String.join(",", changed);
        LlmRouteVersion saved;
        try {
            saved = tx.execute(s -> {
                int next = repository.findTopByOrderByVersionNoDesc().map(LlmRouteVersion::getVersionNo).orElse(0) + 1;
                if (next != cur.versionNo() + 1) throw new DataIntegrityViolationException("stale base");
                LlmRouteVersion v = repository.saveAndFlush(LlmRouteVersion.of(next, kind, json,
                    changedCsv.length() > 500 ? changedCsv.substring(0, 500) : changedCsv, username, reason.trim()));
                audit.record(null, username, "LLM_ROUTE_" + kind, "LLM_ROUTE", String.valueOf(next),
                    clip("v" + next + " [" + changedCsv + "] " + reason.trim(), 500), json);
                runtime.publish(v);
                return v;
            });
        } catch (DataIntegrityViolationException e) {
            runtime.reload();
            return error(409, "VERSION_CONFLICT", "그사이 다른 저장이 있었습니다 — 새로 고친 뒤 다시 하세요", List.of());
        }
        google.resetCooldowns();   // 예전 설정이 쌓은 차단이 새 설정을 막지 않게
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("versionNo", saved.getVersionNo());
        out.put("changedPoints", changed);
        out.put("pings", pings);
        return ResponseEntity.ok(out);
    }

    /** 연결 시험 단위 — 사고 수준이 바뀌어도 다시 시험한다(모델마다 받는 수준이 다르다). */
    private static String pair(Step s) {
        return s.provider() + "|" + s.model() + "|" + s.thinking();
    }

    private static Map<String, Object> errorBody(String code, String message, List<Issue> issues) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("code", code);
        m.put("message", message);
        m.put("issues", issues);
        return m;
    }

    private static ResponseEntity<Map<String, Object>> error(int status, String code, String message, List<Issue> issues) {
        return ResponseEntity.status(status).body(errorBody(code, message, issues));
    }

    private static String clip(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max);
    }
}
