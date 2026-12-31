package com.spring.aichat.service.novel;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * [docs/76] 구조화 출력 스키마. 모든 칸이 필수고 additionalProperties는 막는다(구조화 출력 규칙).
 * 여러 개를 받는 칸은 항목이 긴 글로 끝나지 않게 한다 — 첫 항목에서 멈추는 수가 있다(공식 문서).
 */
final class NovelSchemas {

    private NovelSchemas() {}

    static Map<String, Object> str(String desc) { return Map.of("type", "string", "description", desc); }
    static Map<String, Object> en(List<String> values) { return Map.of("type", "string", "enum", values); }
    static Map<String, Object> bool(String desc) { return Map.of("type", "boolean", "description", desc); }
    static Map<String, Object> num(String desc) { return Map.of("type", "integer", "description", desc); }
    static Map<String, Object> arr(Map<String, Object> item, String desc) { return Map.of("type", "array", "items", item, "description", desc); }

    static Map<String, Object> obj(Object... kv) {
        Map<String, Object> props = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) props.put((String) kv[i], kv[i + 1]);
        Map<String, Object> o = new LinkedHashMap<>();
        o.put("type", "object");
        o.put("properties", props);
        o.put("required", List.copyOf(props.keySet()));
        o.put("additionalProperties", false);
        return o;
    }

    /** 카드에서 가장 크게 보이는 글이다. 뜻은 NovelPrompts.STYLE과 같다. */
    private static final String TITLE = "장면 제목, 16자 안팎. 여기서 벌어지려는 일을 한눈에 당기게 줄인 말. 장소 이름만 쓰지 않는다(장소는 따로 보인다). 어떻게 끝나는지는 드러내지 않는다";
    private static final String SIZE = "A는 주인공이 무엇을 하느냐로 이야기가 크게 갈리는 장면, B는 이 장의 흐름이나 한 사람의 앞일이 바뀔 수 있는 장면, C는 큰일 없이 가볍게 들르는 장면";
    private static final String TOGETHER = "바로 앞 장면과 같은 시각에 다른 곳에서 벌어져 둘 중 하나에만 갈 수 있으면 true. 드물다. 장의 첫 장면과 C는 언제나 false";

    private static Map<String, Object> size(String desc) { return Map.of("type", "string", "enum", List.of("A", "B", "C"), "description", desc); }

    private static List<String> plus(List<String> l, String... more) {
        return java.util.stream.Stream.concat(l.stream(), Arrays.stream(more)).toList();
    }

    private static Map<String, Object> status(List<String> cast) {
        return obj("who", en(cast), "text", str("근황 한 줄, 28자 안팎"));
    }

    private static Map<String, Object> away(List<String> cast) {
        return obj("who", en(cast), "why", str("못 만나는 이유, 16자 안팎"));
    }

    private static Map<String, Object> news() {
        return obj("a", str("누가 전하는지 또는 어디 소식인지"), "b", str("소식 한두 문장"));
    }

    /** hero = 주인공 중심으로 짠 이야기인가 */
    static Map<String, Object> chapter(List<String> cast, List<String> places, boolean hero) {
        Map<String, Object> door = obj(
            "who", en(plus(cast, "none")), "whoName", str("who가 none일 때 부를 이름(예: 부두 관리인), 아니면 빈칸"),
            "title", str("들어가는 행동, 16자 안팎. '~한다'로 끝낸다(예: 화물칸 문을 잡아 준다)"),
            "sub", str("거기서 무엇을 보고 듣게 되는지 한 문장, 해요체. '~자리예요', '~곁이에요'로 끝내지 않는다. 결과나 인물의 결심은 말하지 않는다"),
            "opening", str("첫 장면 연출 메모. 어디서 누가 무엇을 하다 나와 마주치는지"));
        Map<String, Object> ep = obj(
            "title", str(TITLE), "size", size(SIZE), "together", bool(TOGETHER), "place", en(places), "time", en(List.of("day", "sunset", "night")),
            "lead", Map.of("type", "string", "enum", cast, "description", "이 장면의 중심 인물. pre에서 먼저 움직이는 사람이고 카드에 그림으로 보인다"), "emo", en(List.of("neutral", "joy", "sad", "angry", "shy", "surprise", "relax", "panic")),
            "who", arr(en(cast), "그 자리에 있는 인물, 많아야 4명"),
            "pre", str(hero ? "지금 벌어지려는 일과 주인공이 그 자리에 갈 까닭, 2~3문장. 결과도, 주인공의 행동도 쓰지 않는다" : "지금 벌어지려는 일, 2~3문장. 결과는 쓰지 않는다"),
            "hint", str("눈에 띄는 이상한 점 한 문장. 거기서 무엇이 밝혀지는지, 누가 어떻게 하는지는 말하지 않는다"),
            "def", str(hero ? "주인공이 그 자리에 가지 않으면 실제로 이렇게 된다, 2~3문장, 과거형. 인물들이 한 일만 쓴다" : "플레이어가 없으면 실제로 이렇게 된다, 2~3문장, 과거형"),
            "question", str((hero ? "주인공" : "플레이어") + "의 행동으로 갈리는 물음 한 문장. 인물이 이렇게 할지 저렇게 할지"),
            "doors", arr(door, "정확히 1개"));
        Map<String, Object> idea = obj("size", size("하나는 C, 하나는 B나 A"), "title", str("장면 제목, 14자 안팎"), "who", arr(en(cast), "1~3명. 이 장까지 이야기에 나온 인물"),
            "place", en(places), "say", str("무슨 일이 벌어지는지 한두 문장, 60자 안팎. 결과는 쓰지 않는다"));
        return obj("chapterNo", num("장 번호"), "name", str("장 제목, 8자 안팎"), "date", str("날짜나 계절, 10자 안팎"),
            "episodes", arr(ep, "시간 차례로. 보통 2~4개, 이야기의 박자에 따라 1개나 5개"),
            "news", arr(news(), "이 장이 끝난 뒤 퍼지는 소식 2~3개"),
            "people", arr(status(cast), "이 장이 끝난 뒤 모든 인물의 근황"),
            "away", arr(away(cast), "이 장이 끝난 뒤 다음 장 동안 어디에도 없어 만날 수 없는 인물. 다음 장에 나오는 인물은 적지 않는다. 없으면 빈 배열"),
            "ideas", arr(idea, "정확히 2개. 독자가 이 장에 스스로 끼워 넣어 볼 만한 장면. 이 장에 이미 있는 장면과 겹치지 않고 벌어질 큰일을 앞지르지 않는다"));
    }

    /** 스토리 모드의 5종과 뜻이 같다. 뜻은 NovelPrompts.BONDS에 있다. */
    private static final Map<String, Object> BOND = obj("intimacy", num("친밀도. 속 이야기를 나눈 만큼"), "affection", num("호감도. 사랑으로 끌리는 마음. 가족 사이의 정은 친밀도와 신뢰도로 적는다"),
        "dependency", num("의존도. 기대는 만큼"), "playfulness", num("장난기. 농담이 오가는 만큼"), "trust", num("신뢰도. 말을 믿는 만큼"),
        "tag", str("지금 사이를 부르는 짧은 말, 12자 안팎(예: 말 안 듣는 막내, 빚을 진 은인). 모르는 사이면 빈칸"));

    static Map<String, Object> outline(int chapters, List<String> cast) {
        Map<String, Object> scene = obj("who", arr(str("이름"), "그 자리에 있는 사람(주인공은 빼고 적는다). 인물표의 인물이 한 명은 있다"),
            "run", str("주인공이 이 자리에 갈 까닭 한 문장, 그리고 주인공이 가지 않으면 누가 무엇을 하다 어떻게 끝나는지 2~3문장. 결과를 분명히 적는다"), "size", size(SIZE), "together", bool(TOGETHER), "title", str(TITLE));
        Map<String, Object> step = obj("no", num("장 번호"), "name", str("장 제목, 8자 안팎. 이 장에서 무엇이 결정나는지 드러내지 않는다"), "date", str("날짜나 계절, 10자 안팎"),
            "move", str("이 장이 끝나면 앞 장과 무엇이 돌이킬 수 없이 달라지는가, 한 문장"), "episodes", arr(scene, "시간 차례로. 보통 2~4개, 이야기의 박자에 따라 1개나 5개"),
            "keep", str("이 장이 끝난 때의 사실, 2~3문장. 첫 장부터 얼마나 지났는지, 중요한 물건이 누구에게 있는지, 누가 무엇을 새로 알게 됐고 누가 아직 모르는지, 누가 어디로 갔는지"));
        return obj("title", str("작품 제목, 14자 안팎"), "question", str("작품 전체를 끌고 가는 질문 한 문장. 주인공이 바라는 것이나 잃을 것에서 나온다"),
            "truth", str("이야기가 시작되기 전에 벌어진 일. 주인공의 처지가 왜 이렇게 됐고, 누가 무엇을 왜 했고, 누가 어디까지 아는가, 2~6문장. 감춰진 것이 없으면 없다고 적는다"),
            "force", str("맞서는 힘이 누구고, 무엇을 옳다고 믿으며, 주인공과 무엇을 두고 부딪치고, 부마다 어떤 차례로 움직이는가, 4~6문장"),
            "spine", str("처음부터 결말까지의 줄거리. 부마다 3~4문장. 주인공에게 무엇이 닥치고 둘레가 어떻게 움직이는지로 쓴다. 결말은 주인공이 무엇을 골라야 하는지와, 고르지 않으면 어떤 답이 나고 무엇을 치르는지까지"),
            "folks", arr(obj("name", str("이름"), "who", str("어떤 사람인가, 한 문장"), "want", str("무엇을 바라는가, 한 문장")), "인물표에 없는 사람 " + (cast.size() > 8 ? "0~3명. 인물표의 인물이 맡을 수 있는 몫이면 새로 만들지 않는다" : "2~6명")),
            "arcs", arr(obj("who", en(cast), "tie", str("이야기가 시작될 때 주인공과의 사이. 누구고, 서로 무엇을 알고, 무엇이 걸려 있는지 한두 문장. 독자가 처음부터 읽는 글이니 주인공도 아는 것만 적는다. 모르는 사이면 '처음 만나는 사이'"), "bond", BOND, "text", str("주연은 처음에 바라는 것 → 저지르는 잘못 → 잃는 것 → 주인공과의 사이가 어디까지 달라질 수 있는지, 두세 문장. 조연은 바라는 것과 맡는 일이 몇 장에서 벌어지는지, 한두 문장. 이야기에 안 나오는 인물은 어디서 무엇을 하며 지내는지 한 문장"), "part", en(List.of("주연", "조연", "안 나옴"))), "인물표의 모든 인물, 한 사람에 하나씩 " + cast.size() + "개"),
            "threads", arr(obj("what", str("앞에서 보여 두는 물건·말·의문 하나와, 뒤에서 그것이 어떻게 쓰이는가"), "plant", num("심는 장"), "pay", num("거두는 장")), "4~8개. 부를 건너가는 것이 절반을 넘는다"),
            "parts", arr(str("부 제목, 10자 안팎. 결과를 드러내지 않는다"), "정확히 4개, 1부부터 차례로"),
            "chapters", arr(step, "정확히 " + chapters + "개, 1장부터 차례로"));
    }

    /** @param mid 앞 장이 있는 부인가 — 방금 끝난 장 뒤의 소식도 실제에 맞춰 다시 적는다 */
    static Map<String, Object> part(List<String> cast, List<String> places, int size, boolean mid) {
        if (mid) return obj("news", arr(news(), "방금 끝난 장 뒤에 퍼지는 소식 2~3개"),
            "away", arr(away(cast), "맡은 첫 장 동안 어디에도 없어 만날 수 없는 인물. 그 장에 나오는 인물은 적지 않는다. 없으면 빈 배열"),
            "chapters", arr(chapter(cast, places, true), "맡은 장 정확히 " + size + "개, 차례로"));
        return obj("chapters", arr(chapter(cast, places, true), "맡은 장 정확히 " + size + "개, 차례로"));
    }

    static Map<String, Object> flow(List<String> cast, List<String> places, boolean hero) {
        Map<String, Object> course = obj("no", num("장 번호"), "same", bool("원래 이야기를 그대로 써도 모순이 없으면 true"),
            "line", str("그 장이 어떻게 흘러가는지 한두 문장"));
        return obj("news", arr(news(), "방금 끝난 장 뒤에 퍼지는 소식 2~3개"),
            "away", arr(away(cast), "다시 쓰는 장 동안 어디에도 없어 만날 수 없는 인물. 그 장에 나오는 인물은 적지 않는다"),
            "next", chapter(cast, places, hero), "course", arr(course, "다음 장보다 뒤에 이미 써 둔 모든 장. 없으면 빈 배열"));
    }

    static Map<String, Object> end(List<String> cast) {
        return obj("title", str("결말의 제목, 14자 안팎"), "text", str("결말. 1200~1800자, 6~10문단. 문단은 빈 줄로 나눈다"),
            "people", arr(obj("who", en(cast), "text", str("그 뒤 어떻게 지내는지 한 문장, 40자 안팎")), "이야기에서 비중 있게 나온 인물만"));
    }

    /**
     * @param rest 같은 장에 아직 남아 있는 장면의 key
     * @param me   줄거리에서 플레이어를 부르는 말
     */
    static Map<String, Object> judge(List<String> cast, List<String> rest, String me) {
        Map<String, Object> o = judge(cast, me);
        if (rest.isEmpty()) return o;
        @SuppressWarnings("unchecked") Map<String, Object> p = new LinkedHashMap<>((Map<String, Object>) o.get("properties"));
        p.put("later", arr(obj("key", en(rest), "pre", str("고쳐 쓴 상황, 2~3문장. 결과는 쓰지 않는다"), "def", str("플레이어가 그 자리에 가지 않으면 이렇게 된다, 2~3문장, 과거형")),
            "이 장에 남은 장면 가운데 이번 일 때문에 원래 글이 사실과 어긋나게 된 것만. 어긋나지 않으면 빈 배열"));
        return obj(p.entrySet().stream().flatMap(e -> java.util.stream.Stream.of((Object) e.getKey(), e.getValue())).toArray());
    }

    private static Map<String, Object> judge(List<String> cast, String me) {
        return obj("answer", str("물음의 답 한 문장"),
            "moved", bool("이 결과 때문에 원래 이야기의 뒤 장이 그대로는 성립하지 않으면 true"),
            "sum", str("이 장면에서 일어난 일, 2문장, 과거형. 플레이어는 주어를 생략하거나 '" + me + "'(으)로 쓴다"),
            "people", arr(status(cast), "이 장면으로 처지나 마음이 달라진 인물만"),
            "left", str("이 장면이 뒤에 남긴 것 한 문장, 40자 안팎, 해요체. 누가 무엇을 기억하는지, 누구에게 무엇이 남았는지(예: 문지기가 젖은 손수건을 갖고 있어요)"),
            "facts", arr(str("뒤 이야기가 지켜야 할 사실 한 줄 — 약속, 들킨 비밀, 건넨 물건, 생긴 상처"), "0~6개"));
    }

    static Map<String, Object> heroes() {
        return obj("heroes", arr(obj("name", str("이름. 이 세계에 어울리게"), "who", str("어떤 사람인가, 2~3문장. 성별, 하는 일, 이 세계에서의 처지, 지금 곤란한 일 하나"),
            "want", str("무엇을 바라는가, 한 문장, 40자 안팎"), "age", num("나이. 이 세계와 인물들에 어울리게")), "서로 처지가 다른 3명"));
    }

    static Map<String, Object> reasons() {
        return obj("reasons", arr(str("그 자리에 있는 까닭 한 문장, 45자 안팎, 현재형. 이름으로 시작한다"), "서로 결이 다른 3개"));
    }

    static Map<String, Object> inside() {
        return obj("want", str("지금 이 인물이 바라는 것 한두 문장, 해요체"), "secret", str("지금 이 인물만 알고 남에게 숨기는 것 한두 문장, 해요체"));
    }

    /** @param fix 이미 짠 줄거리를 부탁대로 고치는가 */
    static Map<String, Object> enrich(List<String> cast, boolean fix) {
        Map<String, Object> o = enrich(cast);
        if (!fix) return o;
        @SuppressWarnings("unchecked") Map<String, Object> p = new LinkedHashMap<>((Map<String, Object>) o.get("properties"));
        // 살 붙일 때의 설명을 그대로 두면 부탁과 부딪힌다 — "더 밝게"라고 해도 적힌 분위기를 지키고, 지운 힘을 다시 준다
        p.put("tone", str("이 작품이 어떤 맛으로 읽히는지 두세 문장. 부탁이 분위기를 바꾸면 거기에 맞게 고치고, 아니면 지금의 '분위기' 글을 그대로 옮긴다"));
        p.put("power", str("주인공에게 새로 준 힘 한두 문장, '~한다'로 끝낸다. 부탁이 힘을 바꾸거나 더하면 거기에 맞게 쓰고, 아니면 지금 글을 그대로 옮긴다. 지금 없으면 빈칸"));
        @SuppressWarnings("unchecked") Map<String, Object> parts = new LinkedHashMap<>((Map<String, Object>) p.get("parts")), part = (Map<String, Object>) parts.get("items");
        @SuppressWarnings("unchecked") Map<String, Object> cells = new LinkedHashMap<>((Map<String, Object>) part.get("properties"));
        cells.put("text", str("이 부의 줄거리. 부탁과 상관없는 부는 지금 글을 한 글자도 바꾸지 않고 옮긴다. 고치는 부도 필요한 문장만 바꾼다"));
        parts.put("items", obj(cells.entrySet().stream().flatMap(e -> java.util.stream.Stream.of((Object) e.getKey(), e.getValue())).toArray()));
        p.put("parts", parts);
        p.put("note", str("무엇을 고쳤는지 독자에게 알리는 한 문장, 50자 안팎, 해요체. 부탁에 없던 비밀이나 결말은 말하지 않는다"));
        return obj(p.entrySet().stream().flatMap(e -> java.util.stream.Stream.of((Object) e.getKey(), e.getValue())).toArray());
    }

    private static Map<String, Object> enrich(List<String> cast) {
        return obj("tone", str("이 작품이 어떤 맛으로 읽히는지 두세 문장, '~한다'로 끝낸다. 독자가 분위기를 적었으면 그 말이 이 세계와 이 주인공에게서 무엇을 뜻하는지 풀어 쓴다. 적은 말을 빠뜨리거나 뒤집지 않는다. 뒤에 벌어질 일은 말하지 않는다"),
            "power", str("분위기가 주인공의 남다른 힘이나 재주를 바라는데 주인공 소개에 없을 때만, 주인공이 처음부터 지닌 그 힘. 무엇을 어디까지 할 수 있는지 한두 문장, '~한다'로 끝낸다. 소개에 이미 있거나 필요 없으면 빈칸"),
            "question", str("작품을 끝까지 끌고 가는 질문 한 문장. 메모에 적혀 있으면 그대로 옮긴다"),
            "title", str("작품 제목"), "blurb", str("독자가 읽을 첫머리, 3~4문장. 결말은 숨긴다"),
            "parts", arr(obj("text", str("이 부의 줄거리, 5~7문장. 주인공에게 무엇이 닥치고, 누가 무엇을 왜 하고, 그래서 판이 어떻게 됐는지. 마지막 부는 주인공이 무엇을 골라야 하는지와, 고르지 않으면 어떻게 끝나는지까지"),
                "teaser", str("독자에게 보일 한 문장, 40자 안팎. 이 부에서 판이 어떻게 바뀌는지 궁금하게. 뒤에 밝혀질 진상과 결말은 말하지 않는다"), "name", str("부 제목, 10자 안팎")), "정확히 4개, 1부부터 차례로"), "meRole", str("이 이야기에서 주인공의 처지, 14자 안팎. 나이는 적지 않는다"),
            "wants", arr(obj("who", en(cast), "want", str("이 이야기에서 바라는 것 한 문장. 주인공과 어떻게 얽히는지가 보이게")), "이 이야기에 나오는 인물만"));
    }

    static Map<String, Object> pitches() {
        return obj("pitches", arr(obj("t", str("작품 제목"),
            "s", str("작품 소개, 3~4문장. 주인공이 어떤 처지고, 무슨 일이 닥쳤고, 무엇을 걸고 누구와 맞서게 되는가. 인물 이름은 넷까지"),
            "q", str("작품을 끝까지 끌고 가는 질문 한 문장"),
            "parts", arr(obj("text", str("이 부에서 주인공에게 닥치는 가장 큰 일과 그 때문에 바뀌는 판, 한두 문장, 90자 안팎"), "name", str("부 제목, 10자 안팎")), "정확히 4개. 4부는 마지막에 무엇과 맞서고 무엇을 골라야 하는지까지만 쓰고 결말은 말하지 않는다"),
            "tag", str("열쇠말 2~3개, ' · '로 잇는다")), "닥치는 일과 걸린 것이 서로 다른 3개"));
    }
}
