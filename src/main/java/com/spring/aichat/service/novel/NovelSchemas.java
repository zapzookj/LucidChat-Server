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

    static Map<String, Object> chapter(List<String> cast, List<String> places) {
        Map<String, Object> door = obj(
            "who", en(plus(cast, "none")), "whoName", str("who가 none일 때 부를 이름(예: 부두 관리인), 아니면 빈칸"),
            "title", str("들어가는 행동, 16자 안팎. '~한다'로 끝낸다(예: 화물칸 문을 잡아 준다)"),
            "sub", str("거기서 무엇을 보고 듣게 되는지 한 문장, 해요체. '~자리예요', '~곁이에요'로 끝내지 않는다. 결과나 인물의 결심은 말하지 않는다"),
            "opening", str("첫 장면 연출 메모. 어디서 누가 무엇을 하다 나와 마주치는지"));
        Map<String, Object> ep = obj(
            "title", str("에피소드 제목, 12자 안팎"), "place", en(places), "time", en(List.of("day", "sunset", "night")),
            "lead", en(cast), "emo", en(List.of("neutral", "joy", "sad", "angry", "shy", "surprise", "relax", "panic")),
            "who", arr(en(cast), "그 자리에 있는 인물, 많아야 4명"),
            "pre", str("지금 벌어지려는 일, 2~3문장. 결과는 쓰지 않는다"),
            "hint", str("눈에 띄는 이상한 점 한 문장. 거기서 무엇이 밝혀지는지, 누가 어떻게 하는지는 말하지 않는다"),
            "def", str("플레이어가 없으면 실제로 이렇게 된다, 2~3문장, 과거형"),
            "question", str("플레이어의 행동으로 갈리는 물음 한 문장. 인물이 이렇게 할지 저렇게 할지"),
            "doors", arr(door, "정확히 2개"));
        return obj("chapterNo", num("장 번호"), "name", str("장 제목, 8자 안팎"), "date", str("날짜나 계절, 10자 안팎"),
            "episodes", arr(ep, "2개. 가장 큰 고비인 장만 3개"),
            "news", arr(news(), "이 장이 끝난 뒤 퍼지는 소식 2~3개"),
            "people", arr(status(cast), "이 장이 끝난 뒤 모든 인물의 근황"),
            "away", arr(away(cast), "이 장이 끝난 뒤 한동안 만날 수 없는 인물. 없으면 빈 배열"));
    }

    static Map<String, Object> outline(int chapters, List<String> cast) {
        Map<String, Object> scene = obj("who", arr(str("이름"), "그 자리에 있는 사람. 인물표의 인물이 한 명은 있다"),
            "run", str("누가 무엇을 하려다 어떻게 끝나는가, 2~3문장. 결과를 분명히 적는다"), "title", str("에피소드 제목, 12자 안팎. 일이 시작되기 전에 이미 거기 있는 물건이나 장소의 이름. 하게 될 일과 결과는 드러내지 않는다"));
        Map<String, Object> step = obj("no", num("장 번호"), "name", str("장 제목, 8자 안팎. 이 장에서 무엇이 결정나는지 드러내지 않는다"), "date", str("날짜나 계절, 10자 안팎"),
            "move", str("이 장이 끝나면 앞 장과 무엇이 돌이킬 수 없이 달라지는가, 한 문장"), "episodes", arr(scene, "2개. 부의 마지막 장처럼 큰 고비만 3개"),
            "keep", str("이 장이 끝난 때의 사실, 2~3문장. 첫 장부터 얼마나 지났는지, 중요한 물건이 누구에게 있는지, 누가 무엇을 새로 알게 됐고 누가 아직 모르는지, 누가 어디로 갔는지"));
        return obj("title", str("작품 제목, 14자 안팎"), "question", str("작품 전체를 끌고 가는 질문 한 문장"),
            "truth", str("이야기가 시작되기 전에 벌어진 일의 진상. 누가 무엇을 왜 했고 누가 어디까지 아는가, 4~6문장"),
            "force", str("맞서는 힘이 누구고, 무엇을 옳다고 믿으며, 부마다 어떤 차례로 움직이는가, 4~6문장"),
            "spine", str("처음부터 결말까지의 줄거리. 부마다 3~4문장. 결말은 질문에 어떤 답이 났고 무엇을 치렀는지까지"),
            "folks", arr(obj("name", str("이름"), "who", str("어떤 사람인가, 한 문장. 성인"), "want", str("무엇을 바라는가, 한 문장")), "인물표에 없는 사람 " + (cast.size() > 8 ? "0~3명. 인물표의 인물이 맡을 수 있는 몫이면 새로 만들지 않는다" : "2~6명")),
            "arcs", arr(obj("who", en(cast), "text", str("주연은 처음에 바라는 것 → 저지르는 잘못 → 잃는 것 → 끝에 달라진 모습, 두세 문장. 조연은 바라는 것과 그 사람이 아니면 안 되는 일이 몇 장에서 벌어지는지, 한두 문장"), "part", en(List.of("주연", "조연"))), "인물표의 모든 인물, 한 사람에 하나씩 " + cast.size() + "개"),
            "threads", arr(obj("what", str("물건·말·의문 하나와, 거둘 때 뜻이 어떻게 바뀌는가"), "plant", num("심는 장"), "pay", num("거두는 장")), "6~10개. 부를 건너가는 것이 절반을 넘는다"),
            "chapters", arr(step, "정확히 " + chapters + "개, 1장부터 차례로"));
    }

    static Map<String, Object> part(List<String> cast, List<String> places, int size) {
        return obj("chapters", arr(chapter(cast, places), "맡은 장 정확히 " + size + "개, 차례로"));
    }

    static Map<String, Object> flow(List<String> cast, List<String> places) {
        Map<String, Object> course = obj("no", num("장 번호"), "same", bool("원래 이야기를 그대로 써도 모순이 없으면 true"),
            "line", str("그 장이 어떻게 흘러가는지 한두 문장"));
        return obj("news", arr(news(), "방금 끝난 장 뒤에 퍼지는 소식 2~3개"),
            "away", arr(away(cast), "지금부터 다음 장이 열리기 전까지 만날 수 없는 인물"),
            "next", chapter(cast, places), "course", arr(course, "다음 장보다 뒤의 모든 장"));
    }

    static Map<String, Object> judge(List<String> cast) {
        return obj("answer", str("물음의 답 한 문장"),
            "moved", bool("이 결과 때문에 원래 이야기의 뒤 장이 그대로는 성립하지 않으면 true"),
            "sum", str("이 장면에서 일어난 일, 2문장, 과거형. 플레이어는 주어를 생략하거나 '나'로 쓴다"),
            "people", arr(status(cast), "이 장면으로 처지나 마음이 달라진 인물만"),
            "left", str("이 장면이 뒤에 남긴 것 한 문장, 40자 안팎, 해요체. 누가 무엇을 기억하는지, 누구에게 무엇이 남았는지(예: 문지기가 젖은 손수건을 갖고 있어요)"),
            "facts", arr(str("뒤 이야기가 지켜야 할 사실 한 줄 — 약속, 들킨 비밀, 건넨 물건, 생긴 상처"), "0~6개"));
    }

    static Map<String, Object> reasons() {
        return obj("reasons", arr(str("그 자리에 있는 까닭 한 문장, 45자 안팎, 현재형. 이름으로 시작한다"), "서로 결이 다른 3개"));
    }

    static Map<String, Object> inside() {
        return obj("want", str("지금 이 인물이 바라는 것 한두 문장, 해요체"), "secret", str("지금 이 인물만 알고 남에게 숨기는 것 한두 문장, 해요체"));
    }

    static Map<String, Object> enrich(List<String> cast) {
        return obj("title", str("작품 제목"), "blurb", str("독자가 읽을 첫머리, 3~4문장. 결말은 숨긴다"),
            "parts", arr(obj("text", str("이 부의 줄거리, 5~7문장. 누가 무엇을 왜 하고 그래서 어떻게 됐는지. 마지막 부는 결말까지"),
                "teaser", str("독자에게 보일 한 문장, 40자 안팎. 이 부에서 판이 어떻게 바뀌는지 궁금하게. 뒤에 밝혀질 진상과 결말은 말하지 않는다"), "name", str("부 제목, 10자 안팎")), "정확히 4개, 1부부터 차례로"), "meRole", str("이 이야기에서 플레이어의 처지, 14자 안팎. 나이는 적지 않는다"),
            "wants", arr(obj("who", en(cast), "want", str("이 이야기에서 바라는 것 한 문장")), "모든 인물"));
    }

    static Map<String, Object> pitches() {
        return obj("pitches", arr(obj("t", str("작품 제목"),
            "s", str("작품 소개, 3~4문장. 이 세계에 무슨 일이 닥쳤고, 누가 무엇을 걸고 누구와 맞서는가"),
            "q", str("작품을 끝까지 끌고 가는 질문 한 문장"),
            "parts", arr(obj("text", str("이 부에서 벌어지는 가장 큰 일과 그 때문에 바뀌는 판, 한두 문장, 90자 안팎"), "name", str("부 제목, 10자 안팎")), "정확히 4개. 4부는 마지막에 무엇과 맞서고 무엇을 골라야 하는지까지만 쓰고 결말은 말하지 않는다"),
            "tag", str("열쇠말 2~3개, ' · '로 잇는다"),
            "why", str("어느 인물·세계 설정에서 나왔는지, '~에서'로 끝낸다")), "서로 결이 다른 3개"));
    }
}
