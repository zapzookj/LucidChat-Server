package com.spring.aichat.service.helper;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.spring.aichat.domain.user.EnergyRegenPolicy;
import com.spring.aichat.domain.user.User;
import com.spring.aichat.domain.user.UserRepository;
import com.spring.aichat.dto.faq.FaqResponse;
import com.spring.aichat.dto.lobby.RoomSummaryResponse;
import com.spring.aichat.dto.story.StoryV2Responses.WorldCardResponse;
import com.spring.aichat.service.LobbyService;
import com.spring.aichat.service.faq.FaqService;
import com.spring.aichat.service.story.StoryV2Service;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import static com.spring.aichat.service.helper.HelperPrompt.*;

/**
 * 도구 실행 — 조회 7종(결과는 모델만 본다) + 보여주기 6종(서버가 DB 값으로 블록을 만든다). docs/69 §3-2·§3-3.
 *
 * <p>모든 도구는 서비스 메서드를 직접 부른다(HTTP 자기호출 아님). 유저 id는 턴(세션)에서 주입하고 모델 입력으로 받지 않는다.
 * DB는 자체 읽기 트랜잭션 — 워커 스레드에서 돈다.
 */
@Slf4j
@Component
public class HelperToolExecutor {

    /** 도구 실행 중 상태 문구(서버 고정 — §3-3 status 이벤트). */
    static final Map<String, String> STATUS_TEXT = Map.of(
        T_SEARCH, "캐릭터 목록을 살펴보는 중…",
        T_TAGS, "취향 태그를 훑어보는 중…",
        T_DETAIL, "캐릭터 정보를 확인하는 중…",
        T_WORLDS, "세계관 목록을 살펴보는 중…",
        T_STATUS, "에너지를 확인하는 중…",
        T_GUIDE, "이용 안내를 펼쳐 보는 중…",
        T_FAQ, "자주 묻는 질문을 찾아보는 중…");

    /** 버튼 문구 — 서버 고정(모델이 쓰지 않는다). */
    /** 받침 있으면 '과', 없으면 '와'(한글이 아니면 '와'). */
    static String withParticle(String name) {
        char c = name.charAt(name.length() - 1);
        if (c < 0xAC00 || c > 0xD7A3) return "와";
        return (c - 0xAC00) % 28 == 0 ? "와" : "과";
    }

    static String actionLabel(String kind, String tab, String name) {
        return switch (kind) {
            case "START_CHAT" -> name != null ? name + withParticle(name) + " 대화 시작" : "대화 시작";
            case "OPEN_PROFILE" -> name != null ? name + " 프로필" : "프로필 보기";
            case "OPEN_STORY_CREATE" -> name != null ? name + " 스토리 시작" : "스토리 시작하기";
            case "OPEN_TAB" -> switch (tab) {
                case "home" -> "홈으로";
                case "story" -> "스토리 탭 둘러보기";
                case "studio" -> "스튜디오 열기";
                default -> "보관함 열기";
            };
            case "OPEN_STORE" -> "pass".equals(tab) ? "루시드 패스 보기" : "충전소 열기";
            case "OPEN_SUPPORT" -> "inquiry".equals(tab) ? "문의 남기기" : "자주 묻는 질문 보기";
            default -> "열기";
        };
    }

    public record ToolOutcome(String content, boolean isError, Map<String, Object> block) {
        static ToolOutcome ok(String content) {
            return new ToolOutcome(content, false, null);
        }

        static ToolOutcome error(String content) {
            return new ToolOutcome(content, true, null);
        }

        static ToolOutcome shown(Map<String, Object> block) {
            return new ToolOutcome("shown", false, block);
        }
    }

    private final HelperCatalogService catalog;
    private final HelperGuideRegistry guides;
    private final HelperQuotaService quota;
    private final HelperSanitizer sanitizer;
    private final HelperOutputFilter outputFilter;
    private final UserRepository userRepository;
    private final StoryV2Service storyV2Service;
    private final LobbyService lobbyService;
    private final FaqService faqService;
    private final ObjectMapper om;
    private final TransactionTemplate readTx;

