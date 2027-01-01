package com.spring.aichat.service.llmroute;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.spring.aichat.config.OpenAiProperties;
import com.spring.aichat.domain.llmroute.LlmRouteVersion;
import com.spring.aichat.domain.llmroute.LlmRouteVersionRepository;
import com.spring.aichat.external.ClaudeChatStreamClient;
import com.spring.aichat.external.GoogleAiClient;
import com.spring.aichat.service.llmroute.LlmRouteConfig.Step;
import com.spring.aichat.service.llmroute.LlmRouteValidator.Availability;
import com.spring.aichat.service.llmroute.LlmRouteValidator.Issue;
import com.spring.aichat.service.promptlab.SecretModelPolicy;
import com.spring.aichat.service.promptlab.SlotCodeDefaults;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

/**
 * [LLM 라우팅 · docs/74 §4] 라이브 라우팅 스냅샷 — 같은 JVM 메모리 교체로 즉시 반영(앱 컨테이너 1개, 프롬프트 실험실과 같은 방식).
 *
 * <ul>
 *   <li>기동 로드: 싱글톤 생성 직후 DB에서 최신 버전을 읽는다. 실패(테이블 없음·해석 실패)면 전 호출 지점 코드 경로 + degraded. 기동은 막지 않는다.</li>
 *   <li>교체: {@link #publish}는 트랜잭션 안이면 커밋 뒤에만. 버전 번호가 줄어드는 교체는 무시.</li>
 *   <li>로드·교체 때 다시 검증해 <b>오류가 있는 호출 지점만</b> 코드 경로로 내린다(예: 배포로 키가 빠짐).</li>
 *   <li>킬 스위치 {@code llm-routing.enabled=false}: 읽지도 적용하지도 않는다 — {@link #route}는 항상 null.</li>
 * </ul>
 * {@link #route}가 null이면 호출부는 <b>설정 전과 똑같은 코드</b>를 탄다(바이트 동일 — LlmRouteChainTest.noRouteForPoint_sendsTodaysBytes).
 */
@Slf4j
@Component
public class LlmRouteRuntime implements SmartInitializingSingleton {

