package com.spring.aichat.service.helper;

import com.anthropic.models.messages.CacheControlEphemeral;
import com.anthropic.models.messages.ContentBlock;
import com.anthropic.models.messages.ContentBlockParam;
import com.anthropic.models.messages.Message;
import com.anthropic.models.messages.MessageCreateParams;
import com.anthropic.models.messages.OutputConfig;
import com.anthropic.models.messages.StopReason;
import com.anthropic.models.messages.TextBlockParam;
import com.anthropic.models.messages.ThinkingConfigAdaptive;
import com.anthropic.models.messages.ThinkingConfigDisabled;
import com.anthropic.models.messages.Tool;
import com.anthropic.models.messages.ToolChoiceAuto;
import com.anthropic.models.messages.ToolChoiceNone;
import com.anthropic.models.messages.ToolChoiceTool;
import com.anthropic.models.messages.ToolResultBlockParam;
import com.anthropic.models.messages.ToolUseBlock;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.spring.aichat.config.HelperProperties;
import com.spring.aichat.domain.chat.helper.HelperMessageDocument;
import com.spring.aichat.domain.chat.helper.HelperMessageRepository;
import com.spring.aichat.domain.user.User;
import com.spring.aichat.domain.user.UserRepository;
import com.spring.aichat.security.PromptInjectionGuard;
import com.spring.aichat.service.moderation.ModerationEventService;
import com.spring.aichat.service.payment.SecretModeService;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/**
 * 로비 도우미 대화 — 도구 루프 + SSE(docs/69 §3-3 계약) + 저장.
 *
 * <p>스레드: 컨트롤러는 Redis 레이트리밋만 보고 즉시 반환, 턴 전체는 전용 워커 풀에서 돈다. 요청 스레드는 JPA를 만지지 않는다
 * (OSIV가 켜져 있어 요청 스레드에서 JPA를 쓰면 LLM 대기 내내 커넥션을 쥔다 — 메모리 osiv 함정).
 *
 * <p>순서: 접근 확인 → 동시 스트림 잠금 → 횟수 선차감(Redis 장애면 정지) → 정책 분류 → 도구 루프(최대 N라운드) →
 * 리다이렉트 칩·정책 handoff 보강 → 저장 → done. 모델 호출 실패면 횟수 환원 + 정적 응답.
 */
@Slf4j
@Service
public class HelperChatService {

    public static final String INTENT_ADULT_REDIRECT = "ADULT_REDIRECT";
    /** §4-7 리다이렉트 칩 문구 — 서버 고정 */
    public static final String REDIRECT_CHIP_TEXT = "이런 이야기 잘 받아 줄 캐릭터";
    /** 이 시간이 지나면 새 LLM 호출을 시작하지 않는다(진행 중 호출 최악 = 30s × 재시도 1회 = 60s). */
    static final long TURN_DEADLINE_MS = 90_000L;
    /** SSE 타임아웃 — 마감 + 호출 1회 최악(150s)보다 길게. 잠금 TTL(240s)은 이보다 길다. */
    public static final long SSE_TIMEOUT_MS = 180_000L;
    /** 블록 없이 끝난 응답에 붙이는 중립 칩(서버 고정) */
    static final List<String> DEFAULT_CHIPS = List.of("취향에 맞는 캐릭터 찾아줘", "이용 방법 알려줘");

    static final String STATIC_UNAVAILABLE = "앗, 지금 잠깐 자리를 비웠어요. 조금 뒤에 다시 불러 주세요!";
    static final String STATIC_QUOTA = "오늘 제 창구는 여기까지예요. 내일 0시에 다시 이야기해요!";
    static final String STATIC_GLOBAL_CAP = "오늘은 손님이 너무 많아서 창구를 잠시 닫았어요. 내일 다시 찾아 주세요!";

    private final HelperProperties props;
    private final HelperLlmClient llm;
    private final HelperToolExecutor tools;
    private final HelperGuideRegistry guides;
    private final HelperQuotaService quota;
    private final HelperStatsService stats;
    private final HelperPolicyRouter policy;
    private final HelperOutputFilter outputFilter;
    private final HelperMessageRepository repo;
    private final UserRepository userRepository;
    private final SecretModeService secretModeService;
    private final PromptInjectionGuard injectionGuard;
    private final ModerationEventService moderationEventService;
    private final ObjectMapper om;
    private final TransactionTemplate readTx;
    private final ThreadPoolExecutor workers;

    private volatile List<Tool> toolDefs;
    private volatile String systemText;

