package com.spring.aichat.service.novel;

import com.spring.aichat.service.novel.NovelDocs.*;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * [docs/76] 지금의 이야기를 계산한다 — 원래 이야기(plan) 위에 다시 쓴 장(flows)과 내가 남긴 장면을 덮는다.
 * DB·LLM을 모르는 순수 계산이라 규칙(시간은 앞으로만 간다, 겹친 장면은 하나만, 되돌리면 뒤가 원래대로)이 여기서 시험된다.
 */
public class NovelBook {

    /** 남긴(또는 하던) 장면에서 이야기 계산에 필요한 것만. */
    public record Rec(Long sceneId, boolean side, int chapter, String episodeKey, String who, boolean kept, Result result, Role role) {}

    /** 장 안의 한 때. 장면이 둘 이상이면 겹친 장면이라 하나에만 갈 수 있다. */
    public record Slot(double pos, List<Episode> episodes) {}

    private final Setup setup;
    private final Plan plan;
    private final State state;
    private final Map<String, Flow> flows;
    private final List<Rec> recs;
    private final int open;

    public NovelBook(Setup setup, Plan plan, State state, List<Rec> recs, int open) {
        this.setup = setup;
        this.plan = plan;
        this.state = state == null ? State.NONE : state;
        this.flows = this.state.flows() == null ? Map.of() : this.state.flows();
        this.recs = recs;
        this.open = open;
    }

    public int total() { return plan.total(); }
    /** 지금까지 글로 쓴 장 수. */
    public int written() { return plan.chapters().size(); }
    public State state() { return state; }
    public int open() { return open; }
    public Setup setup() { return setup; }
    public Plan plan() { return plan; }

    public Chapter base(int no) { return plan.chapters().get(no - 1); }

    private Flow doneFlow(int c) {
        Flow f = flows.get(String.valueOf(c));
        return f != null && f.done() ? f : null;
    }

    /** 지금 이야기의 no장 — 다시 쓴 글, 내가 끼워 넣은 장면, 같은 장 앞 장면 때문에 달라진 글까지 시간 차례로 담는다. */
    public Chapter chapter(int no) {
        List<Episode> l = new ArrayList<>();
        for (Slot x : slots(no)) l.addAll(x.episodes());
        return written(no).with(l);
    }

    /** 모델이 쓴 그대로의 no장. */
    private Chapter written(int no) {
        Flow f = doneFlow(no - 1);
        return f != null && f.next() != null ? f.next() : base(no);
    }

    /** 옛 이야기는 한 장의 장면이 모두 같은 때의 일이라 하나만 고른다. 원작을 옮긴 이야기는 적힌 차례대로 벌어진다. */
    private double slot(Chapter c, Episode e) {
        return e.slot() != null ? e.slot() : setup.fromOriginal() ? c.episodes().indexOf(e) : 0;
    }

    public List<Slot> slots(int no) {
        Chapter c = written(no);
        java.util.TreeMap<Double, List<Episode>> m = new java.util.TreeMap<>();
        for (Episode e : c.episodes()) m.computeIfAbsent(slot(c, e), k -> new ArrayList<>()).add(e);
        for (Made x : made(no)) m.computeIfAbsent(x.pos(), k -> new ArrayList<>()).add(x.e());
        for (Rec r : kept(no)) {
            for (Later t : r.result() == null ? List.<Later>of() : nn(r.result().later())) m.forEach((p, l) -> {
                if (p > pos(no, r.episodeKey())) l.replaceAll(e -> e.key().equals(t.key()) && !Episode.mine(e.key()) ? e.text(blank(t.pre()) ? e.pre() : t.pre(), blank(t.def()) ? e.def() : t.def()) : e);
            });
        }
        return m.entrySet().stream().map(x -> new Slot(x.getKey(), List.copyOf(x.getValue()))).toList();
    }

