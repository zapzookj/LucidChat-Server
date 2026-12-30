package com.spring.aichat.service.novel;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.List;
import java.util.Map;

/** [docs/76] 이야기 JSON의 모양. DB(TEXT)에 그대로 저장되므로 필드를 지우거나 이름을 바꾸면 옛 이야기가 깨진다. */
public final class NovelDocs {

    private NovelDocs() {}

    // ── setup ──

    /** original: 원작을 그대로 옮긴 이야기. def에 주인공('나')이 원작에서 한 일까지 적혀 있다. 없으면 def는 주인공이 없을 때의 결과다. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Setup(String line, String blurb, String tone, World world, Me me, List<Cast> cast, List<Place> places,
                        List<String> bans, Boolean original, List<Folk> folks) {
        public boolean fromOriginal() { return Boolean.TRUE.equals(original); }
        /** 주인공(유저)을 중심으로 짠 이야기인가. 아니면 누구든 들어오는 이야기다(원작을 옮긴 작품, 옛 이야기). */
        boolean ofHero() { return me != null && Boolean.TRUE.equals(me.hero()); }
        Setup with(List<Folk> more) { return new Setup(line, blurb, tone, world, me, cast, places, bans, original, more); }
        /** 설계하며 정한 주인공과의 사이를 인물표에 적는다 — 장마다, 장면마다 이것을 본다. */
        Setup tied(List<Arc> arcs) {
            List<Cast> l = cast.stream().map(c -> c.tied(NovelBook.nn(arcs).stream().filter(a -> c.name().equals(a.who()) && !NovelBook.blank(a.tie())).findFirst().orElse(null))).toList();
            return new Setup(line, blurb, tone, world, me, l, places, bans, original, folks);
        }
    }

    /** 이야기를 설계하며 세운 조연 — 캐릭터가 아니라 그림도 근황도 없다. 장면을 쓰는 쪽이 같은 이름·속셈으로 부르게 여기 적어 둔다. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Folk(String name, String who, String want) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record World(String kind, String ref, String name, String brief, List<String> rules) {}

    /**
     * 주인공(유저). 옛 이야기에는 name·role·brief만 있다.
     *
     * @param want  무엇을 바라는가
     * @param hero  이야기가 이 사람을 중심으로 짜였는가
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Me(String name, String role, String brief, String want, Boolean hero) {}

    /**
     * @param toMe  이야기가 시작될 때 주인공과의 사이
     * @param start 이야기가 시작될 때 근황(화면에 보인다)
     * @param part  이야기에서의 비중. 유저가 정하지 않았으면 null — 설계도를 짤 때 AI가 정한다. 옛 이야기에는 없다
     * @param bond  이야기가 시작될 때 주인공을 어떻게 여기는가. 처음 만나거나 옛 이야기면 null(모두 0)
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Cast(String key, String name, String seal, String role, String age, String look, String personality,
                       String speech, List<String> lines, String want, String secret, String toMe, String start,
                       Long characterId, String slug, String img, String thumb, String part, Bond bond) {
        public static final String LEAD = "LEAD";
        public static final String SUPPORT = "SUPPORT";

        Cast tied(Arc a) {
            return new Cast(key, name, seal, role, age, look, personality, speech, lines, want, secret, a == null ? "처음 만나는 사이" : a.tie(), start, characterId, slug, img, thumb, part,
                a == null || a.bond() == null || a.bond().flat() && NovelBook.blank(a.bond().tag()) ? null : Bond.ZERO.plus(a.bond()).of(key));
        }
    }

    /**
     * 인물이 플레이어를 어떻게 여기는가 — 스토리 모드의 5종과 같은 수치(각 -100~100)다. 한 턴이나 한 장면의 변화량도 이 모양으로 담는다.
     * 단계 이름도, 100에 닿으면 끝나는 규칙도 없다. 사이는 tag로 부르고, 부와 결말을 쓸 때의 재료가 된다.
     *
     * @param tag 지금 사이를 부르는 짧은 말. 아직 없으면 null
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Bond(String who, int intimacy, int affection, int dependency, int playfulness, int trust, String tag) {
        static final Bond ZERO = new Bond(null, 0, 0, 0, 0, 0, null);
        private static int at(int v) { return Math.max(-100, Math.min(100, v)); }
        Bond of(String key) { return new Bond(key, intimacy, affection, dependency, playfulness, trust, NovelBook.blank(tag) ? null : NovelScript.cut(tag.trim(), 24)); }
        Bond plus(Bond d) {
            return new Bond(who == null ? d.who : who, at(intimacy + d.intimacy), at(affection + d.affection), at(dependency + d.dependency), at(playfulness + d.playfulness), at(trust + d.trust),
                NovelBook.blank(d.tag) ? tag : d.tag);
        }
        /** 실제로 움직인 만큼. */
        Bond minus(Bond o) { return new Bond(who, intimacy - o.intimacy, affection - o.affection, dependency - o.dependency, playfulness - o.playfulness, trust - o.trust, tag); }
        boolean flat() { return intimacy == 0 && affection == 0 && dependency == 0 && playfulness == 0 && trust == 0; }
    }

    /**
     * img = 시간대(day/sunset/night) → 그림 주소. 없으면 화면이 대체 배경을 쓴다.
     *
     * @param from 이 장부터 갈 수 있다(null이면 처음부터). 그 전에는 화면에 보내지 않는다
     * @param to   이 장까지 갈 수 있다(null이면 끝까지)
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Place(String key, String name, String desc, Map<String, String> img, Integer from, Integer to) {
        public boolean seenAt(int chapter) { return from == null || from <= chapter; }
        public boolean openAt(int chapter) { return seenAt(chapter) && (to == null || to >= chapter); }
    }

    // ── plan ──

    /**
     * @param chapters 지금까지 쓴 장. 설계도가 있으면 부(部)에 도착할 때마다 늘어난다
     * @param truth    이야기가 시작되기 전에 벌어진 일의 진상(서술자만 안다). 옛 이야기와 원작을 옮긴 이야기에는 없다
     * @param outline  전체 설계도. 없으면 처음부터 끝까지 다 써 둔 이야기다(옛 이야기, 원작을 옮긴 이야기)
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Plan(String title, String spine, List<Chapter> chapters, String truth, Outline outline) {
        public int total() { return outline == null ? chapters.size() : outline.chapters().size(); }
        Plan with(List<Chapter> l) { return new Plan(title, spine, List.copyOf(l), truth, outline); }
        Plan cut(int last) { return chapters.size() <= last ? this : with(chapters.subList(0, last)); }
        // 한 부의 처음과 끝. 부는 늘 넷이고 길이가 같다
        private int size() { return Math.max(1, (total() + com.spring.aichat.config.NovelProperties.PARTS - 1) / com.spring.aichat.config.NovelProperties.PARTS); }
        public int partStart(int no) { return (no - 1) / size() * size() + 1; }
        public int partEnd(int no) { return Math.min(total(), partStart(no) + size() - 1); }
    }

    // ── 설계도 (Plan에 담아 둔다. 부에 도착할 때마다 이것과 실제로 벌어진 일을 함께 보고 그 부를 쓴다) ──

    /**
     * 이야기 전체의 설계도. 주인공이 아무것도 바꾸지 않았을 때 장마다 무슨 일이 어떻게 끝나는지까지 정한다.
     *
     * @param parts  부마다 제목. 옛 설계도에는 없다
     * @param force  맞서는 힘이 누구고 무엇을 왜, 어떤 차례로 하려는가
     * @param threads 심어 둔 것과 거두는 곳
     * @param chapters 장마다 벌어지는 일. keep = 그 장이 끝난 때의 시간·물건·아는 것(부끼리 어긋나지 않게)
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Outline(String title, String question, String truth, String force, String spine, List<Folk> folks, List<Arc> arcs,
                          List<Clue> threads, List<Step> chapters, List<String> parts) {
        /** 유저가 정한 비중은 AI가 다르게 적거나 그 사람을 빠뜨려도 남는다. 부를 나누어 쓰는 쪽은 여기 적힌 비중만 본다. */
        Outline keep(Setup s) {
            List<Arc> l = new java.util.ArrayList<>(NovelBook.nn(arcs).stream().map(a -> s.cast().stream().filter(c -> c.part() != null && a.who() != null && (a.who().trim().equals(c.name()) || a.who().trim().equals(c.key()))).findFirst()
                .map(c -> new Arc(c.name(), Cast.LEAD.equals(c.part()) ? "주연" : "조연", a.text(), a.tie(), a.bond())).orElse(a)).toList());
            for (Cast c : s.cast()) if (c.part() != null && l.stream().noneMatch(a -> c.name().equals(a.who()))) l.add(new Arc(c.name(), Cast.LEAD.equals(c.part()) ? "주연" : "조연", c.want(), "", null));
            return new Outline(title, question, truth, force, spine, folks, l, threads, chapters, parts);
        }
    }

    /** part = 주연 | 조연. tie = 이야기가 시작될 때 주인공과의 사이, bond = 그 사이의 수치 */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Arc(String who, String part, String text, String tie, Bond bond) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Clue(String what, int plant, int pay) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Step(int no, String name, String date, String move, List<Scene> episodes, String keep) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Scene(String title, List<String> who, String run, String size, Boolean together) {}

    /** people·news·away는 이 장이 <b>끝난 뒤</b>의 모습(주인공이 없었을 때)이다. ideas = 유저가 이 장에 끼워 넣어 볼 만한 장면(옛 이야기에는 없다). */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Chapter(@com.fasterxml.jackson.annotation.JsonAlias("chapterNo") int no, String name, String date, List<Episode> episodes, List<News> news,
                          List<Status> people, List<Away> away, List<Idea> ideas) {
        Chapter with(List<Episode> l) { return new Chapter(no, name, date, l, news, people, away, ideas); }
    }

    /** say = 무슨 일이 벌어지는가(결과는 없다). */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Idea(String size, String title, List<String> who, String place, String say) {}

    /**
     * @param def      주인공이 없으면 이렇게 된다(지나간 뒤에만 보인다). 유저가 만든 장면은 빈칸이다 — 지나치면 없던 일이다
     * @param hint     그 전에 보이는 조짐
     * @param question 이 자리에서 갈리는 것(모델의 재료. 화면에는 보내지 않는다)
     * @param size     A 이야기가 크게 갈린다 | B 바뀔 수 있다 | C 가볍게 들른다. 옛 이야기에는 없다
     * @param together 모델이 적는 칸 — 바로 앞 장면과 같은 때인가. 정리하며 slot으로 바꾼다
     * @param slot     장 안의 차례. 같은 차례면 겹친 장면이라 하나만 갈 수 있다. 옛 이야기에는 없다
     * @param spot     유저가 직접 적은 장소. 있으면 place는 배경 그림에만 쓴다
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Episode(String key, String title, String place, String time, String lead, String emo, List<String> who,
                          String pre, String hint, String def, String question, List<Door> doors,
                          String size, Boolean together, Integer slot, String spot) {
        public static final String BIG = "A";
        public static final String MID = "B";
        public static final String SMALL = "C";

        /** 유저가 만든 장면의 key는 u로 시작한다. 모델이 쓴 장면은 c{장}e{차례}다. */
        static boolean mine(String key) { return key != null && key.startsWith("u"); }
        String weight() { return size == null ? MID : size; }
        boolean small() { return SMALL.equals(size); }
        Episode text(String newPre, String newDef) {
            return new Episode(key, title, place, time, lead, emo, who, newPre, hint, newDef, question, doors, size, together, slot, spot);
        }
    }

    /** 들어가는 자리. who가 비면 이름 없는 사람(whoName)이다. opening = 첫 장면 연출 메모(화면에 안 보인다). */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Door(String who, String whoName, String title, String sub, String opening) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record News(String a, String b) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Status(String who, String text) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Away(String who, String why) {}

    // ── state ──

    /**
     * @param flows 키 c = 'c장이 끝나고 c+1장이 열리는 사이'
     * @param made  유저가 만든 장면
     * @param job   다음 부를 쓰는 작업
     * @param end   결말
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record State(Map<String, Flow> flows, List<Made> made, Job job, End end) {
        static final State NONE = new State(Map.of(), List.of(), null, null);
        static State of(Map<String, Flow> flows) { return new State(flows, List.of(), null, null); }
        State flows(Map<String, Flow> m) { return new State(m, made, job, end); }
        State made(List<Made> l) { return new State(flows, l, job, end); }
        State job(Job j) { return new State(flows, made, j, end); }
        State end(End e) { return new State(flows, made, job, e); }
    }

    /**
     * 유저가 만든 장면.
     *
     * @param pos  장 안의 자리. 모델이 쓴 장면의 slot 사이 값이다
     * @param say  유저가 적은 '벌어질 일'
     * @param name 유저가 지은 이름. 비면 e.title은 내용에서 지은 것이다
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Made(int no, double pos, String say, String name, Episode e) {}

    /** from = 이 작업이 쓰기 시작한 장. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Job(String status, String jobId, long at, int from) {}

    /** 상태 값은 Flow와 같다. people = 그 뒤의 사람들. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record End(String status, String jobId, long at, String title, String text, List<Status> people) {
        public boolean done() { return Flow.DONE.equals(status); }
    }

    /**
     * 달라진 이야기에 맞춰 다음 장 하나를 다시 쓴 결과.
     *
     * @param next   다시 쓴 다음 장. 그대로 두기로 했으면 null
     * @param course 그 뒤 장들의 방향 — same이 false인 장은 차례가 오면 다시 쓴다
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Flow(String status, String jobId, long at, List<News> news, List<Away> away, Chapter next,
                       List<Course> course) {
        public static final String RUNNING = "RUNNING";
        public static final String DONE = "DONE";
        public static final String FAILED = "FAILED";

        public boolean done() { return DONE.equals(status); }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Course(int no, boolean same, String line) {}

    // ── scene ──

    /** k: n(지문) | s(대사). who는 인물 key, 이름 없는 사람이면 비우고 name만. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Beat(String k, String who, String name, String emo, String t) {}

    /** me면 text, ai면 beats·choices·text(모델 원문)를 쓴다. bonds = 이 턴에 움직인 사이(변화량). */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Msg(String role, String text, List<Beat> beats, List<String> choices, List<Bond> bonds) {}

    /**
     * @param left  뒤에 남은 것 한 문장(화면에 보인다). 옛 장면에는 없다
     * @param later 이 일 때문에 글이 달라진, 같은 장의 뒤 장면
     * @param bonds 이 장면에서 움직인 사이(변화량의 합)
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Result(String sum, String answer, boolean moved, List<Status> people, List<String> facts, String left, List<Later> later, List<Bond> bonds) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Later(String key, String pre, String def) {}

    /**
     * 한 장면에 들어간 사람. 들어갈 때의 모습을 베껴 둔다 — 페르소나를 나중에 고쳐도 지난 장면은 바뀌지 않는다.
     *
     * @param key    사람들이 누구로 기억하는가. 페르소나는 "p:이름"(프로필과 카드를 오가도 이름이 같으면 같은 사람), 등장인물은 "c:인물 key"
     * @param role   한 줄 소개(화면에 보인다)
     * @param brief  프롬프트에 넣는 소개
     * @param reason 왜 거기 있나(유저가 적음). 비면 AI가 정한다
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Role(String key, String name, String role, String brief, String weight, String reason) {
        /** 내 행동으로 결과가 갈린다 / 곁에서 거든다, 크게 흔들 때만 바뀐다 / 지켜본다, 결과는 그대로다. */
        public static final String MAIN = "MAIN";
        public static final String SUB = "SUB";
        public static final String EXTRA = "EXTRA";

        static Role of(Me me) {
            return new Role(key(me.name()), me.name(), me.role(), me.brief(), MAIN, "");
        }

        static String key(String name) { return "p:" + name; }

        /** 2026-12-30 이전 장면은 미성년 페르소나의 key 끝에 |minor가 붙어 있다 — 떼야 같은 사람으로 이어진다. */
        public Role {
            if (key != null && key.startsWith("p:") && key.endsWith("|minor")) key = key.substring(0, key.length() - 6);
        }

        // is·get으로 시작하면 JSON에 섞여 저장된다
        public String castKey() { return key.startsWith("c:") ? key.substring(2) : null; }
        public boolean extra() { return EXTRA.equals(weight); }
        public boolean sub() { return SUB.equals(weight); }
        boolean same(Role o) { return o != null && key.equals(o.key()); }
    }
}
