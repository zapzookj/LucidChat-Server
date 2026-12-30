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
 * DB·LLM을 모르는 순수 계산이라 규칙(한 장에 하나, 되돌리면 뒤가 원래대로)이 여기서 시험된다.
 */
public class NovelBook {

    /** 남긴(또는 하던) 장면에서 이야기 계산에 필요한 것만. */
    public record Rec(Long sceneId, boolean side, int chapter, String episodeKey, String who, boolean kept, Result result, Role role) {}

    private final Setup setup;
    private final Plan plan;
    private final Map<String, Flow> flows;
    private final List<Rec> recs;
    private final int open;

    public NovelBook(Setup setup, Plan plan, State state, List<Rec> recs, int open) {
        this.setup = setup;
        this.plan = plan;
        this.flows = state == null || state.flows() == null ? Map.of() : state.flows();
        this.recs = recs;
        this.open = open;
    }

    public int total() { return plan.chapters().size(); }
    public int open() { return open; }
    public Setup setup() { return setup; }
    public Plan plan() { return plan; }

    public Chapter base(int no) { return plan.chapters().get(no - 1); }

    private Flow doneFlow(int c) {
        Flow f = flows.get(String.valueOf(c));
        return f != null && f.done() ? f : null;
    }

    /** 지금 이야기의 no장. */
    public Chapter chapter(int no) {
        Flow f = doneFlow(no - 1);
        return f != null && f.next() != null ? f.next() : base(no);
    }

    public boolean rewritten(int no) {
        Flow f = doneFlow(no - 1);
        return f != null && f.next() != null;
    }

    /** no장의 이 에피소드에서 다른 일이 벌어지는가. 다시 쓰면 글은 조금씩 다 바뀌므로, 제목이나 자리에 있는 사람이 바뀐 것만 센다. */
    public boolean differs(int no, Episode e) {
        if (!rewritten(no)) return false;
        Episode b = episode(base(no), e.key());
        return b == null || !Objects.equals(b.title(), e.title()) || !Set.copyOf(nn(b.who())).equals(Set.copyOf(nn(e.who())));
    }

    public static Episode episode(Chapter c, String key) {
        return c.episodes().stream().filter(e -> e.key().equals(key)).findFirst().orElse(null);
    }

    public Rec kept(int no) {
        return recs.stream().filter(r -> !r.side() && r.kept() && r.chapter() == no).findFirst().orElse(null);
    }

    /** 그 장면에 들어간 사람. 옛 장면은 작품에 적힌 '나'다. */
    public Role role(Rec r) { return r.role() != null ? r.role() : Role.of(setup.me()); }

    /** 앞에서 바꾼 일이 이어져, 내가 아무것도 안 해도 c+1장을 다시 써야 하는가. */
    public boolean ripples(int c) {
        if (c >= total()) return false;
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
        for (int c = no - 2; c >= 1; c--) {
            Flow f = doneFlow(c);
            Course k = f == null ? null : nn(f.course()).stream().filter(x -> x.no() == no).findFirst().orElse(null);
            if (k != null) return k;   // 그 메모가 이 장을 빠뜨렸으면 더 앞의 메모를 따른다
        }
        return null;
    }

    /** c장이 끝날 때 c+1장을 다시 써야 하는가 — 내가 흐름을 바꿨거나, 앞서 바꾼 일의 여파가 그 장에 닿을 때. */
    public boolean needsFlow(int c) {
        if (c >= total()) return false;
        Rec r = kept(c);
        return r != null && r.result() != null && r.result().moved() || ripples(c);
    }

    public Flow flow(int c) { return flows.get(String.valueOf(c)); }