    /** 장면이 장 안에서 벌어지는 때. */
    public double pos(int no, String key) {
        for (Made x : made(no)) if (x.e().key().equals(key)) return x.pos();
        Chapter c = written(no);
        Episode e = episode(c, key);
        return e == null ? Double.NEGATIVE_INFINITY : slot(c, e);
    }

    public List<Made> made(int no) { return nn(state.made()).stream().filter(x -> x.no() == no).toList(); }
    public Made made(String key) { return nn(state.made()).stream().filter(x -> x.e().key().equals(key)).findFirst().orElse(null); }

    /** 내가 마지막으로 함께한 때. 이 장에서 아직 아무 데도 안 갔으면 가장 앞보다도 앞이다. */
    public double head(int no) {
        return kept(no).stream().mapToDouble(r -> pos(no, r.episodeKey())).max().orElse(Double.NEGATIVE_INFINITY);
    }

    /** 지금 들어갈 수 있는가 — 시간은 앞으로만 간다. 함께한 장면과 같은 때의 다른 장면도 지나간다. */
    public boolean canEnter(String key) {
        if (open > total() || open > written()) return false;
        double p = pos(open, key);
        return p != Double.NEGATIVE_INFINITY && p > head(open);
    }

    /** 열린 장에 아직 갈 수 있는 장면이 하나도 없는가. */
    public boolean spent() {
        return slots(open).stream().allMatch(x -> x.pos() <= head(open));
    }

    /** 같은 장의 앞 장면에서 벌어진 일 때문에 이 장면의 글이 달라졌는가. */
    public boolean patched(int no, String key) {
        double p = pos(no, key);
        return kept(no).stream().filter(r -> r.result() != null && pos(no, r.episodeKey()) < p).anyMatch(r -> nn(r.result().later()).stream().anyMatch(t -> t.key().equals(key)));
    }

    public boolean rewritten(int no) {
        Flow f = doneFlow(no - 1);
        return f != null && f.next() != null;
    }

    /** no장의 이 에피소드에서 다른 일이 벌어지는가. 다시 쓰면 글은 조금씩 다 바뀌므로, 제목이나 자리에 있는 사람이 바뀐 것만 센다. */
    public boolean differs(int no, Episode e) {
        if (Episode.mine(e.key())) return false;
        if (patched(no, e.key())) return true;
        if (!rewritten(no)) return false;
        Episode b = episode(base(no), e.key());
        return b == null || !Objects.equals(b.title(), e.title()) || !Set.copyOf(nn(b.who())).equals(Set.copyOf(nn(e.who())));
    }

    public static Episode episode(Chapter c, String key) {
        return c.episodes().stream().filter(e -> e.key().equals(key)).findFirst().orElse(null);
    }

    /** no장에서 내가 함께한 장면들, 시간 차례. */
    public List<Rec> kept(int no) {
        return recs.stream().filter(r -> !r.side() && r.kept() && r.chapter() == no).sorted(java.util.Comparator.comparingDouble(r -> pos(no, r.episodeKey()))).toList();
    }

    public Rec last(int no) {
        List<Rec> l = kept(no);
        return l.isEmpty() ? null : l.get(l.size() - 1);
    }

    /** 그 장면에 들어간 사람. 옛 장면은 작품에 적힌 '나'다. */
    public Role role(Rec r) { return r.role() != null ? r.role() : Role.of(setup.me()); }

    /** 앞에서 바꾼 일이 이어져, 내가 아무것도 안 해도 c+1장을 다시 써야 하는가. */
    public boolean ripples(int c) {
        if (c >= total() || fresh(c + 1)) return false;
        Course k = course(c + 1);
        return k != null && !k.same();
    }

    public Rec playing(int no) {
        return recs.stream().filter(r -> !r.side() && !r.kept() && r.chapter() == no).findFirst().orElse(null);
    }

    public List<Rec> sides(int after) {
        return recs.stream().filter(r -> r.side() && r.chapter() == after).toList();
    }