    public HelperChatService(HelperProperties props, HelperLlmClient llm, HelperToolExecutor tools, HelperGuideRegistry guides,
                             HelperQuotaService quota, HelperStatsService stats, HelperPolicyRouter policy,
                             HelperOutputFilter outputFilter, HelperMessageRepository repo, UserRepository userRepository,
                             SecretModeService secretModeService, PromptInjectionGuard injectionGuard,
                             ModerationEventService moderationEventService, ObjectMapper om,
                             PlatformTransactionManager txManager) {
        this.props = props;
        this.llm = llm;
        this.tools = tools;
        this.guides = guides;
        this.quota = quota;
        this.stats = stats;
        this.policy = policy;
        this.outputFilter = outputFilter;
        this.repo = repo;
        this.userRepository = userRepository;
        this.secretModeService = secretModeService;
        this.injectionGuard = injectionGuard;
        this.moderationEventService = moderationEventService;
        this.om = om;
        this.readTx = new TransactionTemplate(txManager);
        this.readTx.setReadOnly(true);
        AtomicInteger seq = new AtomicInteger();
        // core=max=16: ThreadPoolExecutor는 큐가 가득 차야 core를 넘겨 스레드를 늘린다 — core 4였으면 큐 64가 찰 때까지
        // 동시 4턴에 묶였다(리뷰 지적). 큐는 짧게(16) — 오래 기다리면 SSE가 먼저 끊긴다.
        ThreadPoolExecutor pool = new ThreadPoolExecutor(16, 16, 60, TimeUnit.SECONDS, new ArrayBlockingQueue<>(16), r -> {
            Thread t = new Thread(r, "helper-turn-" + seq.incrementAndGet());
            t.setDaemon(true);
            return t;
        });
        pool.allowCoreThreadTimeOut(true);
        this.workers = pool;
    }

    @PreDestroy
    void shutdown() {
        workers.shutdownNow();
    }

    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
    //  접근 판정
    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━

    /** 유저 컨텍스트(읽기 트랜잭션 안에서 만든 값만 — 엔티티를 밖으로 들고 나가지 않는다). */
    record UserCtx(Long id, String username, String nickname, boolean admin) {}

    UserCtx loadUser(String username) {
        return readTx.execute(st -> {
            User u = userRepository.findByUsername(username).orElseThrow();
            return new UserCtx(u.getId(), u.getUsername(), injectionGuard.sanitizeNickname(u.getNickname()),
                u.getRoles() != null && u.getRoles().contains("ROLE_ADMIN"));
        });
    }

    /** null = 사용 가능, 아니면 사유 코드. */
    String denyReason(UserCtx u) {
        if (!props.enabled()) return "DISABLED";
        if (!llm.available()) return "DISABLED";
        if (props.adminOnly() && !u.admin()) return "NOT_ALLOWED";
        return null;
    }

    /**
     * §4-7 게이트 — {@code User.isAdult} + 페르소나 19+ (canAccessSecretMode의 하드 게이트 두 개), 그리고 시크릿에 실제로 닿을 수
     * 있을 때(이미 접근 가능하거나 시크릿 상품 판매가 켜져 있음). <b>결과는 모델에 넘기지 않는다</b>(§4-5 1).
     */
    boolean adultRedirectGate(Long userId) {
        Boolean ok = readTx.execute(st -> {
            User u = userRepository.findById(userId).orElseThrow();
            return adultRedirectEligible(u, secretModeService);
        });
        return Boolean.TRUE.equals(ok);
    }

    /** §4-7 게이트 본체 — 성인 인증 AND 페르소나 성인 AND (시크릿 진입 가능 OR 시크릿 상품 판매 중). */
    static boolean adultRedirectEligible(User u, SecretModeService secretModeService) {
        if (!Boolean.TRUE.equals(u.getIsAdult())) return false;
        if (!secretModeService.isPersonaAdult(u.getId())) return false;
        return secretModeService.canAccessSecretMode(u) || secretModeService.isSecretProductsEnabled();
    }

    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
    //  세션
    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━

    public Map<String, Object> getSession(String username) {
        UserCtx u = loadUser(username);
        Map<String, Object> out = new LinkedHashMap<>();
        String deny = denyReason(u);
        out.put("available", deny == null);
        out.put("reason", deny);
        out.put("character", Map.of("name", HelperPrompt.CHARACTER_NAME, "role", "로비 안내원"));
        if (deny != null) return out;
        try {
            HelperQuotaService.QuotaView q = quota.view(u.id());
            out.put("quota", Map.of("used", q.used(), "limit", q.limit(), "resetAt", q.resetAt()));
        } catch (HelperUnavailableException e) {
            out.put("available", false);
            out.put("reason", "UNAVAILABLE");
            return out;
        }
        String sid = currentSessionId(u.id());
        out.put("sessionId", sid);
        out.put("messages", sid == null ? List.of() : restore(u.id(), sid, 30));
        return out;
    }

    public Map<String, Object> resetSession(String username) {
        UserCtx u = loadUser(username);
        if (denyReason(u) == null) {
            repo.save(HelperMessageDocument.builder().userId(u.id()).sessionId(UUID.randomUUID().toString())
                .role(HelperMessageDocument.ROLE_MARKER).status(HelperMessageDocument.STATUS_OK).createdAt(Instant.now()).build());
        }
        return getSession(username);
    }

    String currentSessionId(Long userId) {
        return repo.findFirstByUserIdOrderByCreatedAtDesc(userId).map(HelperMessageDocument::getSessionId).orElse(null);
    }

