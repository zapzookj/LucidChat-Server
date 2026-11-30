package com.spring.aichat.service.promptlab;

import com.spring.aichat.domain.promptlab.PromptLabVersion;
import com.spring.aichat.domain.promptlab.PromptLabVersionRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;

/**
 * [프롬프트 실험실 1a · stage1 spec §4 · docs/67 §4] 모드별 라이브 스냅샷 — 같은 JVM 메모리 교체로 즉시 반영한다(앱 컨테이너 1개).
 *
 * <ul>
 *   <li><b>기동 로드</b>: 모든 싱글톤 생성 직후(웹 서버가 요청을 받기 전) DB에서 모드별 최신 버전을 읽는다.
 *       해석·검증 실패 또는 DB 오류 → 그 모드는 코드 경로 + {@code degraded=true}(배너용) + 경고 로그. 기동은 막지 않는다.</li>
 *   <li><b>교체</b>: {@link #publish}는 트랜잭션 안이면 {@code afterCommit}에서만 교체한다(롤백되면 교체 없음).
 *       버전 번호가 줄어드는 교체는 무시한다(커밋 순서 경합 방어).</li>
 *   <li><b>턴</b>: {@link #snapshot}을 턴 시작에 한 번 잡고 폴백까지 그 참조로 끝낸다(불변 객체).</li>
 *   <li><b>킬 스위치</b>: {@code prompt-lab.runtime.enabled=false}면 로드도 교체도 하지 않고 {@link #snapshot}은 항상 null
 *       — 재시작만으로 전체 우회.</li>
 * </ul>
 * 라이브 설정은 로드·교체 때 {@link PromptLabValidator}로 다시 검사한다 — 이후 배포로 블록이 사라지거나 잠기면 그 모드는 강등된다.
 */
@Slf4j
@Component
public class PromptLabRuntime implements SmartInitializingSingleton {

    /** 턴이 쓰는 불변 스냅샷. {@code config}는 검증을 통과한 오버라이드. */
    public record LiveSnapshot(String mode, int versionNo, String kind, PromptLabConfig config, String savedBy,
                               String reason, LocalDateTime savedAt, List<PromptLabValidator.Issue> warnings) {}

    /**
     * 어드민 상태줄·배너용. {@code liveVersionNo}는 DB 라이브(0 = 버전 없음), {@code applied}는 실제로 턴에 쓰이는지
     * (CLEAR·강등·킬 스위치면 false).
     */
    public record ModeStatus(String mode, boolean runtimeEnabled, int liveVersionNo, String liveKind, boolean applied,
                             boolean degraded, String degradedReason, LocalDateTime changedAt) {}

    private record State(int versionNo, LiveSnapshot snapshot, ModeStatus status) {}

    private final PromptLabVersionRepository repository;
    private final boolean enabled;
    private final Map<String, AtomicReference<State>> states;
    /** [1b] 칸 코드 기본값 — 있으면 로드·교체 검증이 상속 칸까지 실효값으로 정확히 검사한다(null = 1a처럼 확실한 사슬만). */
    private final SlotCodeDefaults codeDefaults;