    /** no장의 방향을 정한 가장 최근 메모. */
    public Course course(int no) {
        int from = plan.outline() == null ? 1 : Math.max(1, plan.partStart(no) - 1);   // 앞 부에서 바꾼 일은 이 부를 쓸 때 이미 담겼다
        for (int c = no - 2; c >= from; c--) {
            Flow f = doneFlow(c);
            Course k = f == null ? null : nn(f.course()).stream().filter(x -> x.no() == no).findFirst().orElse(null);
            if (k != null) return k;   // 그 메모가 이 장을 빠뜨렸으면 더 앞의 메모를 따른다
        }
        return null;
    }

    /** no장은 앞의 일을 다 보고 쓴 장인가 — 부의 첫 장은 거기 도착했을 때 쓴다. */
    private boolean fresh(int no) { return plan.outline() != null && no > 1 && plan.partStart(no) == no; }

    /** 다음으로 가기 전에 글을 더 써야 하는가. 흐름이 바뀌어 다음 장을 다시 쓸 때는 그 부를 끝까지 써 둔 다음이어야 한다 — 아직 없는 장에는 바뀐 방향을 남길 수 없다. */
    public boolean needsWrite(int c) {
        return c < total() && (written() < c + 1 || plan.outline() != null && needsFlow(c) && written() < plan.partEnd(c + 1));
    }

    /** c장이 끝날 때 c+1장을 다시 써야 하는가 — 내가 흐름을 바꿨거나, 앞서 바꾼 일의 여파가 그 장에 닿을 때. */
    public boolean needsFlow(int c) {
        if (c >= total() || fresh(c + 1)) return false;
        return moved(c) || ripples(c);
    }

    public boolean moved(int c) { return kept(c).stream().anyMatch(r -> r.result() != null && r.result().moved()); }

    /** 마지막 장 뒤에 결말을 써야 하는가. 원작을 옮긴 이야기는 내가 바꾼 것이 있을 때만 쓴다 — 바꾸지 않았으면 마지막 장이 원작의 끝이다. */
    public boolean needsEnd() {
        if (open < total()) return false;
        if (!setup.fromOriginal()) return true;
        for (int i = 1; i <= total(); i++) if (moved(i)) return true;
        return false;
    }

    public Flow flow(int c) { return flows.get(String.valueOf(c)); }

    public List<News> news(int c) {
        Flow f = doneFlow(c);
        return f != null && f.news() != null && !f.news().isEmpty() ? f.news() : nn(chapter(c).news());
    }

    public List<Away> away(int c) {
        Flow f = doneFlow(c);
        return f != null && f.away() != null ? f.away() : nn(chapter(c).away());
    }

    // ── 인물 근황 ──

    public Map<String, String> startPeople() {
        Map<String, String> m = new LinkedHashMap<>();
        for (Cast c : setup.cast()) m.put(c.key(), c.start() == null ? "" : c.start());
        return m;
    }

    /** 원래 이야기에서 c장이 끝난 뒤. */
    public Map<String, String> basePeople(int c) {
        Map<String, String> m = startPeople();
        for (int i = 1; i <= c; i++) put(m, base(i).people());
        return m;
    }

    /**
     * 지금 이야기에서 c장이 끝난 뒤. 내가 바꾼 근황은 그 인물에게 원래 이야기에서 새 일이 생기기 전까지 이어진다.
     *
     * @param withRecord c장에 남긴 장면까지 덮을 것인가
     */
    public Map<String, String> people(int c, boolean withRecord) {
        return people(c, withRecord, new HashSet<>());
    }

    /** @param mine 지금 근황이 내가 함께한 장면에서 온 인물을 여기에 담는다 */
    public Map<String, String> people(int c, boolean withRecord, Set<String> mine) {
        Map<String, String> m = startPeople();
        for (int i = 1; i <= c; i++) {
            Chapter ch = chapter(i);
            Map<String, String> was = Map.copyOf(m);
            if (rewritten(i)) put(m, ch.people());
            else {
                Map<String, String> before = basePeople(i - 1);
                for (Status s : nn(ch.people())) {
                    if (m.containsKey(s.who()) && !Objects.equals(before.get(s.who()), s.text())) m.put(s.who(), s.text());
                }
            }
            mine.removeIf(k -> !Objects.equals(was.get(k), m.get(k)));
            if (i < c || withRecord) {
                for (Rec r : kept(i)) if (r.result() != null) mark(m, r.result().people(), mine);
                for (Rec s : sides(i)) if (s.kept() && s.result() != null) mark(m, s.result().people(), mine);
            }
        }
        return m;
    }

