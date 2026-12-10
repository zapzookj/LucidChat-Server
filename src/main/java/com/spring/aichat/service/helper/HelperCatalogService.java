package com.spring.aichat.service.helper;

import com.spring.aichat.domain.character.Character;
import com.spring.aichat.domain.character.CharacterRepository;
import com.spring.aichat.domain.chat.ChatRoomRepository;
import com.spring.aichat.domain.user.User;
import com.spring.aichat.domain.user.UserRepository;
import com.spring.aichat.security.PromptInjectionGuard;
import com.spring.aichat.service.moderation.ModerationEventService;
import com.spring.aichat.service.ugc.UgcModerationService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

/**
 * 도우미 추천 카탈로그 — docs/69 §3-2 {@code search_characters}·{@code list_taste_tags}·{@code get_character_detail}.
 *
 * <p>후보 풀 = 홈 피드와 같은 조건(공식 비숨김 + 공개 UGC 최신 60명, {@code LobbyService.getHomeFeed}). 10분 스냅샷.
 * 스냅샷을 만들 때 UGC 필드를 §4-6대로 자르고 정화한다 — 인젝션 의심 캐릭터는 <b>후보에서 빠진다</b>.
 *
 * <p>DB 접근은 자체 트랜잭션(TransactionTemplate) — 도우미 턴은 요청 스레드가 아니라 전용 워커에서 돈다(OSIV 함정 회피).
 */
@Slf4j
@Service
public class HelperCatalogService {

    static final int FEED_UGC_LIMIT = 60;
    private static final long SNAPSHOT_TTL_MS = 10 * 60 * 1000L;

    /** 카탈로그 한 줄 — 모델에게 나가는 필드는 {@link #toModelView}에서 다시 고른다. */
    public record Candidate(
        Long id, String name, String tagline, String role, List<String> moodTags, String likes, String hobby,
        String difficulty, String gender, String source, boolean storyAvailable, String creatorNickname,
        String worldName, String thumbnailUrl, String defaultImageUrl, boolean secretEligible, String popularity,
        long roomCount
    ) {
        boolean official() {
            return "OFFICIAL".equals(source);
        }
    }

    public record SearchQuery(List<String> tags, String gender, List<String> difficulty, String source,
                              boolean storyOnly, Set<Long> excludeIds, int limit, boolean secretEligibleOnly) {}

    private record Snapshot(long builtAt, Map<Long, Candidate> byId, List<Candidate> ordered) {}

    private final CharacterRepository characterRepository;
    private final ChatRoomRepository chatRoomRepository;
    private final UserRepository userRepository;
    private final PromptInjectionGuard guard;
    private final HelperSanitizer sanitizer;
    private final ModerationEventService moderationEventService;
    private final HelperStatsService stats;
    private final TransactionTemplate readTx;

    private volatile Snapshot snapshot;
    /** 같은 캐릭터 인젝션을 10분마다 재기록하지 않게 */
    private final Set<Long> reportedInjection = ConcurrentHashMap.newKeySet();

    public HelperCatalogService(CharacterRepository characterRepository, ChatRoomRepository chatRoomRepository,
                                UserRepository userRepository, PromptInjectionGuard guard, HelperSanitizer sanitizer,
                                ModerationEventService moderationEventService, HelperStatsService stats,
                                PlatformTransactionManager txManager) {
        this.characterRepository = characterRepository;
        this.chatRoomRepository = chatRoomRepository;
        this.userRepository = userRepository;
        this.guard = guard;
        this.sanitizer = sanitizer;
        this.moderationEventService = moderationEventService;
        this.stats = stats;
        this.readTx = new TransactionTemplate(txManager);
        this.readTx.setReadOnly(true);
    }

    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
    //  스냅샷
    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━

    Snapshot snapshot() {
        Snapshot s = snapshot;
        if (s != null && System.currentTimeMillis() - s.builtAt() < SNAPSHOT_TTL_MS) return s;
        synchronized (this) {
            s = snapshot;
            if (s != null && System.currentTimeMillis() - s.builtAt() < SNAPSHOT_TTL_MS) return s;
            Snapshot built = readTx.execute(st -> build());
            snapshot = built;
            return built;
        }
    }