    static final ObjectMapper JSON = new ObjectMapper().configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, true);

    public record State(int versionNo, Map<String, List<Step>> routes, LlmRouteConfig stored, List<Issue> dropped,
                        String savedBy, String reason, LocalDateTime savedAt, String degradedReason) {}

    private static final State EMPTY = new State(0, Map.of(), LlmRouteConfig.empty(), List.of(), null, null, null, null);

    private final LlmRouteVersionRepository repository;
    private final boolean enabled;
    private final Supplier<Availability> availability;
    private final SecretModelPolicy secretPolicy;
    private final AtomicReference<State> state = new AtomicReference<>(EMPTY);
    private GoogleFirst googleFirst;   // null = 기본 1순위 없음(테스트)

    @Autowired(required = false)
    public void setGoogleFirst(GoogleFirst googleFirst) {
        this.googleFirst = googleFirst;
    }

    /** [docs/74 §8] 저장된 순위가 없는 채팅 칸의 기본 1순위. null이면 원래 경로만. */
    public Step defaultFirst(boolean secret, boolean boost) {
        return googleFirst == null ? null : googleFirst.chatStep(secret, boost);
    }

    /** {@link #defaultFirst}를 부를 클라이언트(OpenRouter 경유 또는 직결). */
    public GoogleAiClient defaultClient() {
        return googleFirst == null ? null : googleFirst.client();
    }

    @Autowired
    public LlmRouteRuntime(LlmRouteVersionRepository repository, @Value("${llm-routing.enabled:true}") boolean enabled,
                           ClaudeChatStreamClient claude, GoogleAiClient google, OpenAiProperties openRouter,
                           SlotCodeDefaults codeDefaults) {
        this(repository, enabled, () -> new Availability(claude.enabled(), google.enabled(),
            openRouter.apiKey() != null && !openRouter.apiKey().isBlank()), codeDefaults.secretPolicy());
    }

    public LlmRouteRuntime(LlmRouteVersionRepository repository, boolean enabled, Supplier<Availability> availability,
                           SecretModelPolicy secretPolicy) {
        this.repository = repository;
        this.enabled = enabled;
        this.availability = availability;
        this.secretPolicy = secretPolicy == null ? SecretModelPolicy.DEFAULT : secretPolicy;
        log.info("🧭 [LLM-ROUTE] 런타임 {}", enabled ? "켜짐" : "꺼짐(LLM_ROUTING_ENABLED=false — 전 호출 지점 코드 경로)");
    }

    @Override
    public void afterSingletonsInstantiated() {
        reload();
    }

    public boolean isEnabled() {
        return enabled;
    }

    public Availability availability() {
        return availability.get();
    }

    public SecretModelPolicy secretPolicy() {
        return secretPolicy;
    }

    /** 이 호출 지점의 순위 목록. 설정 없음·킬 스위치·검증 탈락이면 null(= 코드 경로). 예외를 던지지 않는다. */
    public List<Step> route(String pointKey) {
        if (!enabled || pointKey == null) return null;
        List<Step> r = state.get().routes().get(pointKey);
        return r == null || r.isEmpty() ? null : r;
    }

    public State state() {
        return state.get();
    }

    /** DB에서 다시 읽는다. DB 오류면: 한 번도 로드 못 했으면 코드 경로(degraded), 이미 로드돼 있으면 현재 상태 유지. */
    public State reload() {
        if (!enabled) return state.get();
        try {
            LlmRouteVersion v = repository.findTopByOrderByVersionNoDesc().orElse(null);
            if (v == null) state.set(EMPTY);
            else install(v, true);
        } catch (Exception | LinkageError e) {
            State cur = state.get();
            String why = "DB 로드 실패: " + e.getClass().getSimpleName() + ": " + e.getMessage();
            log.warn("🧭 [LLM-ROUTE] {} — {}", why, cur.versionNo() > 0 ? "현재 상태 유지" : "전 호출 지점 코드 경로");
            if (cur.versionNo() == 0)
                state.set(new State(0, Map.of(), LlmRouteConfig.empty(), List.of(), null, null, null, why));
        }
        return state.get();
    }

    public void publish(LlmRouteVersion version) {
        if (!enabled || version == null) return;
        Runnable swap = () -> install(version, false);
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    swap.run();
                }
            });
        } else {
            swap.run();
        }
    }

    private void install(LlmRouteVersion v, boolean force) {
        State next;
        try {
            LlmRouteConfig cfg = JSON.readValue(v.getConfigJson(), LlmRouteConfig.class);
            List<Issue> issues = LlmRouteValidator.validate(cfg, availability.get(), secretPolicy);
            Map<String, List<Step>> ok = new LinkedHashMap<>(cfg.routes());
            for (Issue i : issues) ok.remove(i.point());
            if (!issues.isEmpty())
                log.warn("🧭 [LLM-ROUTE] v{} 검증 탈락 호출 지점은 코드 경로로 내림: {}", v.getVersionNo(), issues);
            next = new State(v.getVersionNo(), Map.copyOf(ok), cfg, List.copyOf(issues), v.getSavedBy(), v.getReason(),
                v.getCreatedAt(), null);
        } catch (Exception e) {
            log.error("🧭 [LLM-ROUTE] v{} 해석 실패 — 전 호출 지점 코드 경로", v.getVersionNo(), e);
            next = new State(v.getVersionNo(), Map.of(), LlmRouteConfig.empty(), List.of(), v.getSavedBy(), v.getReason(),
                v.getCreatedAt(), "설정 해석 실패: " + e.getMessage());
        }
        final State n = next;
        state.updateAndGet(cur -> !force && cur.versionNo() > n.versionNo() ? cur : n);
        log.info("🧭 [LLM-ROUTE] 라이브 v{} | 적용 호출 지점 {}개 {}", n.versionNo(), n.routes().size(), n.routes().keySet());
    }
}