    /** no장이 열린 지금 — 앞 장이 끝난 때에, 이 장에서 내가 함께한 장면의 결과만 덮는다(지나가지 않은 장면은 알리지 않는다). */
    public Map<String, String> now(int no, Set<String> mine) {
        Map<String, String> m = people(no - 1, true, mine);
        for (Rec r : kept(no)) if (r.result() != null) mark(m, r.result().people(), mine);
        return m;
    }

    private static void mark(Map<String, String> m, List<Status> list, Set<String> mine) {
        put(m, list);
        for (Status s : nn(list)) if (m.containsKey(s.who())) mine.add(s.who());
    }

    private static void put(Map<String, String> m, List<Status> list) {
        for (Status s : nn(list)) if (m.containsKey(s.who()) && s.text() != null && !s.text().isBlank()) m.put(s.who(), s.text());
    }

    // ── 사이 ──

    /** 사이가 쌓이는 사람인가. 엑스트라는 아무도 기억하지 못하고, 등장인물을 맡으면 그 인물의 사이지 플레이어의 것이 아니다. */
    static boolean bonded(Role r) { return !r.extra() && r.castKey() == null; }

    /** no장의 이 때까지 쌓인 사이. 작품에 적힌 사람(주인공)은 '처음의 사이'에서, 다른 사람은 0에서 시작한다. 움직인 적 없는 인물은 없다. */
    public Map<String, Bond> bonds(Role me, int no, double before) {
        Map<String, Bond> m = new LinkedHashMap<>();
        if (!bonded(me)) return m;
        if (me.same(Role.of(setup.me()))) for (Cast c : setup.cast()) if (c.bond() != null) m.put(c.key(), c.bond());
        for (int i = 1; i <= Math.min(no, written()); i++) for (Rec r : kept(i)) {
            if (i == no && pos(i, r.episodeKey()) >= before || r.result() == null || !me.same(role(r)) || role(r).extra()) continue;
            add(m, r.result().bonds());
        }
        return m;
    }

    static void add(Map<String, Bond> m, List<Bond> change) {
        for (Bond d : nn(change)) m.merge(d.who(), Bond.ZERO.plus(d), (a, b) -> a.plus(d));
    }

    // ── 프롬프트용 줄거리 ──

    /**
     * 1장부터 c장까지 실제로 일어난 일.
     *
     * @param now 지금 장면에 들어간 사람. 그 사람이 함께한 일은 ★, 플레이어가 다른 사람으로 함께한 일은 ☆. null이면 모두 ★에 이름을 붙인다
     */
    public String canon(int c, Role now) {
        StringBuilder sb = new StringBuilder();
        for (int i = 1; i <= Math.min(c, written()); i++) {
            Chapter ch = chapter(i);
            sb.append("■ ").append(i).append("장 ").append(ch.name()).append(" (").append(ch.date()).append(")\n");
            events(sb, i, Double.POSITIVE_INFINITY, now);
            for (News n : news(i)) sb.append("- (소식 · ").append(n.a()).append(") ").append(n.b()).append('\n');
            for (Rec s : sides(i)) {
                if (s.kept()) record(sb, "막간, " + name(s.who()) + "와(과) 단둘이", s, now, "");
            }
        }
        return sb.isEmpty() ? "(아직 아무 일도 없었다. 이야기의 첫 장이다.)\n" : sb.toString();
    }

    /** no장에서 이 장면 앞에 이미 벌어진 일. 없으면 빈칸. */
    public String earlier(int no, String key, Role now) {
        StringBuilder sb = new StringBuilder();
        events(sb, no, pos(no, key), now);
        return sb.toString();
    }