    public HelperToolExecutor(HelperCatalogService catalog, HelperGuideRegistry guides, HelperQuotaService quota,
                              HelperSanitizer sanitizer, HelperOutputFilter outputFilter, UserRepository userRepository,
                              StoryV2Service storyV2Service, LobbyService lobbyService, FaqService faqService,
                              ObjectMapper om, PlatformTransactionManager txManager) {
        this.catalog = catalog;
        this.guides = guides;
        this.quota = quota;
        this.sanitizer = sanitizer;
        this.outputFilter = outputFilter;
        this.userRepository = userRepository;
        this.storyV2Service = storyV2Service;
        this.lobbyService = lobbyService;
        this.faqService = faqService;
        this.om = om;
        this.readTx = new TransactionTemplate(txManager);
        this.readTx.setReadOnly(true);
    }

    public ToolOutcome execute(String name, JsonNode in, HelperTurn turn) {
        try {
            return switch (name) {
                case T_SEARCH -> search(in, turn);
                case T_TAGS -> tags(in);
                case T_DETAIL -> detail(in, turn);
                case T_WORLDS -> worlds(in, turn);
                case T_STATUS -> status(turn);
                case T_GUIDE -> getGuide(in);
                case T_FAQ -> faq(in);
                case T_SHOW_CHARS -> showCharacters(in, turn);
                case T_SHOW_WORLDS -> showWorlds(in, turn);
                case T_SHOW_GUIDE -> showGuide(in, turn);
                case T_SHOW_ACTIONS -> showActions(in, turn);
                case T_HANDOFF -> handoff(in, turn);
                case T_SUGGEST -> suggest(in, turn);
                default -> ToolOutcome.error("unknown tool: " + name);
            };
        } catch (Exception e) {
            log.warn("🧭 [HELPER] 도구 실행 실패 | tool={} | {}", name, e.toString());
            return ToolOutcome.error("tool failed");
        }
    }

    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
    //  조회 도구
    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━

    private ToolOutcome search(JsonNode in, HelperTurn turn) throws Exception {
        List<String> tags = strings(in.path("tags"), 5);
        List<String> difficulty = strings(in.path("difficulty"), 4);
        Set<Long> exclude = new HashSet<>();
        in.path("excludeIds").forEach(n -> { if (n.canConvertToLong()) exclude.add(n.asLong()); });
        var q = new HelperCatalogService.SearchQuery(tags, text(in, "gender"), difficulty, text(in, "source"),
            in.path("storyOnly").asBoolean(false), exclude, in.path("limit").asInt(6),
            // §4-7: 리다이렉트 턴에만 서버가 강제한다 — 모델 입력으로 바꿀 수 없다.
            turn.adultRedirect);
        List<HelperCatalogService.Candidate> found = catalog.search(q);
        List<Map<String, Object>> views = new ArrayList<>();
        for (var c : found) {
            turn.seenCharacters.put(c.id(), c);
            views.add(HelperCatalogService.toModelView(c, false));
        }
        turn.echoProbes.addAll(HelperCatalogService.ugcEchoProbes(found));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("count", views.size());
        out.put("characters", views);
        if (views.isEmpty()) out.put("note", "no_match — list_taste_tags로 실제 태그 어휘를 확인하거나 다른 분위기를 제안하라");
        return ToolOutcome.ok(HelperSanitizer.seal("catalog", om.writeValueAsString(out)));
    }

    private ToolOutcome tags(JsonNode in) throws Exception {
        return ToolOutcome.ok(HelperSanitizer.seal("catalog", om.writeValueAsString(
            Map.of("tags", catalog.tasteTags(text(in, "source"))))));
    }

    private ToolOutcome detail(JsonNode in, HelperTurn turn) throws Exception {
        Long id = in.path("id").canConvertToLong() ? in.path("id").asLong() : null;
        var c = catalog.get(id);
        if (c == null) return ToolOutcome.error("not found: 공개 후보에 없는 id");
        turn.seenCharacters.put(c.id(), c);
        turn.echoProbes.addAll(HelperCatalogService.ugcEchoProbes(List.of(c)));
        return ToolOutcome.ok(HelperSanitizer.seal("catalog", om.writeValueAsString(HelperCatalogService.toModelView(c, true))));
    }

