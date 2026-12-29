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
                        List<String> bans, Boolean original) {
        public boolean fromOriginal() { return Boolean.TRUE.equals(original); }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record World(String kind, String ref, String name, String brief, List<String> rules) {}

    /** 주인공(유저). */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Me(String name, String role, String brief) {}

    /**
     * @param toMe  이야기가 시작될 때 주인공과의 사이
     * @param start 이야기가 시작될 때 근황(화면에 보인다)
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Cast(String key, String name, String seal, String role, String age, String look, String personality,
                       String speech, List<String> lines, String want, String secret, String toMe, String start,
                       Long characterId, String slug, String img, String thumb) {}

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

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Plan(String title, String spine, List<Chapter> chapters) {}

    /** people·news·away는 이 장이 <b>끝난 뒤</b>의 모습(주인공이 없었을 때)이다. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Chapter(int no, String name, String date, List<Episode> episodes, List<News> news,
                          List<Status> people, List<Away> away) {}

    /** def = 주인공이 없으면 이렇게 된다(지나간 뒤에만 보인다). hint = 그 전에 보이는 조짐. question = 이 자리에서 갈리는 것. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Episode(String key, String title, String place, String time, String lead, String emo, List<String> who,
                          String pre, String hint, String def, String question, List<Door> doors) {}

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

    /** flows의 키 c = 'c장이 끝나고 c+1장이 열리는 사이'. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record State(Map<String, Flow> flows) {}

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

    /** me면 text, ai면 beats·choices·text(모델 원문)를 쓴다. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Msg(String role, String text, List<Beat> beats, List<String> choices) {}

    /** left = 뒤에 남은 것 한 문장(화면에 보인다). 옛 장면에는 없다. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Result(String sum, String answer, boolean moved, List<Status> people, List<String> facts, String left) {}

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

        static Role of(Me me) { return new Role("p:" + me.name(), me.name(), me.role(), me.brief(), MAIN, ""); }

        // is·get으로 시작하면 JSON에 섞여 저장된다
        public String castKey() { return key.startsWith("c:") ? key.substring(2) : null; }
        public boolean extra() { return EXTRA.equals(weight); }
        public boolean sub() { return SUB.equals(weight); }
        boolean same(Role o) { return o != null && key.equals(o.key()); }
    }
}