    private void events(StringBuilder sb, int no, double before, Role now) {
        for (Slot x : slots(no)) {
            if (x.pos() >= before) continue;
            for (Episode e : x.episodes()) {
                Rec r = kept(no).stream().filter(k -> e.key().equals(k.episodeKey())).findFirst().orElse(null);
                if (r != null) record(sb, e.title(), r, now, e.def());
                else if (!Episode.mine(e.key())) sb.append("- [").append(e.title()).append("] ").append(e.def()).append('\n');   // 만들고 안 들어간 장면은 없던 일이다
            }
        }
    }

    private void record(StringBuilder sb, String title, Rec r, Role now, String def) {
        if (r.result() == null) return;
        Role by = role(r);
        boolean mine = by.same(now);
        if (by.extra()) {   // 결과는 원래대로 — 사람들은 모르고, 흔적만 남는다
            sb.append("- [").append(title).append("] ").append(blank(def) ? r.result().sum() : def).append('\n');   // 내가 만든 장면에는 원래 결과가 없다
            sb.append("    · 이 자리에 ").append(by.name()).append(mine ? "(지금 플레이어가 맡은 사람)" : "").append("이(가) 스쳐 갔다. 기억하는 인물은 없다.")
                .append(mine ? " 그 사람이 본 것: " + r.result().sum() : "").append('\n');
            for (String f : nn(r.result().facts())) sb.append("    · 누가 남겼는지 모르는 흔적: ").append(f).append('\n');
            return;
        }
        sb.append(mine || now == null ? "- ★[" : "- ☆[").append(title).append("] ");
        if (!setup.fromOriginal() && !mine) {
            sb.append("(여기서 '나'는 ").append(by.name()).append(by.castKey() != null ? "이다. 이 인물이 스스로 한 일이다" : "이다").append(") ");
        }
        sb.append(r.result().sum()).append('\n');
        for (String f : nn(r.result().facts())) sb.append("    · ").append(f).append('\n');
    }

    /** 지문에서 부르는 짧은 이름(레이드 반 아스트레아 → 레이드). */
    static String called(String name) {
        String first = nz(name).trim().split("\\s+")[0];
        return first.length() > 1 ? first : nz(name).trim();
    }

    private static final java.util.regex.Pattern SELF = java.util.regex.Pattern.compile("(?<![가-힣A-Za-z0-9])(나를|나에게서|나에게|나의|내가|내게|내)(?=[\\s,.!?…]|$)|(?<=^|[.!?,…]\\s)(나는)(?=[\\s,]|$)");
    private static final java.util.regex.Pattern QUOTED = java.util.regex.Pattern.compile("“[^”]*”|\"[^\"]*\"|‘[^’]*’|'[^']*'");

    /** 전에는 지문과 줄거리가 주인공을 '나'로 불렀다. 그 글을 이름으로 바꿔 읽는다. 따옴표 안의 말은 둔다. */
    static String named(String text, String name) {
        if (blank(text) || blank(name)) return text;
        String me = called(name);
        StringBuilder sb = new StringBuilder();
        java.util.regex.Matcher q = QUOTED.matcher(text);
        int at = 0;
        while (q.find()) {
            sb.append(self(text.substring(at, q.start()), me)).append(q.group());
            at = q.end();
        }
        return sb.append(self(text.substring(at), me)).toString();
    }

    private static String self(String s, String me) {
        char z = me.charAt(me.length() - 1);
        boolean end = z >= '가' && z <= '힣' && (z - '가') % 28 != 0;
        return SELF.matcher(s).replaceAll(m -> java.util.regex.Matcher.quoteReplacement(me + switch (m.group()) {
            case "나를" -> end ? "을" : "를";
            case "나는" -> end ? "은" : "는";
            case "내가" -> end ? "이" : "가";
            case "나에게서" -> "에게서";
            case "나에게", "내게" -> "에게";
            default -> "의";
        }));
    }