    private Snapshot build() {
        List<Character> all = characterRepository.findAll();
        List<Character> officials = all.stream()
            .filter(c -> !c.isUgc()).filter(c -> !c.isHidden())
            .sorted(Comparator.comparing(Character::getId)).toList();
        List<Character> publicUgc = all.stream()
            .filter(Character::isUgc).filter(c -> !c.isHidden())
            .filter(c -> c.getVisibility() != null && c.getVisibility().isPubliclyVisible())
            .sorted(Comparator.comparing(Character::getId).reversed())
            .limit(FEED_UGC_LIMIT).toList();

        Set<Long> ownerIds = publicUgc.stream().map(Character::getOwnerUserId).filter(Objects::nonNull)
            .collect(Collectors.toSet());
        Map<Long, String> nickByOwner = new HashMap<>();
        for (User u : userRepository.findAllById(ownerIds)) {
            nickByOwner.put(u.getId(), guard.sanitizeNickname(u.getNickname()));
        }

        Map<Long, Long> rooms = new HashMap<>();
        for (Object[] row : chatRoomRepository.countRoomsGroupByCharacter()) {
            rooms.put(((Number) row[0]).longValue(), ((Number) row[1]).longValue());
        }

        List<Candidate> out = new ArrayList<>();
        for (Character c : officials) out.add(toCandidate(c, null, rooms));
        for (Character c : publicUgc) {
            Candidate cand = toCandidate(c, nickByOwner.getOrDefault(c.getOwnerUserId(), "크리에이터"), rooms);
            if (cand != null) out.add(cand);
        }
        assignPopularity(out);
        Map<Long, Candidate> byId = new LinkedHashMap<>();
        for (Candidate c : out) byId.put(c.id(), c);
        log.info("🧭 [HELPER] 카탈로그 스냅샷 | 공식={} 공개UGC={} 후보={}", officials.size(), publicUgc.size(), byId.size());
        return new Snapshot(System.currentTimeMillis(), byId, List.copyOf(byId.values()));
    }

    /** UGC면 §4-6 정화. 인젝션 의심이면 null(후보 제외). */
    private Candidate toCandidate(Character c, String creatorNickname, Map<Long, Long> rooms) {
        boolean ugc = c.isUgc();
        String name = HelperSanitizer.clip(c.getName(), 20);
        String tagline = HelperSanitizer.clip(c.getTagline(), 100);
        String role = HelperSanitizer.clip(c.getEffectiveRole(), 40);
        String likes = HelperSanitizer.clip(c.getLikes(), 40);
        String hobby = HelperSanitizer.clip(c.getHobby(), 40);
        List<String> tags = parseTags(c.getMoodTags());
        if (ugc) {
            List<String> fields = new ArrayList<>(Arrays.asList(name, tagline, role, likes, hobby));
            fields.addAll(tags);
            for (String f : fields) {
                String hit = sanitizer.injectionHit(f);
                if (hit != null) {
                    if (reportedInjection.add(c.getId())) {
                        log.warn("🧭 [HELPER] UGC 소개문 인젝션 의심 — 후보 제외 | characterId={} pattern={}", c.getId(), hit);
                        moderationEventService.recordInjection(c.getOwnerUserId(), null, null, "HELPER_TOOL",
                            "CRITICAL", hit, "characterId=" + c.getId() + " field=" + f);
                        stats.incr(HelperStatsService.INJECTION_FLAG);
                    }
                    return null;
                }
            }
        }
        String worldName = c.getWorldId() != null ? c.getWorldId().getDisplayName() : null;
        boolean secretEligible = c.isSecretEligible()
            && (c.getAge() == null || c.getAge() >= UgcModerationService.MIN_CHARACTER_AGE);
        return new Candidate(c.getId(), name, tagline, role, tags, likes, hobby,
            c.getDifficultyOrDefault().name(), c.getGenderOrDefault().name(), ugc ? "UGC" : "OFFICIAL",
            c.isStoryAvailable(), ugc ? creatorNickname : null, worldName, c.getThumbnailUrl(), c.getDefaultImageUrl(),
            secretEligible, null, rooms.getOrDefault(c.getId(), 0L));
    }