    /** 장면 넣기는 막 닫힌 장과 열린 장 사이에만, 열린 장에 아직 남긴 에피소드가 없을 때. */
    public boolean canAdd() {
        return open > 1 && open <= total() && kept(open) == null;
    }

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
                Rec r = kept(i);
                if (r != null && r.result() != null) mark(m, r.result().people(), mine);
                for (Rec s : sides(i)) if (s.kept() && s.result() != null) mark(m, s.result().people(), mine);
            }
        }
        return m;
    }

    private static void mark(Map<String, String> m, List<Status> list, Set<String> mine) {
        put(m, list);
        for (Status s : nn(list)) if (m.containsKey(s.who())) mine.add(s.who());
    }

    private static void put(Map<String, String> m, List<Status> list) {
        for (Status s : nn(list)) if (m.containsKey(s.who()) && s.text() != null && !s.text().isBlank()) m.put(s.who(), s.text());
    }

    // ── 프롬프트용 줄거리 ──

    /**
     * 1장부터 c장까지 실제로 일어난 일.
     *
     * @param now 지금 장면에 들어간 사람. 그 사람이 함께한 일은 ★, 플레이어가 다른 사람으로 함께한 일은 ☆. null이면 모두 ★에 이름을 붙인다
     */
    public String canon(int c, Role now) {
        StringBuilder sb = new StringBuilder();
        for (int i = 1; i <= Math.min(c, total()); i++) {
            Chapter ch = chapter(i);
            Rec r = kept(i);
            sb.append("■ ").append(i).append("장 ").append(ch.name()).append(" (").append(ch.date()).append(")\n");
            for (Episode e : ch.episodes()) {
                if (r != null && e.key().equals(r.episodeKey())) record(sb, e.title(), r, now, e.def());
                else sb.append("- [").append(e.title()).append("] ").append(e.def()).append('\n');
            }
            for (News n : news(i)) sb.append("- (소식 · ").append(n.a()).append(") ").append(n.b()).append('\n');
            for (Rec s : sides(i)) {
                if (s.kept()) record(sb, "막간, " + name(s.who()) + "와(과) 단둘이", s, now, "");
            }
        }
        return sb.isEmpty() ? "(아직 아무 일도 없었다. 이야기의 첫 장이다.)\n" : sb.toString();
    }

    private void record(StringBuilder sb, String title, Rec r, Role now, String def) {
        if (r.result() == null) return;
        Role by = role(r);
        boolean mine = by.same(now);
        if (by.extra()) {   // 결과는 원래대로 — 사람들은 모르고, 흔적만 남는다
            sb.append("- [").append(title).append("] ").append(def).append('\n');
            sb.append("    · 이 자리에 ").append(by.name()).append(mine ? "(지금 플레이어가 맡은 사람)" : "").append("이(가) 스쳐 갔다. 기억하는 인물은 없다.")
                .append(mine ? " 그 사람이 본 것: " + r.result().sum() : "").append('\n');
            for (String f : nn(r.result().facts())) sb.append("    · 누가 남겼는지 모르는 흔적: ").append(f).append('\n');
            return;
        }
        sb.append(mine || now == null ? "- ★[" : "- ☆[").append(title).append("] ");
        if (!setup.fromOriginal() && !mine) {
            sb.append("(여기서 '나'는 ").append(by.name()).append(by.castKey() != null ? "이다. 이 인물이 스스로 한 일이다" : by.underage() ? "이다. 미성년자라 어른과 연인 사이로 잇지 않는다" : "이다").append(") ");
        }
        sb.append(r.result().sum()).append('\n');
        for (String f : nn(r.result().facts())) sb.append("    · ").append(f).append('\n');
    }

    /** c장까지 플레이어가 맡았던 사람들(사람들이 기억하지 못하는 엑스트라는 뺀다). 같은 사람은 마지막 모습 하나만. */
    public List<Role> players(int c) {
        Map<String, Role> m = new LinkedHashMap<>();
        for (Rec r : recs) if (r.kept() && r.chapter() <= c && !role(r).extra()) m.put(role(r).key(), role(r));
        return List.copyOf(m.values());
    }

    public String name(String key) {
        return setup.cast().stream().filter(c -> c.key().equals(key)).map(Cast::name).findFirst().orElse(key);
    }

    public List<String> castKeys() { return setup.cast().stream().map(Cast::key).toList(); }

    static <T> List<T> nn(List<T> l) { return l == null ? List.of() : l; }

    // ── 되돌리기 ──

    /** c장부터 다시 쓸 때 남는 flows — c장을 연 것(c-1)까지만. */
    /** c장에서 아직 아무 일도 벌어지지 않은 때의 이야기 — 앞서 남긴 기록으로 미리 다시 쓴 뒤 장을 걷어 낸다. */
    public NovelBook before(int c) { return new NovelBook(setup, plan, new State(flowsBefore(new State(flows), c)), recs, open); }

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
        for (int i = 0; i < Math.min(3, c.episodes().size()); i++) {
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
            es.add(new Episode("c" + no + "e" + (i + 1), e.title().trim(), places.contains(e.place()) ? e.place() : places.get(0),
                List.of("day", "sunset", "night").contains(e.time()) ? e.time() : "day", lead,
                NovelScript.EMOTIONS.contains(e.emo()) ? e.emo() : "neutral", who, e.pre().trim(),
                blank(e.hint()) ? "무슨 일이 벌어질지 아직 아무도 모른다." : e.hint().trim(), e.def().trim(),
                blank(e.question()) ? "이 일은 어떻게 끝나는가?" : e.question().trim(), doors));
        }
        return new Chapter(no, blank(c.name()) ? no + "장" : c.name().trim(), blank(c.date()) ? "" : c.date().trim(), es,
            nn(c.news()).stream().filter(n -> !blank(n.b())).limit(4).toList(),
            nn(c.people()).stream().filter(p -> cast.contains(p.who()) && !blank(p.text())).toList(),
            nn(c.away()).stream().filter(a -> cast.contains(a.who())).toList());
    }

    static boolean blank(String s) { return s == null || s.isBlank(); }
}