    /** c장까지 플레이어가 맡았던 사람들(사람들이 기억하지 못하는 엑스트라는 뺀다). 같은 사람은 마지막 모습 하나만. */
    public List<Role> players(int c) {
        Map<String, Role> m = new LinkedHashMap<>();
        for (Rec r : recs) if (r.kept() && r.chapter() <= c && !role(r).extra()) m.put(role(r).key(), role(r));
        return List.copyOf(m.values());
    }

    static String nz(String s) { return s == null ? "" : s; }

    public String name(String key) {
        return setup.cast().stream().filter(c -> c.key().equals(key)).map(Cast::name).findFirst().orElse(key);
    }

    public List<String> castKeys() { return setup.cast().stream().map(Cast::key).toList(); }

    static <T> List<T> nn(List<T> l) { return l == null ? List.of() : l; }

    // ── 되돌리기 ──

    /**
     * no장을 쓰는 작가가 볼 이야기 — 그 부가 시작되기 전까지 벌어진 일만 담는다.
     * 부 안에서 바꾼 일은 장마다 다시 쓰기가 맡는다. 부를 이어 쓰면서 미리 담으면, 그 기록을 되돌린 뒤에도 흔적이 남는다.
     */
    public NovelBook atPart(int no) {
        int from = plan.partStart(no);
        return new NovelBook(setup, plan, new State(flowsBefore(state, from), state.made(), null, null), recs.stream().filter(r -> r.chapter() < from).toList(), open);
    }

    /** 이 장이 열려 있는 동안 만날 수 없는 인물. 이 장에 나오는 인물은 만날 수 있다. */
    public List<Away> absent(int no) {
        if (no < 2) return List.of();
        Chapter c = written(no);
        Set<String> here = new HashSet<>();
        for (Episode e : c.episodes()) here.addAll(nn(e.who()));
        for (Idea d : nn(c.ideas())) here.addAll(nn(d.who()));
        return away(no - 1).stream().filter(a -> !here.contains(a.who())).toList();
    }

    /** c장에서 아직 아무 일도 벌어지지 않은 때의 이야기 — 앞서 남긴 기록으로 미리 쓴 뒤 장을 걷어 낸다. */
    public NovelBook before(int c) {
        return new NovelBook(setup, plan.outline() == null ? plan : plan.cut(plan.partEnd(c)), rewound(state, plan, c), recs, open);
    }

    /** c장부터 다시 쓸 때 남는 것. c장을 연 것(c-1)까지의 다시 쓴 장과, c장까지 만들어 둔 장면이다. */
    public static State rewound(State s, Plan plan, int c) {
        if (s == null) return State.NONE;
        return new State(flowsBefore(s, c), nn(s.made()).stream().filter(m -> m.no() <= c).toList(),
            s.job() != null && s.job().from() <= plan.partEnd(c) ? s.job() : null, null);
    }

    public static Map<String, Flow> flowsBefore(State s, int c) {
        Map<String, Flow> m = new LinkedHashMap<>();
        if (s != null && s.flows() != null) {
            s.flows().forEach((k, v) -> { if (Integer.parseInt(k) < c) m.put(k, v); });
        }
        return m;
    }

