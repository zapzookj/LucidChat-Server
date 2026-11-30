package com.spring.aichat.service.promptlab;

import com.spring.aichat.domain.character.Character;
import com.spring.aichat.domain.chat.ChatRoom;
import com.spring.aichat.domain.enums.ChatMode;
import com.spring.aichat.domain.user.User;
import com.spring.aichat.service.prompt.CharacterPromptAssembler;
import com.spring.aichat.service.prompt.StoryDirectorPromptAssemblerV2;
import com.spring.aichat.service.prompt.fragment.PromptFragment;
import com.spring.aichat.service.prompt.fragment.PromptFragments;
import com.spring.aichat.service.promptlab.PromptLabCatalog.BlockDef;
import com.spring.aichat.service.promptlab.PromptLabCatalog.ModeDef;
import com.spring.aichat.service.promptlab.PromptLabConfig.AddedBlock;
import com.spring.aichat.service.promptlab.PromptLabConfig.BlockOverride;
import com.spring.aichat.service.promptlab.PromptLabRuntime.LiveSnapshot;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * [프롬프트 실험실 1a · stage1 spec §4] 오버라이드 적용기 — 조립기의 기본 조각 목록 + 조건 축 + 라이브 설정 → 적용된 조각 목록
 * → 그룹별 {@link PromptFragments#join}(0c와 같은 규칙) → 서비스가 쓰는 payload.
 *
 * <p><b>안전 계약</b>
 * <ul>
 *   <li>라이브 스냅샷이 없으면(킬 스위치·버전 없음·CLEAR·강등) 이 경로를 아예 타지 않고 {@code codePath}를 그대로 부른다
 *       (= 지금의 코드 경로 + 섀도 대조, 바이트·동작 동일).</li>
 *   <li>실험실 경로에서 <b>어떤 예외</b>가 나도 그 턴만 {@code codePath}로 다시 조립한다(유저 턴 실패 금지). 경고 로그는 모드별 분당 1회.</li>
 *   <li>실험실 경로를 탄 턴은 섀도 대조를 하지 않는다(라이브 버전과 오라클 비교는 의미가 없다).</li>
 *   <li>빈 설정(오버라이드 0개)은 중립이다 — 조각 순서·본문·구분자가 그대로라 코드 경로와 바이트 동일(테스트로 고정).</li>
 * </ul>
 *
 * <p><b>적용 규칙</b>: 블록마다 enabled(기본 켬) → 조건(AND, "!" 부정 — 코드 조건 위에 추가) → group·sep 교체 →
 * TEXT 본문 교체(코드 조건이 참일 때만 = 기본 조각이 본문을 냈을 때만, 조립기 TEXT_TEMPLATES와 같은 변수로 단일 패스 치환).
 * 정렬 키 = order(없으면 기본 목록 인덱스), 같으면 기본 순서(추가 블록은 기본 블록 뒤). 추가 블록 sep 기본값 "\n\n".
 */
@Slf4j
@Component
public class PromptLabAssembler {

    /** 추가 블록 sep 생략 시 기본값. */
    public static final String ADDED_DEFAULT_SEP = "\n\n";
    private static final long WARN_INTERVAL_MS = 60_000;

    private final CharacterPromptAssembler v1;
    private final StoryDirectorPromptAssemblerV2 v2;
    private final Map<String, AtomicLong> failures = new ConcurrentHashMap<>();
    private final Map<String, AtomicLong> lastWarnAt = new ConcurrentHashMap<>();
    private final Map<String, AtomicLong> suppressed = new ConcurrentHashMap<>();

    public PromptLabAssembler(CharacterPromptAssembler v1, StoryDirectorPromptAssemblerV2 v2) {
        this.v1 = v1;
        this.v2 = v2;
    }

    /**
     * 조립 결과. {@code applied}가 null이면 운영 코드 경로(섀도 포함)로 조립된 것이다 — 이 턴은 실험실 설정(캐시 정책 포함)을 쓰지 않는다.
     */
    public record Result<P>(P payload, LiveSnapshot applied) {
        /** FREE 고정 system 캐시 정책 — 실험실 경로를 탄 턴이고 라이브 설정이 정했을 때만, 아니면 null(현행 규칙). */
        public String m1CachePolicy() {
            return applied == null ? null : applied.config().m1CachePolicy();
        }
    }

    // ━━━━━━━━━━ 서비스 진입점 ━━━━━━━━━━

    /** 자유(V1) 턴. 극장(THEATER) 방은 항상 코드 경로(극장 난입 턴은 실험실 범위 밖). */
    public Result<CharacterPromptAssembler.SystemPromptPayload> free(LiveSnapshot live, Character character, ChatRoom room,
            User user, String longTermMemory, boolean effectiveSecretMode,
            Supplier<CharacterPromptAssembler.SystemPromptPayload> codePath) {
        if (live == null || live.config() == null || room == null || room.getChatMode() == ChatMode.THEATER) {
            return new Result<>(codePath.get(), null);
        }
        try {
            List<PromptFragment> defaults = v1.fragments(character, room, user, longTermMemory, effectiveSecretMode);
            Set<String> axes = v1.axes(character, room, user, longTermMemory, effectiveSecretMode);
            Function<String, Map<String, String>> vars = freeVariables(character, room);
            List<PromptFragment> applied = apply(PromptLabCatalog.FREE, defaults, axes, live.config(), vars);
            return new Result<>(new CharacterPromptAssembler.SystemPromptPayload(
                PromptFragments.join(applied, CharacterPromptAssembler.GROUP_STATIC),
                PromptFragments.join(applied, CharacterPromptAssembler.GROUP_DYNAMIC),
                PromptFragments.join(applied, CharacterPromptAssembler.GROUP_OUTPUT)), live);
        } catch (Exception | LinkageError | StackOverflowError e) {   // 초기화 실패·재귀 폭주도 턴 실패로 만들지 않는다
            onFailure(PromptLabCatalog.FREE, live, room, e);
            return new Result<>(codePath.get(), null);
        }
    }

    /** 스토리(V2) 턴. */
    public Result<StoryDirectorPromptAssemblerV2.SystemPromptPayload> story(LiveSnapshot live, ChatRoom room, User user,
            Long speakerId, String worldMemory, boolean effectiveSecretMode, boolean openingMode, List<String> openThreads,
            Supplier<StoryDirectorPromptAssemblerV2.SystemPromptPayload> codePath) {
        if (live == null || live.config() == null || room == null) {
            return new Result<>(codePath.get(), null);
        }
        try {
            List<PromptFragment> defaults = v2.fragments(room, user, speakerId, worldMemory, effectiveSecretMode,
                openingMode, openThreads);
            Set<String> axes = v2.axes(room, user, speakerId, worldMemory, effectiveSecretMode, openingMode, openThreads);
            Map<String, String> vars = v2.templateVariables(room, user);
            List<PromptFragment> applied = apply(PromptLabCatalog.STORY, defaults, axes, live.config(), id -> vars);
            return new Result<>(new StoryDirectorPromptAssemblerV2.SystemPromptPayload(
                PromptFragments.join(applied, StoryDirectorPromptAssemblerV2.GROUP_STATIC),
                PromptFragments.join(applied, StoryDirectorPromptAssemblerV2.GROUP_DYNAMIC)), live);
        } catch (Exception | LinkageError | StackOverflowError e) {   // 초기화 실패·재귀 폭주도 턴 실패로 만들지 않는다
            onFailure(PromptLabCatalog.STORY, live, room, e);
            return new Result<>(codePath.get(), null);
        }
    }

    /** 고정 system(M1) 캐시 표시 여부 — 정책 null/legacy는 현행 규칙(대화 로그 3건 또는 20의 배수). */
    public static boolean cacheStaticSystem(String policy, int historySize) {
        if ("always".equals(policy)) return true;
        if ("never".equals(policy)) return false;
        return historySize == 3 || historySize % 20 == 0;
    }

    /** 실험실 경로 실패 누적(모드별) — 1c 상태 화면용. */
    public long failureCount(String mode) {
        AtomicLong n = failures.get(mode);
        return n == null ? 0 : n.get();
    }

    /** V1 TEXT 변수 — npc_director·scene_illust_auto는 원문대로 room.getCharacter() 기준(골든 테스트와 같은 규칙). */
    static Function<String, Map<String, String>> freeVariables(Character character, ChatRoom room) {
        return id -> ("v1.npc_director".equals(id) || "v1.scene_illust_auto".equals(id))
            ? CharacterPromptAssembler.templateVariables(room.getCharacter())
            : CharacterPromptAssembler.templateVariables(character);
    }

    /** [3단계] 극장 배치 실험실 조립 실패(그 배치는 코드 경로) — 자유·스토리와 같은 누적·분당 1회 경고. */
    public void theaterFailure(LiveSnapshot live, Long roomId, Throwable e) {
        onFailure(PromptLabCatalog.THEATER_BATCH, live, roomId, e);
    }

    private void onFailure(String mode, LiveSnapshot live, ChatRoom room, Throwable e) {
        onFailure(mode, live, room == null ? null : room.getId(), e);
    }

    private void onFailure(String mode, LiveSnapshot live, Long roomId, Throwable e) {
        failures.computeIfAbsent(mode, k -> new AtomicLong()).incrementAndGet();
        long now = System.currentTimeMillis();
        AtomicLong last = lastWarnAt.computeIfAbsent(mode, k -> new AtomicLong());
        long prev = last.get();
        if (now - prev >= WARN_INTERVAL_MS && last.compareAndSet(prev, now)) {
            long skipped = suppressed.computeIfAbsent(mode, k -> new AtomicLong()).getAndSet(0);
            log.warn("🧪 [PROMPT-LAB] {} v{} 조립 실패 — 이 턴은 운영 코드 경로로 재조립 | roomId={} | 직전 1분 생략 {}건 | {}",
                mode, live.versionNo(), roomId, skipped, e.toString());
        } else {
            suppressed.computeIfAbsent(mode, k -> new AtomicLong()).incrementAndGet();
        }
    }

    // ━━━━━━━━━━ 순수 적용기 ━━━━━━━━━━

    /**
     * 기본 조각 목록에 설정을 적용한다(순수 함수). 기본 목록의 id 순서는 카탈로그와 같아야 한다 — 다르면 예외(→ 서비스는 코드 경로).
     *
     * @param axes    이 턴에 참인 조건 축
     * @param varsFor 블록 id → TEXT 변수(추가 블록은 그 id로 호출된다)
     */
    public static List<PromptFragment> apply(String mode, List<PromptFragment> defaults, Set<String> axes,
                                             PromptLabConfig cfg, Function<String, Map<String, String>> varsFor) {
        ModeDef def = PromptLabCatalog.mode(mode);
        if (def == null) throw new IllegalArgumentException("unknown mode: " + mode);
        if (defaults.size() != def.blocks().size())
            throw new IllegalStateException("fragment list does not match catalog: " + defaults.size() + " vs " + def.blocks().size());
        for (String id : cfg.blocks().keySet())
            if (def.block(id) == null) throw new IllegalStateException("override for unknown block: " + id);

        List<Entry> entries = new ArrayList<>(defaults.size() + cfg.added().size());
        for (int i = 0; i < defaults.size(); i++) {
            PromptFragment f = defaults.get(i);
            BlockDef b = def.blocks().get(i);
            if (!b.id().equals(f.id())) throw new IllegalStateException("fragment order mismatch at " + i + ": " + f.id());
            BlockOverride ov = cfg.blocks().get(f.id());
            if (ov == null) {
                entries.add(new Entry(i, i, f));
                continue;
            }
            if (Boolean.FALSE.equals(ov.enabled()) || !conditionsHold(ov.conditions(), axes)) continue;
            String text = f.text();
            if (ov.text() != null) {
                if (!PromptFragment.TEXT.equals(f.kind()) || b.locked())
                    throw new IllegalStateException("text override on non-editable block: " + f.id());
                text = f.present() ? CharacterPromptAssembler.renderTemplate(ov.text(), varsFor.apply(f.id())) : "";
            }
            entries.add(new Entry(ov.order() != null ? ov.order() : i, i, new PromptFragment(f.id(), f.kind(),
                ov.group() != null ? ov.group() : f.group(), ov.sep() != null ? ov.sep() : f.sep(), text)));
        }
        int base = defaults.size();
        for (int j = 0; j < cfg.added().size(); j++) {
            AddedBlock a = cfg.added().get(j);
            if (Boolean.FALSE.equals(a.enabled()) || !conditionsHold(a.conditions(), axes)) continue;
            String text = CharacterPromptAssembler.renderTemplate(a.text(), varsFor.apply(a.id()));
            entries.add(new Entry(a.order() != null ? a.order() : base + j, base + j, new PromptFragment(a.id(),
                PromptFragment.TEXT, a.group(), a.sep() != null ? a.sep() : ADDED_DEFAULT_SEP, text)));
        }
        entries.sort(ENTRY_ORDER);
        List<PromptFragment> out = new ArrayList<>(entries.size());
        for (Entry e : entries) out.add(e.fragment());
        return out;
    }

    /** 조건 AND — "x"는 축 x가 참, "!x"는 거짓일 때. 빈 목록·null은 항상 참. */
    static boolean conditionsHold(List<String> conditions, Set<String> axes) {
        if (conditions == null) return true;
        for (String c : conditions) {
            boolean negate = c.startsWith("!");
            boolean on = axes.contains(negate ? c.substring(1) : c);
            if (negate == on) return false;
        }
        return true;
    }

    private record Entry(double order, int seq, PromptFragment fragment) {}

    private static final Comparator<Entry> ENTRY_ORDER =
        Comparator.comparingDouble(Entry::order).thenComparingInt(Entry::seq);

    /** 검증기용 정적 배치 — 코드 조건·설정 조건을 모두 참으로 보고(켜진 블록만) 적용기와 같은 순서로 놓는다. */
    record Placed(String id, String group, String sep, boolean added) {}

    static List<Placed> layout(ModeDef def, PromptLabConfig cfg) {
        List<PromptFragment> stub = new ArrayList<>();
        for (BlockDef b : def.blocks()) stub.add(new PromptFragment(b.id(), b.kind(), b.group(), b.sep(), "x"));
        PromptLabConfig noConditions = new PromptLabConfig(stripConditions(cfg.blocks()), stripAddedConditions(cfg.added()), null, null);
        Set<String> added = new HashSet<>();
        for (AddedBlock a : cfg.added()) if (a != null) added.add(a.id());
        List<Placed> out = new ArrayList<>();
        for (PromptFragment f : apply(def.mode(), stub, Set.of(), noConditions, id -> Map.of()))
            out.add(new Placed(f.id(), f.group(), f.sep(), added.contains(f.id())));
        return out;
    }

    private static Map<String, BlockOverride> stripConditions(Map<String, BlockOverride> blocks) {
        Map<String, BlockOverride> m = new LinkedHashMap<>();
        blocks.forEach((id, o) -> m.put(id, new BlockOverride(o.enabled(), o.group(), o.order(), o.sep(), null, null)));
        return m;
    }

    private static List<AddedBlock> stripAddedConditions(List<AddedBlock> added) {
        List<AddedBlock> l = new ArrayList<>();
        for (AddedBlock a : added) l.add(new AddedBlock(a.id(), a.enabled(), a.group(), a.order(), a.sep(), "x", null));
        return l;
    }
}
