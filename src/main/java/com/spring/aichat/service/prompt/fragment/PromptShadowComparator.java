package com.spring.aichat.service.prompt.fragment;

import com.spring.aichat.domain.character.Character;
import com.spring.aichat.domain.chat.ChatRoom;
import com.spring.aichat.domain.user.User;
import com.spring.aichat.service.prompt.CharacterPromptAssembler;
import com.spring.aichat.service.prompt.StoryDirectorPromptAssemblerV2;
import com.spring.aichat.service.prompt.TheaterPromptAssembler;
import com.spring.aichat.service.prompt.legacy.LegacyCharacterPromptAssembler;
import com.spring.aichat.service.prompt.legacy.LegacyStoryDirectorPromptAssemblerV2;
import com.spring.aichat.service.prompt.legacy.LegacyTheaterPromptAssembler;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

/**
 * [프롬프트 실험실 0d · docs/67 §5] 운영 섀도 대조 — 매 턴 조각 경로(현재 운영)와 동결 오라클(Legacy*)을
 * 같은 입력으로 함께 렌더해 불일치를 센다. 본문은 남기지 않는다(길이·해시·첫 차이 위치·조각 id만).
 *
 * <ul>
 *   <li><b>안전장치</b>: 불일치가 잡힌 턴에는 오라클 결과를 대신 돌려준다 → 0단계 동안 유저가 받는 프롬프트는
 *       리팩터 결함이 있어도 옛 코드와 같다. 오라클이 예외를 던지면 조각 경로 결과를 그대로 쓴다.</li>
 *   <li><b>불안정 판별</b>: 불일치 시 조각 경로를 한 번 더 렌더해 첫 렌더와 다르면 "unstable"(두 렌더 사이에 입력이
 *       바뀜 — now()·ORDER BY 없는 조회·비동기 쓰기)로 따로 센다. 같으면 "mismatched"(진짜 회귀 후보).</li>
 *   <li><b>비용 상한</b>: 렌더 소요 시간을 기록하고, 모드별 {@code max-compares}건을 채우면 그 모드는 자동 정지한다.
 *       어드민에서 재시작 없이 끄고 켤 수 있다.</li>
 * </ul>
 */
@Slf4j
@Component
public class PromptShadowComparator {

    private static final int MAX_RECENT = 50;

    private final LegacyCharacterPromptAssembler legacyV1;
    private final LegacyStoryDirectorPromptAssemblerV2 legacyV2;
    private final LegacyTheaterPromptAssembler legacyTheater;
    private final CharacterPromptAssembler liveV1;
    private final StoryDirectorPromptAssemblerV2 liveV2;
    private final TheaterPromptAssembler liveTheater;
    private final AtomicBoolean enabled;
    private final long maxCompares;

    private final Map<String, AtomicLong> compared = new ConcurrentHashMap<>();
    private final Map<String, AtomicLong> mismatched = new ConcurrentHashMap<>();
    private final Map<String, AtomicLong> unstable = new ConcurrentHashMap<>();
    private final Map<String, AtomicLong> errors = new ConcurrentHashMap<>();
    private final Map<String, AtomicLong> totalNanos = new ConcurrentHashMap<>();
    private final Map<String, AtomicLong> maxNanos = new ConcurrentHashMap<>();
    private final Deque<Map<String, Object>> recent = new ArrayDeque<>();
    private volatile LocalDateTime startedAt = LocalDateTime.now();
    /** [프롬프트 실험실 1단계 수리 · 리뷰 중-2] 기동 이후 누적(어드민 재시작·끄고 켜기로 지워지지 않는다) — 저장 게이트 경고용. */
    private final Map<String, AtomicLong> bootCompared = new ConcurrentHashMap<>();
    private final Map<String, AtomicLong> bootMismatched = new ConcurrentHashMap<>();
    private final Map<String, AtomicLong> bootUnstable = new ConcurrentHashMap<>();
    private final Map<String, AtomicLong> bootErrors = new ConcurrentHashMap<>();
    private final LocalDateTime bootAt = LocalDateTime.now();