    static List<String> parseTags(String csv) {
        if (csv == null || csv.isBlank()) return List.of();
        List<String> out = new ArrayList<>();
        for (String t : csv.split("[,，#]")) {
            String v = HelperSanitizer.clip(t, 20);
            if (v != null && !out.contains(v)) out.add(v);
            if (out.size() >= 5) break;
        }
        return List.copyOf(out);
    }

    /**
     * popularity 구간(§9-4 미결정 — 경계값은 1주 로그 후 조정): 방 0개 = NEW, 나머지는 방 수 순위의
     * 상위 20% HIGH · 다음 40% MID · 나머지 LOW.
     */
    static void assignPopularity(List<Candidate> list) {
        List<Candidate> withRooms = list.stream().filter(c -> c.roomCount() > 0)
            .sorted(Comparator.comparingLong(Candidate::roomCount).reversed()).toList();
        Map<Long, String> bucket = new HashMap<>();
        int n = withRooms.size();
        for (int i = 0; i < n; i++) {
            double rank = (double) i / n;
            bucket.put(withRooms.get(i).id(), rank < 0.2 ? "HIGH" : rank < 0.6 ? "MID" : "LOW");
        }
        for (int i = 0; i < list.size(); i++) {
            Candidate c = list.get(i);
            list.set(i, new Candidate(c.id(), c.name(), c.tagline(), c.role(), c.moodTags(), c.likes(), c.hobby(),
                c.difficulty(), c.gender(), c.source(), c.storyAvailable(), c.creatorNickname(), c.worldName(),
                c.thumbnailUrl(), c.defaultImageUrl(), c.secretEligible(), bucket.getOrDefault(c.id(), "NEW"),
                c.roomCount()));
        }
    }

    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
    //  조회 도구 구현
    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━

    public List<Candidate> search(SearchQuery q) {
        return search(snapshot().ordered(), q);
    }

    /**
     * 점수: moodTags 부분 일치 3 > tagline·role·name 2 > likes·hobby 1(공식만). 공식 가중(D-13) +0.5.
     * 동점은 popularity(HIGH>MID>LOW>NEW) → id. 태그가 비었으면 필터만 걸고 인기순.
     */
    static List<Candidate> search(List<Candidate> pool, SearchQuery q) {
        List<String> terms = normalizeTerms(q.tags());
        int limit = Math.max(1, Math.min(q.limit() <= 0 ? 6 : q.limit(), 8));
        record Scored(Candidate c, double score) {}
        List<Scored> scored = new ArrayList<>();
        for (Candidate c : pool) {
            if (q.secretEligibleOnly() && !c.secretEligible()) continue;
            if (q.excludeIds() != null && q.excludeIds().contains(c.id())) continue;
            if (q.gender() != null && !"ANY".equalsIgnoreCase(q.gender()) && !q.gender().equalsIgnoreCase(c.gender())) continue;
            if (q.source() != null && !"ANY".equalsIgnoreCase(q.source()) && !q.source().equalsIgnoreCase(c.source())) continue;
            if (q.difficulty() != null && !q.difficulty().isEmpty()
                && q.difficulty().stream().noneMatch(d -> d.equalsIgnoreCase(c.difficulty()))) continue;
            if (q.storyOnly() && !c.storyAvailable()) continue;
            double s = 0;
            for (String t : terms) {
                if (c.moodTags().stream().anyMatch(tag -> partial(tag, t))) s += 3;
                if (contains(c.tagline(), t) || contains(c.role(), t) || contains(c.name(), t)) s += 2;
                if (c.official() && (contains(c.likes(), t) || contains(c.hobby(), t))) s += 1;
            }
            if (!terms.isEmpty() && s == 0) continue;
            if (c.official()) s += 0.5;
            scored.add(new Scored(c, s));
        }
        scored.sort(Comparator.comparingDouble(Scored::score).reversed()
            .thenComparing(sc -> popRank(sc.c().popularity()))
            .thenComparing(sc -> sc.c().id()));
        return scored.stream().limit(limit).map(Scored::c).toList();
    }