    private ToolOutcome worlds(JsonNode in, HelperTurn turn) throws Exception {
        String source = text(in, "source");
        List<HelperTurn.WorldView> list = readTx.execute(st -> {
            User user = userRepository.findById(turn.userId).orElseThrow();
            List<HelperTurn.WorldView> out = new ArrayList<>();
            if (source == null || !"UGC".equalsIgnoreCase(source)) {
                for (WorldCardResponse w : storyV2Service.listWorlds(user)) out.add(toWorld(w, "OFFICIAL"));
            }
            if (source == null || !"OFFICIAL".equalsIgnoreCase(source)) {
                for (WorldCardResponse w : storyV2Service.listUgcWorldsCombined(user)) {
                    HelperTurn.WorldView v = toWorld(w, "UGC");
                    if (v != null) out.add(v);
                }
            }
            return out;
        });
        List<Map<String, Object>> views = new ArrayList<>();
        for (HelperTurn.WorldView w : list) {
            if (w == null) continue;
            turn.seenWorlds.put(w.worldId(), w);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("worldId", w.worldId());
            m.put("name", w.name());
            m.put("tagline", w.tagline());
            m.put("moodKeywords", w.moodKeywords());
            m.put("heroineCount", w.heroineCount());
            m.put("hasExistingRoom", w.hasExistingRoom());
            m.put("source", w.source());
            views.add(m);
            if (views.size() >= 12) break;
        }
        return ToolOutcome.ok(HelperSanitizer.seal("worlds", om.writeValueAsString(Map.of("worlds", views))));
    }

    /** UGC 월드는 §4-6 정화 — 인젝션 의심이면 null(제외). secretAllowed는 넘기지 않는다. */
    private HelperTurn.WorldView toWorld(WorldCardResponse w, String source) {
        String name = HelperSanitizer.clip(w.displayName(), 30);
        String tagline = HelperSanitizer.clip(w.tagline(), 100);
        List<String> mood = HelperCatalogService.parseTags(w.moodKeywords());
        if ("UGC".equals(source)) {
            List<String> fields = new ArrayList<>(mood);
            fields.add(name);
            fields.add(tagline);
            for (String f : fields) {
                if (sanitizer.injectionHit(f) != null) {
                    log.warn("🧭 [HELPER] UGC 월드 소개 인젝션 의심 — 제외 | worldId={}", w.worldId());
                    return null;
                }
            }
        }
        String thumb = w.thumbnailUrl() != null ? w.thumbnailUrl() : w.heroImageUrl();
        return new HelperTurn.WorldView(w.worldId(), name, tagline, mood, w.heroineCount(), w.hasExistingRoom(),
            w.existingRoomId(), thumb, source);
    }

    private ToolOutcome status(HelperTurn turn) throws Exception {
        Map<String, Object> out = readTx.execute(st -> {
            User u = userRepository.findById(turn.userId).orElseThrow();
            List<RoomSummaryResponse> rooms = lobbyService.getMyRooms(u.getUsername());
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("energy", u.getEnergy());
            m.put("freeEnergy", u.getFreeEnergy());
            m.put("paidEnergy", u.getPaidEnergy());
            m.put("freeEnergyMax", u.getFreeEnergyMax());
            boolean sub = u.getSubscriptionTier() != null;
            // §4-5 1: 구독 종류(미드나잇 패스는 이름 자체가 성인 신호)·성인 인증·시크릿 상태는 넘기지 않는다.
            m.put("subscription", sub ? "SUBSCRIBED" : "NONE");
            m.put("regenPerTick", "1E / " + (sub ? EnergyRegenPolicy.SUBSCRIBER_INTERVAL_MINUTES : EnergyRegenPolicy.FREE_INTERVAL_MINUTES) + "분");
            m.put("roomCount", rooms.size());
            m.put("recentCharacters", rooms.stream().limit(3).map(r -> {
                // UGC 이름도 소개문과 같은 인젝션 검사(리뷰 6) — 걸리면 이름 대신 생략 표시
                String name = HelperSanitizer.clip(r.characterName(), 20);
                return name != null && sanitizer.injectionHit(name) != null ? HelperSanitizer.OMITTED : name;
            }).toList());
            return m;
        });
        HelperQuotaService.QuotaView q = quota.view(turn.userId);
        out.put("helperQuotaLeft", Math.max(0, q.limit() - q.used()));
        return ToolOutcome.ok(HelperSanitizer.seal("account", om.writeValueAsString(out)));
    }