    public PromptShadowComparator(LegacyCharacterPromptAssembler legacyV1,
                                  LegacyStoryDirectorPromptAssemblerV2 legacyV2,
                                  LegacyTheaterPromptAssembler legacyTheater,
                                  CharacterPromptAssembler liveV1,
                                  StoryDirectorPromptAssemblerV2 liveV2,
                                  TheaterPromptAssembler liveTheater,
                                  @Value("${prompt-lab.shadow.enabled:true}") boolean enabled,
                                  @Value("${prompt-lab.shadow.max-compares:20000}") long maxCompares) {
        this.legacyV1 = legacyV1;
        this.legacyV2 = legacyV2;
        this.legacyTheater = legacyTheater;
        this.liveV1 = liveV1;
        this.liveV2 = liveV2;
        this.liveTheater = liveTheater;
        this.enabled = new AtomicBoolean(enabled);
        this.maxCompares = maxCompares;
        log.info("🪞 [PROMPT-SHADOW] 운영 섀도 대조 {} (모드별 상한 {}건)", enabled ? "켜짐" : "꺼짐", maxCompares);
    }

    // ━━━━━━━━━━ 모드별 진입점 — 반환값을 실제 요청에 쓴다 ━━━━━━━━━━

    public CharacterPromptAssembler.SystemPromptPayload compareFree(Character character, ChatRoom room, User user,
            String longTermMemory, boolean secret, CharacterPromptAssembler.SystemPromptPayload current) {
        if (!active("FREE")) return current;
        Long roomId = room == null ? null : room.getId();
        long t0 = System.nanoTime();
        try {
            var legacy = legacyV1.assembleSystemPrompt(character, room, user, longTermMemory, secret);
            String[] l = {legacy.staticRules(), legacy.dynamicRules(), legacy.outputFormat()};
            String[] c = {current.staticRules(), current.dynamicRules(), current.outputFormat()};
            boolean same = Arrays.equals(l, c);
            if (!same) {
                Supplier<String[]> rerender = () -> {
                    var again = liveV1.assembleSystemPrompt(character, room, user, longTermMemory, secret);
                    return new String[]{again.staticRules(), again.dynamicRules(), again.outputFormat()};
                };
                Supplier<List<PromptFragment>> frags = () -> liveV1.fragments(character, room, user, longTermMemory, secret);
                recordMismatch("FREE", roomId, new String[]{"M1", "D", "O"}, l, c, rerender, frags);
            }
            done("FREE", same, System.nanoTime() - t0);
            return same ? current : new CharacterPromptAssembler.SystemPromptPayload(l[0], l[1], l[2]);
        } catch (Exception e) {
            error("FREE", roomId, e, System.nanoTime() - t0);
            return current;
        }
    }

    public StoryDirectorPromptAssemblerV2.SystemPromptPayload compareStory(ChatRoom room, User user, Long speakerId,
            String worldMemory, boolean secret, boolean openingMode, List<String> openThreads,
            StoryDirectorPromptAssemblerV2.SystemPromptPayload current) {
        if (!active("STORY")) return current;
        Long roomId = room == null ? null : room.getId();
        long t0 = System.nanoTime();
        try {
            var legacy = legacyV2.assemble(room, user, speakerId, worldMemory, secret, openingMode, openThreads);
            String[] l = {legacy.staticPart(), legacy.dynamicPart()};
            String[] c = {current.staticPart(), current.dynamicPart()};
            boolean same = Arrays.equals(l, c);
            if (!same) {
                Supplier<String[]> rerender = () -> {
                    var again = liveV2.assemble(room, user, speakerId, worldMemory, secret, openingMode, openThreads);
                    return new String[]{again.staticPart(), again.dynamicPart()};
                };
                Supplier<List<PromptFragment>> frags = () ->
                    liveV2.fragments(room, user, speakerId, worldMemory, secret, openingMode, openThreads);
                recordMismatch("STORY", roomId, new String[]{"M1", "M2"}, l, c, rerender, frags);
            }
            done("STORY", same, System.nanoTime() - t0);
            return same ? current : new StoryDirectorPromptAssemblerV2.SystemPromptPayload(l[0], l[1]);
        } catch (Exception e) {
            error("STORY", roomId, e, System.nanoTime() - t0);
            return current;
        }
    }