    /** 테스트·코드 기본값 없이 쓰는 생성자(1a 동작). */
    public PromptLabRuntime(PromptLabVersionRepository repository, boolean enabled) {
        this(repository, enabled, null);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public PromptLabRuntime(PromptLabVersionRepository repository,
                            @Value("${prompt-lab.runtime.enabled:true}") boolean enabled,
                            SlotCodeDefaults codeDefaults) {
        this.repository = repository;
        this.enabled = enabled;
        this.codeDefaults = codeDefaults;
        Map<String, AtomicReference<State>> m = new LinkedHashMap<>();
        for (String mode : PromptLabCatalog.modes()) {
            m.put(mode, new AtomicReference<>(new State(0, null,
                new ModeStatus(mode, enabled, 0, null, false, false, null, LocalDateTime.now()))));
        }
        this.states = Collections.unmodifiableMap(m);
        log.info("🧪 [PROMPT-LAB] 런타임 {}", enabled ? "켜짐" : "꺼짐(PROMPT_LAB_RUNTIME_ENABLED=false — 모든 모드 운영 코드 경로)");
    }

    @Override
    public void afterSingletonsInstantiated() {
        loadAll();
    }

    public boolean isEnabled() {
        return enabled;
    }

    /** 이 턴에 쓸 라이브 스냅샷. 킬 스위치·버전 없음·CLEAR·강등·모르는 모드면 null(= 운영 코드 경로). 예외를 던지지 않는다. */
    public LiveSnapshot snapshot(String mode) {
        if (!enabled || mode == null) return null;
        AtomicReference<State> ref = states.get(mode);
        return ref == null ? null : ref.get().snapshot();
    }

    public ModeStatus status(String mode) {
        AtomicReference<State> ref = states.get(mode);
        return ref == null ? null : ref.get().status();
    }

    public List<ModeStatus> statuses() {
        return states.values().stream().map(r -> r.get().status()).toList();
    }

    /** DB에서 모든 모드를 다시 읽는다(기동 시). 실패한 모드만 강등된다. */
    public void loadAll() {
        if (!enabled) return;
        for (String mode : states.keySet()) reload(mode);
    }

    /**
     * DB에서 그 모드의 라이브를 다시 읽는다. [1c] DB 읽기 자체가 실패하면(일시 오류) <b>이미 한 번 정상 로드된 모드는 지금 상태를 유지</b>한다
     * — 수동 재로드가 정상 스냅샷을 강등시키면 안 된다(1a 리뷰 하-2). 한 번도 로드되지 않은 모드(기동 직후)만 강등한다.
     * 해석·검증 실패는 일시 오류가 아니라 강등한다(설정 자체가 현재 코드와 안 맞는다).
     *
     * @return 처리 후 상태(모르는 모드·킬 스위치면 null)
     */
    public ModeStatus reload(String mode) {
        if (!enabled || !states.containsKey(mode)) return null;
        PromptLabVersion v;
        try {
            v = repository.findTopByModeOrderByVersionNoDesc(mode).orElse(null);
        } catch (Exception | LinkageError e) {
            String why = "DB 로드 실패: " + e.getClass().getSimpleName() + ": " + e.getMessage();
            if (loadedOnce.contains(mode)) {
                log.warn("🧪 [PROMPT-LAB] {} 재로드 실패 — 현재 상태(v{}) 유지 | {}", mode, currentVersion(mode), why);
            } else {
                degrade(mode, currentVersion(mode), null, why);
            }
            return status(mode);
        }
        install(mode, v, true, "load");
        return status(mode);
    }

    /** 한 번이라도 DB 읽기에 성공한 모드(재로드 실패 시 강등 여부 판단). */
    private final Set<String> loadedOnce = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /**
     * 저장·되돌리기·해제 직후 호출. 활성 트랜잭션이 있으면 커밋 뒤에만 교체하고, 없으면 즉시 교체한다.
     * 킬 스위치가 꺼져 있으면 아무것도 하지 않는다(DB 행은 남아 다음 기동 때 로드된다).
     */
    public void publish(String mode, PromptLabVersion version) {
        if (!enabled || version == null || !states.containsKey(mode)) return;
        Runnable swap = () -> install(mode, version, false, "publish");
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

    // ━━━━━━━━━━ 내부 ━━━━━━━━━━

    /** 모드의 칸 코드 기본값(없으면 null — 검증기가 확실한 사슬만 검사). */
    public Map<String, PromptLabConfig.EffectiveSlot> codeDefaults(String mode) {
        return codeDefaults == null ? null : codeDefaults.forMode(mode);
    }

    /** 시크릿 칸 OpenRouter 모델 허용 목록(코드 기본값이 없으면 기본값 google/). */
    public SecretModelPolicy secretPolicy() {
        return codeDefaults == null ? SecretModelPolicy.DEFAULT : codeDefaults.secretPolicy();
    }

    private int currentVersion(String mode) {
        return states.get(mode).get().versionNo();
    }

    /** 예외를 던지지 않는다 — 어떤 실패도 그 모드 강등으로 끝난다. */
    private void install(String mode, PromptLabVersion v, boolean allowSameVersion, String origin) {
        loadedOnce.add(mode);   // DB 읽기(또는 저장 직후 교체)는 성공했다 — 이후 재로드의 일시 DB 오류는 강등하지 않는다
        try {
            if (v == null) {
                swap(mode, new State(0, null, status(mode, 0, null, false, false, null)), true, origin);
                return;
            }
            int no = v.getVersionNo() == null ? 0 : v.getVersionNo();
            if (v.isClear() || v.getConfigJson() == null) {
                swap(mode, new State(no, null, status(mode, no, v.getKind(), false, false, null)), allowSameVersion, origin);
                log.info("🧪 [PROMPT-LAB] {} v{} {} — 운영 코드 경로 ({})", mode, no, v.getKind(), origin);
                return;
            }
            PromptLabConfig cfg;
            try {
                cfg = PromptLabJson.parse(v.getConfigJson());
            } catch (IllegalArgumentException e) {
                degrade(mode, no, v.getKind(), "설정 해석 실패: " + e.getMessage());
                return;
            }
            PromptLabValidator.Result r = PromptLabValidator.validate(mode, cfg, codeDefaults(mode), secretPolicy());
            if (!r.ok()) {
                degrade(mode, no, v.getKind(), "현재 코드 기준 검증 실패: " + r.summary());
                return;
            }
            LiveSnapshot snap = new LiveSnapshot(mode, no, v.getKind(), cfg, v.getSavedBy(), v.getReason(),
                v.getCreatedAt(), r.warnings());
            swap(mode, new State(no, snap, status(mode, no, v.getKind(), true, false, null)), allowSameVersion, origin);
            log.info("🧪 [PROMPT-LAB] {} 라이브 v{} 적용 ({}, 저장자 {}, 경고 {}건)", mode, no, origin, v.getSavedBy(), r.warnings().size());
        } catch (Exception | LinkageError | StackOverflowError e) {
            degrade(mode, v == null || v.getVersionNo() == null ? 0 : v.getVersionNo(), v == null ? null : v.getKind(),
                "적용 실패: " + e.getClass().getSimpleName() + ": " + e.getMessage());
        }
    }

    private void degrade(String mode, int versionNo, String kind, String reason) {
        try {
            swap(mode, new State(versionNo, null, status(mode, versionNo, kind, false, true, reason)), true, "degrade");
            log.warn("🧪 [PROMPT-LAB] {} v{} 강등 — 운영 코드 경로로 동작 | {}", mode, versionNo, reason);
        } catch (Exception e) {
            log.error("🧪 [PROMPT-LAB] {} 강등 기록 실패: {}", mode, e.toString());
        }
    }

    private void swap(String mode, State next, boolean allowSameVersion, String origin) {
        AtomicReference<State> ref = states.get(mode);
        State prev = ref.getAndUpdate(cur -> {
            boolean newer = allowSameVersion ? next.versionNo() >= cur.versionNo() : next.versionNo() > cur.versionNo();
            return newer || "degrade".equals(origin) && next.versionNo() >= cur.versionNo() ? next : cur;
        });
        if (ref.get() != next) {
            log.warn("🧪 [PROMPT-LAB] {} v{} 교체 무시 — 이미 v{}가 적용됨 ({})", mode, next.versionNo(), prev.versionNo(), origin);
        }
    }

    private ModeStatus status(String mode, int versionNo, String kind, boolean applied, boolean degraded, String reason) {
        return new ModeStatus(mode, enabled, versionNo, kind, applied, degraded, reason, LocalDateTime.now());
    }
}