    /** 모델이 쓴 장을 규칙에 맞춘다 — 없는 인물·장소를 걷어 내고 빈칸을 메운다. 쓸 수 없으면 예외. */
    public static Chapter normalize(Chapter c, int no, Setup setup) {
        List<String> cast = setup.cast().stream().map(Cast::key).toList();
        List<String> places = setup.places().stream().map(Place::key).toList();
        if (c == null || nn(c.episodes()).isEmpty()) throw new IllegalArgumentException(no + "장에 에피소드가 없습니다");
        List<Episode> es = new ArrayList<>();
        int slot = -1;
        for (int i = 0; i < c.episodes().size(); i++) {
            Episode e = c.episodes().get(i);
            if (blank(e.title()) || blank(e.pre()) || blank(e.def())) throw new IllegalArgumentException(no + "장 에피소드 " + (i + 1) + "이(가) 비었습니다");
            List<String> who = nn(e.who()).stream().filter(cast::contains).distinct().toList();
            String lead = who.contains(e.lead()) ? e.lead() : who.isEmpty() ? "" : who.get(0);   // 그 자리에 없는 사람을 세우지 않는다
            List<Door> doors = new ArrayList<>();
            for (Door d : nn(e.doors())) {
                if (blank(d.title())) continue;
                boolean known = cast.contains(d.who());
                doors.add(new Door(known ? d.who() : "", known ? "" : blank(d.whoName()) ? "누군가" : d.whoName(),
                    d.title(), d.sub() == null ? "" : d.sub(), d.opening() == null ? "" : d.opening()));
            }
            if (doors.isEmpty()) doors.add(new Door(lead, lead.isEmpty() ? "누군가" : "", "그 자리에 간다", "일이 벌어지는 한가운데로 들어가요.", ""));
            String size = List.of(Episode.BIG, Episode.MID, Episode.SMALL).contains(NovelBook.nz(e.size())) ? e.size() : Episode.MID;
            // 겹치는 것은 둘까지다. 가벼운 장면은 겹치지 않는다
            boolean pair = Boolean.TRUE.equals(e.together()) && i > 0 && !Episode.SMALL.equals(size) && !es.get(i - 1).small()
                && (i < 2 || !es.get(i - 2).slot().equals(es.get(i - 1).slot()));
            if (!pair) slot++;
            es.add(new Episode("c" + no + "e" + (i + 1), e.title().trim(), places.contains(e.place()) ? e.place() : places.get(0),
                List.of("day", "sunset", "night").contains(e.time()) ? e.time() : "day", lead,
                NovelScript.EMOTIONS.contains(e.emo()) ? e.emo() : "neutral", who, e.pre().trim(),
                blank(e.hint()) ? "무슨 일이 벌어질지 아직 아무도 모른다." : e.hint().trim(), e.def().trim(),
                blank(e.question()) ? "이 일은 어떻게 끝나는가?" : e.question().trim(), doors, size, null, slot, null));
        }
        return new Chapter(no, blank(c.name()) ? no + "장" : c.name().trim(), blank(c.date()) ? "" : c.date().trim(), es,
            nn(c.news()).stream().filter(n -> !blank(n.b())).limit(4).toList(),
            nn(c.people()).stream().filter(p -> cast.contains(p.who()) && !blank(p.text())).toList(),
            nn(c.away()).stream().filter(a -> cast.contains(a.who())).toList(),
            nn(c.ideas()).stream().filter(d -> !blank(d.title()) && !blank(d.say())).map(d -> new Idea(
                List.of(Episode.BIG, Episode.MID, Episode.SMALL).contains(nz(d.size())) ? d.size() : Episode.SMALL, d.title().trim(),
                nn(d.who()).stream().filter(cast::contains).distinct().toList(), places.contains(d.place()) ? d.place() : places.get(0), d.say().trim()))
                .filter(d -> !d.who().isEmpty()).limit(2).toList());
    }

    /** 유저가 이름을 안 지었을 때 — 벌어질 일의 첫머리에서, 없으면 나오는 사람에서. 화면(novelKit.autoTitle)과 같은 규칙. */
    static String autoTitle(String say, List<String> names) {
        if (!blank(say)) {
            String r = "";
            String[] w = say.trim().split("[.!?\\n]", 2)[0].trim().split("\\s+");
            for (String x : w) {
                if ((r + " " + x).trim().length() > 14) break;
                r = (r + " " + x).trim();
            }
            if (!r.isEmpty()) return r;
            if (!w[0].isEmpty()) return NovelService.cut(w[0], 14);
        }
        return names.size() > 2 ? names.get(0) + " 외 " + (names.size() - 1) + "명" : String.join(", ", names);
    }

    static boolean blank(String s) { return s == null || s.isBlank(); }
}