    public TheaterPromptAssembler.TheaterPromptPayload compareTheater(TheaterPromptAssembler.AssemblyContext ctx,
            TheaterPromptAssembler.TheaterPromptPayload current) {
        if (!active("THEATER")) return current;
        Long roomId = ctx.room() == null ? null : ctx.room().getId();
        long t0 = System.nanoTime();
        try {
            var legacyCtx = new LegacyTheaterPromptAssembler.AssemblyContext(
                ctx.room(), ctx.state(), ctx.world(), ctx.speakerHeroine(), ctx.allAffections(),
                ctx.rollingSummary(), ctx.chapterPlanHint(), ctx.branchContext(), ctx.targetSceneCount(),
                ctx.effectiveSecretMode(), ctx.injectedBranchLevel(), ctx.activeDirectorCommand());
            var legacy = legacyTheater.assembleBatchPrompt(legacyCtx);
            String[] l = {legacy.staticRules(), legacy.dynamicRules(), legacy.outputFormat()};
            String[] c = {current.staticRules(), current.dynamicRules(), current.outputFormat()};
            boolean same = Arrays.equals(l, c);
            if (!same) {
                Supplier<String[]> rerender = () -> {
                    var again = liveTheater.assembleBatchPrompt(ctx);
                    return new String[]{again.staticRules(), again.dynamicRules(), again.outputFormat()};
                };
                recordMismatch("THEATER", roomId, new String[]{"S", "D", "O"}, l, c, rerender,
                    () -> liveTheater.fragments(ctx));
            }
            done("THEATER", same, System.nanoTime() - t0);
            return same ? current : new TheaterPromptAssembler.TheaterPromptPayload(l[0], l[1], l[2]);
        } catch (Exception e) {
            error("THEATER", roomId, e, System.nanoTime() - t0);
            return current;
        }
    }

    // ━━━━━━━━━━ 어드민 제어 ━━━━━━━━━━