    List<HelperMessageDocument> sessionDocs(Long userId, String sid) {
        List<HelperMessageDocument> docs = new ArrayList<>(repo.findTop60ByUserIdAndSessionIdOrderByCreatedAtDesc(userId, sid));
        Collections.reverse(docs);
        docs.removeIf(d -> HelperMessageDocument.ROLE_MARKER.equals(d.getRole()));
        return docs;
    }

    private List<Map<String, Object>> restore(Long userId, String sid, int max) {
        List<HelperMessageDocument> docs = sessionDocs(userId, sid);
        if (docs.size() > max) docs = docs.subList(docs.size() - max, docs.size());
        List<Map<String, Object>> out = new ArrayList<>();
        for (HelperMessageDocument d : docs) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", d.getId());
            m.put("role", HelperMessageDocument.ROLE_USER.equals(d.getRole()) ? "user" : "assistant");
            m.put("text", d.getText());
            m.put("blocks", d.getBlocks() == null ? List.of() : d.getBlocks());
            m.put("emotion", d.getEmotion());
            m.put("status", d.getStatus());
            m.put("createdAt", d.getCreatedAt() == null ? null : d.getCreatedAt().toString());
            out.add(m);
        }
        return out;
    }

    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
    //  메시지 (SSE)
    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━

    /** 요청 스레드에서 호출 — 워커에 넘기기만 한다(JPA 없음). */
    public void stream(String username, String message, String intent, String context, SseEmitter emitter) {
        Sse sse = new Sse(emitter, om);
        try {
            workers.execute(() -> {
                try {
                    runTurn(username, message, intent, context, sse);
                } catch (Exception e) {
                    log.error("🧭 [HELPER] 턴 처리 중 예기치 못한 오류 | user={}", username, e);
                    sse.error("HELPER_UNAVAILABLE");
                } finally {
                    sse.complete();
                }
            });
        } catch (RejectedExecutionException e) {
            log.warn("🧭 [HELPER] 워커 포화 — 거절 | user={}", username);
            stats.incr(HelperStatsService.MSG_UNAVAILABLE);
            sse.error("HELPER_UNAVAILABLE");
            sse.complete();
        }
    }

    void runTurn(String username, String rawMessage, String requestedIntent, String context, Sse sse) {
        UserCtx u = loadUser(username);
        String deny = denyReason(u);
        if (deny != null) {
            sse.error(deny);
            return;
        }
        String message = rawMessage == null ? "" : rawMessage.strip();
        if (message.isEmpty() || message.length() > props.maxInputChars()) {
            sse.error("INVALID_INPUT");
            return;
        }
        String ctx = "STUDIO".equals(context) ? "STUDIO" : "LOBBY";   // 1차는 LOBBY 고정(§3-6 확장 지점)

        String lock;
        try {
            lock = quota.tryLock(u.id());
        } catch (HelperUnavailableException e) {
            stats.incr(HelperStatsService.MSG_UNAVAILABLE);
            staticUnavailable(sse);
            return;
        }
        if (lock == null) {
            sse.error("BUSY");
            return;
        }

        HelperQuotaService.Consume consumed = null;
        HelperTurn turn = null;
        try {
            String sid = currentSessionId(u.id());
            if (sid == null) sid = UUID.randomUUID().toString();
            List<HelperMessageDocument> history = sessionDocs(u.id(), sid);

            // §4-7: ADULT_REDIRECT는 직전 응답에 칩을 실제로 붙였고, 지금도 게이트가 참일 때만 인정한다.
            boolean adultRedirect = false;
            if (INTENT_ADULT_REDIRECT.equals(requestedIntent)) {
                HelperMessageDocument lastAssistant = history.stream()
                    .filter(d -> HelperMessageDocument.ROLE_ASSISTANT.equals(d.getRole()))
                    .reduce((a, b) -> b).orElse(null);
                adultRedirect = lastAssistant != null && lastAssistant.isRedirectOffered() && adultRedirectGate(u.id());
                if (!adultRedirect) log.info("🧭 [HELPER] ADULT_REDIRECT 요청 무시(칩 미제공 또는 게이트 거짓) | userId={}", u.id());
            }

            // 큐에서 기다리는 사이 클라이언트가 떠났으면 차감하지 않는다(리뷰 1a).
            if (sse.gone()) {
                log.info("🧭 [HELPER] 차감 전 클라이언트 이탈 — 턴 생략 | userId={}", u.id());
                return;
            }
            try {
                consumed = quota.consume(u.id());
            } catch (HelperUnavailableException e) {
                stats.incr(HelperStatsService.MSG_UNAVAILABLE);
                staticUnavailable(sse);
                return;
            }
            if (consumed.outcome() == HelperQuotaService.ConsumeOutcome.USER_LIMIT) {
                consumed = null;
                stats.incr(HelperStatsService.QUOTA_HIT);
                staticQuota(sse, u.id());
                return;
            }
            if (consumed.outcome() == HelperQuotaService.ConsumeOutcome.GLOBAL_CAP) {
                consumed = null;   // Lua가 이미 되돌렸다
                stats.incr(HelperStatsService.GLOBAL_CAP_HIT);
                sse.emotion(HelperEmotion.TROUBLED);
                sse.text(STATIC_GLOBAL_CAP);
                sse.error("HELPER_UNAVAILABLE");
                return;
            }
            HelperQuotaService.QuotaView qv = quota.viewAfter(consumed);
            sse.event("quota", Map.of("used", qv.used(), "limit", qv.limit(), "resetAt", qv.resetAt()));
            stats.markUser(u.id());

            // 리다이렉트 턴은 본문을 서버 칩 문구로 덮는다 — 칩 대신 자유 텍스트를 실어 정책 분류를 우회하지 못하게(리뷰 5).
            if (adultRedirect) message = REDIRECT_CHIP_TEXT;
            String policyCategory = adultRedirect ? null : policy.classify(message);
            if (policyCategory != null) stats.incr(HelperStatsService.POLICY_ROUTE);
            if (adultRedirect) stats.incr(HelperStatsService.REDIRECT_TAKEN);
            var inj = injectionGuard.checkChatMessage(message, username);
            if (inj.detected()) {
                moderationEventService.recordInjection(u.id(), username, null, "HELPER_INPUT", inj.severity().name(),
                    inj.matchedPattern(), message);
            }

            repo.save(HelperMessageDocument.builder().userId(u.id()).sessionId(sid).role(HelperMessageDocument.ROLE_USER)
                .status(HelperMessageDocument.STATUS_OK).text(message).intent(adultRedirect ? INTENT_ADULT_REDIRECT : null)
                .policyCategory(policyCategory).createdAt(Instant.now()).build());

            turn = new HelperTurn(u.id(), username, u.nickname(), sid, policyCategory, adultRedirect);
            int quotaLeft = Math.max(0, qv.limit() - qv.used());
            loop(turn, history, message, quotaLeft, qv.limit(), ctx, sse);
            if (turn.calls == 0 && sse.gone()) {
                // 모델을 한 번도 부르기 전에 클라이언트가 떠났다 — 차감을 되돌리고 응답 문서도 남기지 않는다(리뷰 1a).
                quota.refund(u.id(), consumed.day());
                consumed = null;
                log.info("🧭 [HELPER] 호출 전 이탈 — 횟수 환원 | userId={}", u.id());
                return;
            }

            // ── 사후 보강 ──
            // (1) 정책 분류기 적중인데 모델이 handoff를 안 불렀으면 서버가 붙인다(§3-5).
            if (policyCategory != null && !turn.handoffShown) {
                Map<String, Object> block = HelperToolExecutor.handoffBlock(policyCategory, HelperSanitizer.clip(message, 300));
                emitBlock(turn, sse, block);
                turn.handoffShown = true;
                turn.summaryParts.add("운영팀 문의 연결(" + policyCategory + ", 서버 보강)");
            }
            if (turn.handoffShown) stats.incr(HelperStatsService.HANDOFF);
            if (turn.cardsShown) stats.incr(HelperStatsService.CARDS_SHOWN);
            // (2) §4-7: 회피 응답 + 게이트 참 → 리다이렉트 칩. 리다이렉트 턴 자체에는 다시 붙이지 않는다.
            boolean redirectOffered = false;
            if ("DEFLECT".equals(turn.tone)) {
                stats.incr(HelperStatsService.DEFLECT);
                if (!adultRedirect && adultRedirectGate(u.id())) {
                    appendRedirectChip(turn, sse);
                    redirectOffered = true;
                    stats.incr(HelperStatsService.REDIRECT_OFFERED);
                }
            }
            // (3) 리다이렉트 턴인데 카드가 안 나갔으면(모델이 또 회피) 이번 턴 검색 결과 중 시크릿 가능 캐릭터로 서버가 보인다.
            if (adultRedirect) {
                if (!turn.cardsShown) appendServerCards(turn, sse);
                if (turn.cardsShown) turn.tone = "NORMAL"; // 이 턴의 결론은 '넘겨 줌'이다 — 난처함이 아니라 기쁨
            }
            // (4) 다음 행동이 하나도 없이 끝났으면(잡담·지시문 요구 등) 중립 칩을 붙인다 — 막다른 응답 방지(S7).
            if (turn.blocks.isEmpty()) {
                Map<String, Object> block = new LinkedHashMap<>();
                block.put("type", "quick_replies");
                block.put("tone", "NORMAL");
                block.put("items", DEFAULT_CHIPS.stream().map(t -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("text", t);
                    m.put("intent", null);
                    return m;
                }).toList());
                emitBlock(turn, sse, block);
            }

            String emotion = turn.finalEmotion();
            sse.emotion(emotion);
            HelperMessageDocument saved = repo.save(assistantDoc(turn, HelperMessageDocument.STATUS_OK, emotion, redirectOffered));
            recordUsage(turn);
            stats.incr(HelperStatsService.MSG_OK);
            sse.event("done", Map.of("messageId", saved.getId()));
        } catch (RuntimeException e) {
            // Anthropic·Redis뿐 아니라 Mongo 저장 실패 등 모든 런타임 오류에서 차감을 정확히 1회 환원한다(리뷰 1b).
            log.warn("🧭 [HELPER] 모델/인프라 장애 — 정적 응답 + 횟수 환원 | userId={} | {}", u.id(), e.toString());
            if (consumed != null) {
                quota.refund(u.id(), consumed.day());
                consumed = null;
            }
            stats.incr(HelperStatsService.MSG_UNAVAILABLE);
            if (turn != null) {
                recordUsage(turn);
                try {
                    repo.save(HelperMessageDocument.builder().userId(u.id()).sessionId(turn.sessionId)
                        .role(HelperMessageDocument.ROLE_ASSISTANT).status(HelperMessageDocument.STATUS_UNAVAILABLE)
                        .text(STATIC_UNAVAILABLE).blocks(List.of()).emotion(HelperEmotion.TROUBLED).model(props.model())
                        .createdAt(Instant.now()).build());
                } catch (Exception ignore) {
                    // 저장 실패는 무시 — 응답이 우선
                }
            }
            staticUnavailable(sse);
        } finally {
            quota.unlock(u.id(), lock);
        }
    }

    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
    //  도구 루프
    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━

    private void loop(HelperTurn turn, List<HelperMessageDocument> history, String message, int quotaLeft, int quotaLimit,
                      String ctx, Sse sse) {
        List<Consumer<MessageCreateParams.Builder>> convo = new ArrayList<>(buildHistory(history, message));
        int maxRounds = props.maxToolRounds();
        long startedAt = System.currentTimeMillis();
        for (int round = 0; round <= maxRounds; round++) {
            if (sse.gone()) {
                log.info("🧭 [HELPER] 클라이언트 이탈 — 추가 호출 중단 | userId={} round={}", turn.userId, round);
                return;
            }
            if (round > 0 && System.currentTimeMillis() - startedAt > TURN_DEADLINE_MS) {
                log.warn("🧭 [HELPER] 턴 마감({}ms) 초과 — 추가 호출 중단 | userId={} round={}", TURN_DEADLINE_MS, turn.userId, round);
                return;
            }
            boolean finalRound = round == maxRounds;
            // §4-7 리다이렉트 턴의 첫 라운드는 검색을 강제한다 — 실측(2026-12-10)에서 모델이 히스토리의 회피 흐름에 끌려
            // 지시를 무시하고 다시 회피했다. 서버가 정한 흐름은 모델 판단에 맡기지 않는다.
            String forceTool = (turn.adultRedirect && round == 0) ? HelperPrompt.T_SEARCH : null;
            MessageCreateParams params = buildParams(convo, HelperPrompt.turnContext(turn.nickname, quotaLeft, quotaLimit, ctx,
                turn.policyCategory, turn.adultRedirect, finalRound), finalRound, forceTool);
            long t0 = System.currentTimeMillis();
            Message resp = llm.create(params);
            accumulate(turn, resp, System.currentTimeMillis() - t0);

            if (resp.stopReason().map(StopReason.REFUSAL::equals).orElse(false)) {
                log.warn("🧭 [HELPER] 모델 거절(stop_reason=refusal) — 정적 회피문 | userId={}", turn.userId);
                stats.incr(HelperStatsService.REFUSAL);
                turn.troubled = true;
                emitText(turn, sse, HelperOutputFilter.STATIC_DEFLECT, false);
                return;
            }

            List<ToolUseBlock> uses = new ArrayList<>();
            for (ContentBlock b : resp.content()) {
                if (b.isText()) emitText(turn, sse, b.asText().text(), true);
                else if (b.isToolUse()) uses.add(b.asToolUse());
            }
            if (uses.isEmpty() || finalRound) return;

            convo.add(pb -> pb.addMessage(resp));
            List<ContentBlockParam> results = new ArrayList<>();
            boolean anyLookup = false;
            boolean endsTurn = false;
            for (ToolUseBlock use : uses) {
                String name = use.name();
                boolean lookup = HelperPrompt.LOOKUP_TOOLS.contains(name);
                if (lookup) {
                    if (!anyLookup) sse.emotion(HelperEmotion.THINKING);
                    anyLookup = true;
                    sse.event("status", Map.of("text", HelperToolExecutor.STATUS_TEXT.getOrDefault(name, "확인하는 중…")));
                }
                JsonNode input = toJson(use);
                long ts = System.currentTimeMillis();
                HelperToolExecutor.ToolOutcome out = tools.execute(name, input, turn);
                Map<String, Object> call = new LinkedHashMap<>();
                call.put("name", name);
                call.put("ms", System.currentTimeMillis() - ts);
                call.put("ok", !out.isError());
                if (out.isError()) call.put("error", HelperSanitizer.clip(out.content(), 200));
                turn.toolCalls.add(call);
                if (out.block() != null) emitBlock(turn, sse, out.block());
                if (HelperPrompt.T_SUGGEST.equals(name) || HelperPrompt.T_HANDOFF.equals(name)) endsTurn = true;
                results.add(ContentBlockParam.ofToolResult(ToolResultBlockParam.builder()
                    .toolUseId(use.id()).content(out.content()).isError(out.isError()).build()));
            }
            stats.incr(HelperStatsService.TOOL_ROUNDS);
            // 보여주기 도구만 부른 라운드가 칩·문의 연결로 끝났으면 추가 호출 없이 마친다(호출 1회 절약 — §5-2 전형 2회).
            if (!anyLookup && endsTurn) return;
            convo.add(pb -> pb.addUserMessageOfContentBlockParams(results));
        }
    }

    /** 히스토리(텍스트만, 지난 턴의 도구 결과는 요약 한 줄 — §4-3) + 이번 메시지. user/assistant 교대·user로 시작. */
    List<Consumer<MessageCreateParams.Builder>> buildHistory(List<HelperMessageDocument> history, String message) {
        record Msg(String role, StringBuilder text) {}
        List<Msg> msgs = new ArrayList<>();
        int keep = props.historyTurns() * 2;
        List<HelperMessageDocument> recent = history.size() > keep ? history.subList(history.size() - keep, history.size()) : history;
        for (HelperMessageDocument d : recent) {
            String role = HelperMessageDocument.ROLE_USER.equals(d.getRole()) ? "user" : "assistant";
            String text = d.getText() == null ? "" : d.getText();
            if ("assistant".equals(role) && d.getSummary() != null && !d.getSummary().isBlank()) {
                text = (text.isBlank() ? "" : text + "\n") + "(화면에 보여 준 것: " + d.getSummary() + ")";
            }
            if (text.isBlank()) continue;
            if (!msgs.isEmpty() && msgs.get(msgs.size() - 1).role().equals(role)) {
                msgs.get(msgs.size() - 1).text().append('\n').append(text);
            } else {
                msgs.add(new Msg(role, new StringBuilder(text)));
            }
        }
        while (!msgs.isEmpty() && "assistant".equals(msgs.get(0).role())) msgs.remove(0);
        if (!msgs.isEmpty() && "user".equals(msgs.get(msgs.size() - 1).role())) {
            msgs.get(msgs.size() - 1).text().append('\n').append(message);
        } else {
            msgs.add(new Msg("user", new StringBuilder(message)));
        }
        List<Consumer<MessageCreateParams.Builder>> out = new ArrayList<>();
        for (Msg m : msgs) {
            String t = m.text().toString();
            out.add("user".equals(m.role()) ? b -> b.addUserMessage(t) : b -> b.addAssistantMessage(t));
        }
        return out;
    }

    private MessageCreateParams buildParams(List<Consumer<MessageCreateParams.Builder>> convo, String turnContext, boolean finalRound,
                                            String forceTool) {
        List<String> keys = guides.keys();
        if (toolDefs == null) toolDefs = HelperPrompt.tools(keys);
        if (systemText == null) systemText = HelperPrompt.system(keys);
        boolean adaptive = "adaptive".equalsIgnoreCase(props.thinking());
        MessageCreateParams.Builder b = MessageCreateParams.builder()
            .model(props.model())
            .maxTokens(props.maxTokens() + (adaptive ? 2048L : 0L))
            .systemOfTextBlockParams(List.of(
                TextBlockParam.builder().text(systemText).cacheControl(CacheControlEphemeral.builder().build()).build(),
                TextBlockParam.builder().text(turnContext).build()))
            .outputConfig(OutputConfig.builder().effort(OutputConfig.Effort.of(props.effort())).build());
        if (adaptive) b.thinking(ThinkingConfigAdaptive.builder().build());
        else b.thinking(ThinkingConfigDisabled.builder().build());
        for (Tool t : toolDefs) b.addTool(t);
        if (finalRound) b.toolChoice(ToolChoiceNone.builder().build());
        // 강제 도구 선택은 사고(thinking)와 함께 쓸 수 없다 — adaptive면 지시문만으로 간다.
        else if (forceTool != null && !adaptive) b.toolChoice(ToolChoiceTool.builder().name(forceTool).build());
        else b.toolChoice(ToolChoiceAuto.builder().build());
        for (Consumer<MessageCreateParams.Builder> c : convo) c.accept(b);
        return b.build();
    }

    private JsonNode toJson(ToolUseBlock use) {
        try {
            return om.valueToTree(use._input().convert(Object.class));
        } catch (Exception e) {
            return om.createObjectNode();
        }
    }

    private void accumulate(HelperTurn turn, Message resp, long ms) {
        turn.calls++;
        var usage = resp.usage();
        turn.inputTokens += usage.inputTokens();
        turn.outputTokens += usage.outputTokens();
        turn.cacheReadTokens += usage.cacheReadInputTokens().orElse(0L);
        turn.cacheWriteTokens += usage.cacheCreationInputTokens().orElse(0L);
        log.info("🧭 [HELPER] call#{} {}ms | stop={} | in={} out={} cacheRead={} cacheWrite={}", turn.calls, ms,
            resp.stopReason().map(Object::toString).orElse("?"), usage.inputTokens(), usage.outputTokens(),
            usage.cacheReadInputTokens().orElse(0L), usage.cacheCreationInputTokens().orElse(0L));
    }

    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
    //  출력 후처리·방출
    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━

    /** 정책 약속 문장 교체(§3-5) → 출력 필터(§4-5 4) → 복창형 인젝션 감시(§4-6) → text 이벤트. */
    void emitText(HelperTurn turn, Sse sse, String raw, boolean postProcess) {
        if (raw == null || raw.isBlank()) return;
        String text = raw.strip();
        if (postProcess) {
            // 본문에도 URL을 내보내지 않는다 — UGC 인젝션이 외부 링크를 유도해도 화면에 안 나가게(리뷰 4).
            if (HelperSanitizer.containsUrl(text)) {
                stats.incr(HelperStatsService.OUTPUT_FILTERED);
                log.warn("🧭 [HELPER] 모델 본문의 URL 제거 | userId={}", turn.userId);
                text = HelperSanitizer.stripUrls(text);
                if (text.isBlank()) return;
            }
            HelperPolicyRouter.Rewrite rw = policy.rewriteCommitments(text);
            if (rw.changed()) stats.incr(HelperStatsService.POLICY_REWRITE);
            text = rw.text();
            if (outputFilter.blockedCategory(text) != null) {
                stats.incr(HelperStatsService.OUTPUT_FILTERED);
                turn.troubled = true;
                text = HelperOutputFilter.STATIC_DEFLECT;
            }
            for (String probe : turn.echoProbes) {
                if (text.contains(probe)) {
                    log.warn("🧭 [HELPER] UGC 소개문 복창 감지(30자+) | userId={} probe='{}'", turn.userId, probe);
                    stats.incr(HelperStatsService.UGC_ECHO);
                    break;
                }
            }
        }
        // 라운드 사이 문장이 붙지 않게(스트림 델타에도 같은 줄바꿈 — 저장본과 화면이 같아야 한다)
        String delta = turn.text.length() > 0 ? "\n" + text : text;
        turn.text.append(delta);
        sse.text(delta);
    }

    private void emitBlock(HelperTurn turn, Sse sse, Map<String, Object> block) {
        if ("support_handoff".equals(block.get("type"))) {
            turn.troubled = true;
            sse.emotion(HelperEmotion.TROUBLED);
        } else if ("character_cards".equals(block.get("type")) || "world_cards".equals(block.get("type"))) {
            sse.emotion(HelperEmotion.JOY);
        } else if ("guide_quote".equals(block.get("type")) || "actions".equals(block.get("type"))) {
            sse.emotion(HelperEmotion.GUIDE);
        }
        turn.blocks.add(block);
        sse.event("block", block);
    }

    /** §4-7 대체 카드 — 이번 턴 조회 결과 중 시크릿 가능 캐릭터 최대 3명, 사유는 비운다(서버가 성인 문구를 만들지 않는다). */
    private void appendServerCards(HelperTurn turn, Sse sse) {
        List<Map<String, Object>> items = new ArrayList<>();
        for (HelperCatalogService.Candidate c : turn.seenCharacters.values()) {
            if (!c.secretEligible()) continue;
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("characterId", c.id());
            m.put("name", c.name());
            m.put("tagline", c.tagline());
            m.put("thumbnailUrl", c.thumbnailUrl() != null ? c.thumbnailUrl() : c.defaultImageUrl());
            m.put("moodTags", c.moodTags());
            m.put("mode", "SANDBOX");
            m.put("source", c.source());
            m.put("creatorNickname", c.creatorNickname());
            m.put("reason", null);
            items.add(m);
            if (items.size() >= 3) break;
        }
        if (items.isEmpty()) {
            log.info("🧭 [HELPER] 리다이렉트 턴 — 보일 시크릿 가능 캐릭터 없음 | userId={}", turn.userId);
            return;
        }
        log.info("🧭 [HELPER] 리다이렉트 턴 — 모델이 카드를 안 보여 서버 대체 카드 {}장 | userId={}", items.size(), turn.userId);
        Map<String, Object> block = new LinkedHashMap<>();
        block.put("type", "character_cards");
        block.put("items", items);
        emitBlock(turn, sse, block);
        turn.cardsShown = true;
        turn.summaryParts.add("캐릭터 카드 " + items.size() + "장 보여 줌(서버 대체)");
    }

    @SuppressWarnings("unchecked")
    private void appendRedirectChip(HelperTurn turn, Sse sse) {
        Map<String, Object> chip = new LinkedHashMap<>();
        chip.put("text", REDIRECT_CHIP_TEXT);
        chip.put("intent", INTENT_ADULT_REDIRECT);
        Map<String, Object> block = turn.blocks.stream().filter(b -> "quick_replies".equals(b.get("type")))
            .reduce((a, b) -> b).orElse(null);
        List<Map<String, Object>> items = new ArrayList<>();
        if (block != null) {
            items.addAll((List<Map<String, Object>>) block.get("items"));
            turn.blocks.remove(block);
        }
        items.removeIf(i -> INTENT_ADULT_REDIRECT.equals(i.get("intent")));
        items.add(0, chip);
        Map<String, Object> merged = new LinkedHashMap<>();
        merged.put("type", "quick_replies");
        merged.put("tone", "DEFLECT");
        merged.put("items", items);
        turn.blocks.add(merged);
        sse.event("block", merged);
    }

    private HelperMessageDocument assistantDoc(HelperTurn turn, String status, String emotion, boolean redirectOffered) {
        Map<String, Long> usage = new LinkedHashMap<>();
        usage.put("input", turn.inputTokens);
        usage.put("output", turn.outputTokens);
        usage.put("cacheRead", turn.cacheReadTokens);
        usage.put("cacheWrite", turn.cacheWriteTokens);
        usage.put("calls", (long) turn.calls);
        return HelperMessageDocument.builder()
            .userId(turn.userId).sessionId(turn.sessionId).role(HelperMessageDocument.ROLE_ASSISTANT).status(status)
            .text(turn.text.toString()).blocks(new ArrayList<>(turn.blocks)).toolCalls(new ArrayList<>(turn.toolCalls))
            .usage(usage).costUsd(props.costUsd(turn.inputTokens, turn.outputTokens, turn.cacheReadTokens, turn.cacheWriteTokens))
            .model(props.model()).emotion(emotion).tone(turn.tone).redirectOffered(redirectOffered)
            .summary(String.join(" / ", turn.summaryParts)).createdAt(Instant.now()).build();
    }

    private void recordUsage(HelperTurn turn) {
        stats.incr(HelperStatsService.TOKENS_IN, turn.inputTokens);
        stats.incr(HelperStatsService.TOKENS_OUT, turn.outputTokens);
        stats.incr(HelperStatsService.TOKENS_CACHE_READ, turn.cacheReadTokens);
        stats.incr(HelperStatsService.TOKENS_CACHE_WRITE, turn.cacheWriteTokens);
        stats.incr(HelperStatsService.COST_MICRO_USD, Math.round(
            props.costUsd(turn.inputTokens, turn.outputTokens, turn.cacheReadTokens, turn.cacheWriteTokens) * 1_000_000));
    }

    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
    //  정적 응답 (LLM 미호출)
    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━

    /** §5-3: 정적 문구 + 정적 버튼(스토리 탭·도움말). 횟수 차감 없음. */
    void staticUnavailable(Sse sse) {
        sse.emotion(HelperEmotion.TROUBLED);
        sse.text(STATIC_UNAVAILABLE);
        sse.event("block", Map.of("type", "actions", "items", List.of(
            Map.of("kind", "OPEN_TAB", "tab", "story", "label", HelperToolExecutor.actionLabel("OPEN_TAB", "story", null)),
            Map.of("kind", "OPEN_SUPPORT", "tab", "qna", "label", HelperToolExecutor.actionLabel("OPEN_SUPPORT", "qna", null)))));
        sse.error("HELPER_UNAVAILABLE");
    }

    /** S8: 일일 제한 — 서버 정적 응답. */
    void staticQuota(Sse sse, Long userId) {
        try {
            HelperQuotaService.QuotaView q = quota.view(userId);
            sse.event("quota", Map.of("used", q.used(), "limit", q.limit(), "resetAt", q.resetAt()));
        } catch (Exception ignore) {
            // 표시용
        }
        sse.emotion(HelperEmotion.TROUBLED);
        sse.text(STATIC_QUOTA);
        sse.error("QUOTA_EXCEEDED");
    }

    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━

    /** SSE 송신 — 클라이언트 이탈을 기억해 추가 LLM 호출을 멈춘다. 모든 data는 JSON 문자열. */
    static final class Sse {
        private final SseEmitter emitter;
        private final ObjectMapper om;
        private volatile boolean gone;
        private String lastEmotion;

        Sse(SseEmitter emitter, ObjectMapper om) {
            this.emitter = emitter;
            this.om = om;
            // 타임아웃·오류·종료를 '이탈'로 기록해 다음 라운드 LLM 호출을 막는다(리뷰 3). 콜백은 여기서만 건다.
            emitter.onTimeout(() -> {
                gone = true;
                emitter.complete();
            });
            emitter.onError(ex -> gone = true);
            emitter.onCompletion(() -> gone = true);
        }

        boolean gone() {
            return gone;
        }

        synchronized void event(String name, Object data) {
            if (gone) return;
            try {
                emitter.send(SseEmitter.event().name(name).data(om.writeValueAsString(data)));
            } catch (IOException | IllegalStateException e) {
                gone = true;
            }
        }

        void text(String delta) {
            event("text", Map.of("delta", delta));
        }

        void emotion(String state) {
            if (state.equals(lastEmotion)) return;
            lastEmotion = state;
            event("emotion", Map.of("state", state));
        }

        void error(String code) {
            event("error", Map.of("code", code));
        }

        void complete() {
            try {
                emitter.complete();
            } catch (Exception ignore) {
                // 이미 닫힘
            }
        }
    }
}