    private static int popRank(String p) {
        return switch (p == null ? "" : p) {
            case "HIGH" -> 0;
            case "MID" -> 1;
            case "LOW" -> 2;
            default -> 3;
        };
    }

    static List<String> normalizeTerms(Collection<String> tags) {
        if (tags == null) return List.of();
        List<String> out = new ArrayList<>();
        for (String t : tags) {
            if (t == null) continue;
            String v = t.replace("#", "").trim().toLowerCase(Locale.ROOT);
            if (!v.isEmpty() && v.length() <= 20 && !out.contains(v)) out.add(v);
            if (out.size() >= 5) break;
        }
        return out;
    }

    /** 태그 부분 일치 — 한 글자 질의는 정확 일치만(“남”이 전부에 걸리지 않게). */
    static boolean partial(String tag, String term) {
        if (tag == null) return false;
        String a = tag.toLowerCase(Locale.ROOT);
        if (a.equals(term)) return true;
        if (term.length() < 2 || a.length() < 2) return false;
        return a.contains(term) || term.contains(a);
    }

    private static boolean contains(String field, String term) {
        return field != null && term.length() >= 2 && field.toLowerCase(Locale.ROOT).contains(term);
    }

    public List<Map<String, Object>> tasteTags(String source) {
        Map<String, Integer> counts = new HashMap<>();
        for (Candidate c : snapshot().ordered()) {
            if (source != null && !"ANY".equalsIgnoreCase(source) && !source.equalsIgnoreCase(c.source())) continue;
            for (String t : c.moodTags()) counts.merge(t, 1, Integer::sum);
        }
        return counts.entrySet().stream()
            .sorted(Map.Entry.<String, Integer>comparingByValue().reversed().thenComparing(Map.Entry.comparingByKey()))
            .limit(60)
            .map(e -> {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("tag", e.getKey());
                m.put("count", e.getValue());
                return m;
            }).toList();
    }

    public Candidate get(Long id) {
        return id == null ? null : snapshot().byId().get(id);
    }

    /** 검색 결과 → 모델에게 보이는 필드(§3-2). secretEligible·썸네일은 넘기지 않는다. */
    public static Map<String, Object> toModelView(Candidate c, boolean detail) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", c.id());
        m.put("name", c.name());
        m.put("tagline", c.tagline());
        m.put("moodTags", c.moodTags());
        m.put("difficulty", c.difficulty());
        m.put("gender", c.gender());
        m.put("source", c.source());
        m.put("storyAvailable", c.storyAvailable());
        if (c.creatorNickname() != null) m.put("creatorNickname", c.creatorNickname());
        m.put("popularity", c.popularity());
        if (detail) {
            m.put("role", c.role());
            if (c.worldName() != null) m.put("worldName", c.worldName());
            if (c.likes() != null) m.put("likes", c.likes());
            if (c.hobby() != null) m.put("hobby", c.hobby());
        }
        return m;
    }

    /** UGC 유래 문자열(복창형 인젝션 감시 §4-6 '감시'용) — 30자 이상만. */
    public static Set<String> ugcEchoProbes(Collection<Candidate> shown) {
        Set<String> out = new HashSet<>();
        for (Candidate c : shown) {
            if (c.official()) continue;
            if (c.tagline() != null && c.tagline().length() >= 30) out.add(c.tagline().substring(0, 30));
        }
        return out;
    }

    /** 테스트용 — 스냅샷 강제 무효화. */
    void invalidate() {
        snapshot = null;
    }
}