    public synchronized Map<String, Object> snapshot() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("enabled", enabled.get());
        out.put("maxComparesPerMode", maxCompares);
        out.put("since", startedAt.toString());
        for (String mode : List.of("FREE", "STORY", "THEATER")) {
            long n = count(compared, mode);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("compared", n);
            m.put("mismatched", count(mismatched, mode));
            m.put("unstable", count(unstable, mode));
            m.put("errors", count(errors, mode));
            m.put("avgMs", n == 0 ? 0 : Math.round(count(totalNanos, mode) / (double) n / 1_000_000 * 100) / 100.0);
            m.put("maxMs", Math.round(count(maxNanos, mode) / 1_000_000.0 * 100) / 100.0);
            m.put("stoppedByLimit", n >= maxCompares);
            out.put(mode, m);
        }
        out.put("recent", new ArrayList<>(recent));
        Map<String, Object> boot = new LinkedHashMap<>();
        for (String mode : List.of("FREE", "STORY", "THEATER")) boot.put(mode, sinceBoot(mode));
        out.put("sinceBoot", boot);
        return out;
    }

    /**
     * 기동 이후 누적 대조 수(끄고 켜도 0으로 돌아가지 않는다). 키: compared·mismatched·unstable·errors·since.
     * 실험실 라이브 버전이 있는 모드는 그 턴을 대조하지 않으므로 compared가 늘지 않는다.
     */
    public Map<String, Object> sinceBoot(String mode) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("compared", count(bootCompared, mode));
        m.put("mismatched", count(bootMismatched, mode));
        m.put("unstable", count(bootUnstable, mode));
        m.put("errors", count(bootErrors, mode));
        m.put("since", bootAt.toString());
        return m;
    }

    /** 재시작 없이 켜고 끈다. 다시 켜면 집계를 0부터 새로 시작한다. */
    public synchronized Map<String, Object> setEnabled(boolean on) {
        if (on && !enabled.get()) {
            List.of(compared, mismatched, unstable, errors, totalNanos, maxNanos).forEach(Map::clear);
            recent.clear();
            startedAt = LocalDateTime.now();
        }
        enabled.set(on);
        log.info("🪞 [PROMPT-SHADOW] 어드민이 섀도 대조를 {}", on ? "켰습니다" : "껐습니다");
        return snapshot();
    }

    // ━━━━━━━━━━ 내부 ━━━━━━━━━━

    private boolean active(String mode) {
        return enabled.get() && count(compared, mode) < maxCompares;
    }

    private void recordMismatch(String mode, Long roomId, String[] parts, String[] legacy, String[] current,
                                Supplier<String[]> rerender, Supplier<List<PromptFragment>> fragments) {
        boolean isUnstable;
        try {
            isUnstable = !Arrays.equals(current, rerender.get());
        } catch (Exception e) {
            isUnstable = true;
        }
        (isUnstable ? unstable : mismatched).computeIfAbsent(mode, k -> new AtomicLong()).incrementAndGet();
        (isUnstable ? bootUnstable : bootMismatched).computeIfAbsent(mode, k -> new AtomicLong()).incrementAndGet();
        List<PromptFragment> frags = null;
        if (fragments != null) {
            try { frags = fragments.get(); } catch (Exception ignored) { /* 조각 id 없이 기록 */ }
        }
        for (int i = 0; i < parts.length; i++) {
            if (Objects.equals(legacy[i], current[i])) continue;
            int at = firstDiff(legacy[i], current[i]);
            Map<String, Object> rec = new LinkedHashMap<>();
            rec.put("at", LocalDateTime.now().toString());
            rec.put("mode", mode);
            rec.put("part", parts[i]);
            rec.put("kind", isUnstable ? "unstable" : "mismatch");
            rec.put("roomId", roomId);
            rec.put("firstDiffAt", at);
            rec.put("fragmentId", frags == null ? null : fragmentAt(frags, parts[i], at));
            rec.put("legacyLen", legacy[i] == null ? -1 : legacy[i].length());
            rec.put("currentLen", current[i] == null ? -1 : current[i].length());
            rec.put("legacyHash", hash(legacy[i]));
            rec.put("currentHash", hash(current[i]));
            synchronized (this) {
                recent.addFirst(rec);
                while (recent.size() > MAX_RECENT) recent.removeLast();
            }
            log.warn("🪞 [PROMPT-SHADOW] {} mode={} part={} fragment={} roomId={} firstDiffAt={} — 이번 턴은 오라클 결과로 대체",
                rec.get("kind"), mode, parts[i], rec.get("fragmentId"), roomId, at);
        }
    }

    /** 조각 경로 결과에서 offset 위치를 품은 조각 id (구분자 위치면 그 뒤 조각). */
    static String fragmentAt(List<PromptFragment> fragments, String group, int offset) {
        int pos = 0;
        boolean first = true;
        String last = null;
        for (PromptFragment f : fragments) {
            if (!group.equals(f.group()) || !f.present()) continue;
            int len = (first || f.sep() == null ? 0 : f.sep().length()) + f.text().length();
            if (offset < pos + len) return f.id();
            pos += len;
            last = f.id();
            first = false;
        }
        return last;
    }

    private void done(String mode, boolean same, long nanos) {
        long n = compared.computeIfAbsent(mode, k -> new AtomicLong()).incrementAndGet();
        bootCompared.computeIfAbsent(mode, k -> new AtomicLong()).incrementAndGet();
        totalNanos.computeIfAbsent(mode, k -> new AtomicLong()).addAndGet(nanos);
        maxNanos.computeIfAbsent(mode, k -> new AtomicLong()).accumulateAndGet(nanos, Math::max);
        if (n % 500 == 0 || n == maxCompares) {
            log.info("🪞 [PROMPT-SHADOW] {} 누적 대조 {}건 · 불일치 {} · 불안정 {} · 오류 {}{}",
                mode, n, count(mismatched, mode), count(unstable, mode), count(errors, mode),
                n == maxCompares ? " — 상한 도달, 이 모드 섀도 정지" : "");
        }
    }

    private void error(String mode, Long roomId, Exception e, long nanos) {
        errors.computeIfAbsent(mode, k -> new AtomicLong()).incrementAndGet();
        compared.computeIfAbsent(mode, k -> new AtomicLong()).incrementAndGet();
        bootErrors.computeIfAbsent(mode, k -> new AtomicLong()).incrementAndGet();
        bootCompared.computeIfAbsent(mode, k -> new AtomicLong()).incrementAndGet();
        totalNanos.computeIfAbsent(mode, k -> new AtomicLong()).addAndGet(nanos);
        log.warn("🪞 [PROMPT-SHADOW] 대조 실패(턴에는 영향 없음) mode={} roomId={} | {}", mode, roomId, e.toString());
    }

    private static long count(Map<String, AtomicLong> m, String mode) {
        AtomicLong v = m.get(mode);
        return v == null ? 0 : v.get();
    }

    static int firstDiff(String a, String b) {
        if (a == null || b == null) return 0;
        int n = Math.min(a.length(), b.length());
        for (int i = 0; i < n; i++) if (a.charAt(i) != b.charAt(i)) return i;
        return n;
    }

    private static String hash(String s) {
        if (s == null) return "null";
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(d).substring(0, 12);
        } catch (Exception e) {
            return "?";
        }
    }
}