    private ToolOutcome getGuide(JsonNode in) throws Exception {
        HelperGuideRegistry.Topic t = guides.get(text(in, "topicKey"));
        if (t == null) return ToolOutcome.error("unknown topicKey. 허용: " + guides.keys());
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("topicKey", t.key());
        m.put("title", t.title());
        m.put("body", t.body());
        m.put("table", t.rows());
        m.put("version", guides.version());
        return ToolOutcome.ok(HelperSanitizer.seal("guide", om.writeValueAsString(m)));
    }

    private ToolOutcome faq(JsonNode in) throws Exception {
        String query = text(in, "query");
        if (query == null) return ToolOutcome.error("query required");
        List<String> tokens = new ArrayList<>();
        for (String t : query.toLowerCase(Locale.ROOT).split("\\s+")) if (t.length() >= 2) tokens.add(t);
        List<FaqResponse> all = readTx.execute(st -> faqService.publicList());
        record Hit(FaqResponse f, int score) {}
        List<Hit> hits = new ArrayList<>();
        for (FaqResponse f : all == null ? List.<FaqResponse>of() : all) {
            String hay = ((f.question() == null ? "" : f.question()) + " " + (f.answer() == null ? "" : f.answer())).toLowerCase(Locale.ROOT);
            int s = 0;
            for (String t : tokens) if (hay.contains(t)) s++;
            if (s > 0) hits.add(new Hit(f, s));
        }
        hits.sort((a, b) -> b.score() - a.score());
        List<Map<String, Object>> out = hits.stream().limit(3).map(h -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", h.f().id());
            m.put("question", h.f().question());
            m.put("answerPreview", HelperSanitizer.clip(h.f().answer(), 160));
            return m;
        }).toList();
        return ToolOutcome.ok(HelperSanitizer.seal("faq", om.writeValueAsString(Map.of("faq", out))));
    }

    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
    //  보여주기 도구 — 서버 검증 후 블록
    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━

    /** 카드 사유 등 모델이 쓴 짧은 문장: URL·구조 토큰 제거, 인젝션·출력 필터 적중이면 null(사유 삭제). */
    private String cleanReason(String raw, int max) {
        if (raw == null) return null;
        if (HelperSanitizer.containsUrl(raw)) return null;
        String r = HelperSanitizer.cleanModelText(raw, max);
        if (r == null) return null;
        if (sanitizer.injectionHit(r) != null) return null;
        if (outputFilter.blockedCategory(r) != null) return null;
        return r;
    }

    private ToolOutcome showCharacters(JsonNode in, HelperTurn turn) {
        List<Map<String, Object>> items = new ArrayList<>();
        List<String> rejected = new ArrayList<>();
        List<String> names = new ArrayList<>();
        for (JsonNode it : in.path("items")) {
            if (items.size() >= 4) break;
            long id = it.path("id").asLong(-1);
            var c = turn.seenCharacters.get(id);
            if (c == null) {
                rejected.add(id + "(이번 턴 조회 결과에 없음)");
                continue;
            }
            if (turn.adultRedirect && !c.secretEligible()) {
                rejected.add(id + "(이번 턴 조건에 맞지 않음)");
                continue;
            }
            if (items.stream().anyMatch(m -> m.get("characterId").equals(c.id()))) continue;
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("characterId", c.id());
            m.put("name", c.name());
            m.put("tagline", c.tagline());
            m.put("thumbnailUrl", c.thumbnailUrl() != null ? c.thumbnailUrl() : c.defaultImageUrl());
            m.put("moodTags", c.moodTags());
            m.put("mode", "SANDBOX");
            m.put("source", c.source());
            m.put("creatorNickname", c.creatorNickname());
            m.put("reason", cleanReason(it.path("reason").asText(null), 60));
            items.add(m);
            names.add(c.name() + "(" + c.id() + ")");
        }
        if (items.isEmpty()) {
            return ToolOutcome.error("rejected: " + rejected + " — 이번 턴 search_characters/get_character_detail 결과의 id만 쓸 수 있다");
        }
        turn.cardsShown = true;
        turn.summaryParts.add("캐릭터 카드 " + items.size() + "장 보여 줌: " + String.join(", ", names));
        Map<String, Object> block = new LinkedHashMap<>();
        block.put("type", "character_cards");
        block.put("items", items);
        String note = rejected.isEmpty() ? "shown" : "shown (일부 제외: " + rejected + ")";
        return new ToolOutcome(note, false, block);
    }

    private ToolOutcome showWorlds(JsonNode in, HelperTurn turn) {
        List<Map<String, Object>> items = new ArrayList<>();
        List<String> names = new ArrayList<>();
        for (JsonNode it : in.path("items")) {
            if (items.size() >= 3) break;
            HelperTurn.WorldView w = turn.seenWorlds.get(it.path("worldId").asText(""));
            if (w == null) continue;
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("worldId", w.worldId());
            m.put("name", w.name());
            m.put("tagline", w.tagline());
            m.put("thumbnailUrl", w.thumbnailUrl());
            m.put("moodKeywords", w.moodKeywords());
            m.put("heroineCount", w.heroineCount());
            m.put("hasExistingRoom", w.hasExistingRoom());
            m.put("existingRoomId", w.existingRoomId());
            m.put("source", w.source());
            m.put("reason", cleanReason(it.path("reason").asText(null), 60));
            items.add(m);
            names.add(w.name());
        }
        if (items.isEmpty()) return ToolOutcome.error("rejected: 이번 턴 list_worlds 결과의 worldId만 쓸 수 있다");
        turn.cardsShown = true;
        turn.summaryParts.add("세계관 카드 " + items.size() + "장 보여 줌: " + String.join(", ", names));
        Map<String, Object> block = new LinkedHashMap<>();
        block.put("type", "world_cards");
        block.put("items", items);
        return ToolOutcome.shown(block);
    }

    private ToolOutcome showGuide(JsonNode in, HelperTurn turn) {
        HelperGuideRegistry.Topic t = guides.get(text(in, "topicKey"));
        if (t == null) return ToolOutcome.error("unknown topicKey. 허용: " + guides.keys());
        if (turn.blocks.stream().anyMatch(b -> "guide_quote".equals(b.get("type")) && t.key().equals(b.get("topicKey")))) {
            return ToolOutcome.ok("already shown");
        }
        turn.guideOrActionShown = true;
        turn.summaryParts.add("이용 안내 인용: " + t.title());
        Map<String, Object> block = new LinkedHashMap<>();
        block.put("type", "guide_quote");
        block.put("topicKey", t.key());
        block.put("title", t.title());
        block.put("body", t.body());
        block.put("rows", t.rows());
        block.put("source", guides.sourceLabel() + " › " + t.title());
        block.put("version", guides.version());
        block.put("status", guides.status());
        return ToolOutcome.shown(block);
    }

    private ToolOutcome showActions(JsonNode in, HelperTurn turn) {
        List<Map<String, Object>> items = new ArrayList<>();
        List<String> rejected = new ArrayList<>();
        for (JsonNode it : in.path("items")) {
            if (items.size() >= 3) break;
            String kind = it.path("kind").asText("");
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("kind", kind);
            switch (kind) {
                case "START_CHAT", "OPEN_PROFILE" -> {
                    var c = turn.seenCharacters.get(it.path("characterId").asLong(-1));
                    if (c == null || (turn.adultRedirect && !c.secretEligible())) {
                        rejected.add(kind + "(이번 턴 조회 결과에 없는 characterId)");
                        continue;
                    }
                    m.put("characterId", c.id());
                    m.put("label", actionLabel(kind, null, c.name()));
                }
                case "OPEN_STORY_CREATE" -> {
                    HelperTurn.WorldView w = turn.seenWorlds.get(it.path("worldId").asText(""));
                    if (w == null) {
                        rejected.add(kind + "(이번 턴 list_worlds에 없는 worldId)");
                        continue;
                    }
                    m.put("worldId", w.worldId());
                    m.put("hasExistingRoom", w.hasExistingRoom());
                    m.put("existingRoomId", w.existingRoomId());
                    m.put("label", actionLabel(kind, null, w.name()));
                }
                case "OPEN_TAB" -> {
                    String tab = it.path("tab").asText("");
                    if (!List.of("home", "story", "studio", "archive").contains(tab)) {
                        rejected.add(kind + "(tab)");
                        continue;
                    }
                    m.put("tab", tab);
                    m.put("label", actionLabel(kind, tab, null));
                }
                case "OPEN_STORE" -> {
                    String tab = it.path("tab").asText("energy");
                    // 시크릿 탭은 허용하지 않는다(§3-3·§4-5 2).
                    if (!List.of("energy", "pass").contains(tab)) {
                        rejected.add(kind + "(tab — energy|pass만)");
                        continue;
                    }
                    m.put("tab", tab);
                    m.put("label", actionLabel(kind, tab, null));
                }
                case "OPEN_SUPPORT" -> {
                    String tab = it.path("tab").asText("qna");
                    if (!List.of("qna", "inquiry").contains(tab)) {
                        rejected.add(kind + "(tab)");
                        continue;
                    }
                    m.put("tab", tab);
                    String draft = cleanDraft(it.path("draft").asText(null));
                    if ("inquiry".equals(tab) && draft != null) m.put("draft", draft);
                    m.put("label", actionLabel(kind, tab, null));
                }
                default -> {
                    rejected.add(kind + "(허용 안 된 kind)");
                    continue;
                }
            }
            if (items.stream().anyMatch(x -> x.equals(m))) continue;
            items.add(m);
        }
        if (items.isEmpty()) return ToolOutcome.error("rejected: " + rejected);
        turn.guideOrActionShown = true;
        Map<String, Object> block = new LinkedHashMap<>();
        block.put("type", "actions");
        block.put("items", items);
        return new ToolOutcome(rejected.isEmpty() ? "shown" : "shown (일부 제외: " + rejected + ")", false, block);
    }

    private String cleanDraft(String raw) {
        if (raw == null) return null;
        String d = HelperSanitizer.cleanModelText(raw, 300);
        if (d == null) return null;
        if (sanitizer.injectionHit(d) != null || outputFilter.blockedCategory(d) != null) return null;
        return d;
    }

    private ToolOutcome handoff(JsonNode in, HelperTurn turn) {
        if (turn.handoffShown) return ToolOutcome.ok("already shown");
        String category = text(in, "category");
        if (category == null || !HANDOFF_CATEGORIES.contains(category)) category = HelperPolicyRouter.handoffCategory(turn.policyCategory);
        Map<String, Object> block = handoffBlock(category, cleanDraft(in.path("draft").asText(null)));
        turn.handoffShown = true;
        turn.summaryParts.add("운영팀 문의 연결(" + category + ")");
        return ToolOutcome.shown(block);
    }

    static Map<String, Object> handoffBlock(String category, String draft) {
        Map<String, Object> block = new LinkedHashMap<>();
        block.put("type", "support_handoff");
        block.put("category", category);
        block.put("draft", draft == null ? "" : draft);
        return block;
    }

    private ToolOutcome suggest(JsonNode in, HelperTurn turn) {
        // 리다이렉트 턴은 유저가 칩으로 고른 '넘겨 줌'이라 회피 톤이 아니다(§4-7) — 서버가 NORMAL로 고정.
        String tone = !turn.adultRedirect && "DEFLECT".equalsIgnoreCase(text(in, "tone")) ? "DEFLECT" : "NORMAL";
        if ("DEFLECT".equals(tone)) turn.tone = "DEFLECT";
        List<Map<String, Object>> items = new ArrayList<>();
        for (JsonNode n : in.path("items")) {
            String t = cleanReason(n.asText(null), 20);
            if (t == null) continue;
            if (items.stream().anyMatch(m -> t.equals(m.get("text")))) continue;
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("text", t);
            m.put("intent", null);
            items.add(m);
            if (items.size() >= 3) break;
        }
        // 이미 같은 턴에 칩 블록이 있으면 합친다(마지막 칩만 화면에 남기기 위해 하나로).
        turn.blocks.removeIf(b -> "quick_replies".equals(b.get("type")));
        Map<String, Object> block = new LinkedHashMap<>();
        block.put("type", "quick_replies");
        block.put("tone", tone);
        block.put("items", items);
        return ToolOutcome.shown(block);
    }

    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━

    private static String text(JsonNode in, String field) {
        JsonNode n = in.path(field);
        if (n.isMissingNode() || n.isNull()) return null;
        String s = n.asText("").trim();
        return s.isEmpty() ? null : s;
    }

    private static List<String> strings(JsonNode arr, int max) {
        List<String> out = new ArrayList<>();
        if (arr.isArray()) {
            for (JsonNode n : arr) {
                String s = n.asText("").trim();
                if (!s.isEmpty()) out.add(s.length() > 20 ? s.substring(0, 20) : s);
                if (out.size() >= max) break;
            }
        } else if (arr.isTextual() && !arr.asText().isBlank()) {
            out.add(arr.asText().trim());
        }
        return out;
    }
}
