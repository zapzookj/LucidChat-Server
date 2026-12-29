package com.spring.aichat.service.novel;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** [docs/76] 구조화 출력 스키마. 모든 칸이 필수고 additionalProperties는 막는다(구조화 출력 규칙). */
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
            "title", str("들어가는 행동, 16자 안팎"), "sub", str("그 자리가 어떤 자리인지 한 문장, 해요체"),
            "opening", str("첫 장면 연출 메모. 어디서 누가 무엇을 하다 나와 마주치는지"));
        Map<String, Object> ep = obj(
            "title", str("에피소드 제목, 12자 안팎"), "place", en(places), "time", en(List.of("day", "sunset", "night")),
            "lead", en(cast), "emo", en(List.of("neutral", "joy", "sad", "angry", "shy", "surprise", "relax", "panic")),
            "who", arr(en(cast), "그 자리에 있는 인물"),
            "pre", str("지금 벌어지려는 일, 2~3문장. 결과는 쓰지 않는다"),
            "hint", str("이대로 두면 어떻게 될지 보이는 조짐 한 문장. 결과를 말하지 않는다"),
            "def", str("플레이어가 없으면 실제로 이렇게 된다, 2~3문장, 과거형"),
            "question", str("플레이어의 행동으로 갈리는 물음 한 문장"),
            "doors", arr(door, "정확히 2개"));
        return obj("chapterNo", num("장 번호"), "name", str("장 제목, 8자 안팎"), "date", str("날짜나 계절, 10자 안팎"),
            "episodes", arr(ep, "2개. 가장 큰 고비인 장만 3개"),
            "news", arr(news(), "이 장이 끝난 뒤 퍼지는 소식 2~3개"),
            "people", arr(status(cast), "이 장이 끝난 뒤 모든 인물의 근황"),
            "away", arr(away(cast), "이 장이 끝난 뒤 한동안 만날 수 없는 인물. 없으면 빈 배열"));
    }

    static Map<String, Object> plan(List<String> cast, List<String> places) {
        return obj("title", str("작품 제목, 14자 안팎"), "spine", str("처음부터 결말까지의 큰 줄기, 6~10문장"),
            "chapters", arr(chapter(cast, places), "모든 장"));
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
            "rich", str("결말까지의 줄거리, 8~12문장"), "meRole", str("이 이야기에서 플레이어의 처지, 14자 안팎"),
            "wants", arr(obj("who", en(cast), "want", str("이 이야기에서 바라는 것 한 문장")), "모든 인물"));
    }

    static Map<String, Object> pitches() {
        return obj("pitches", arr(obj("t", str("제목"), "s", str("이야기 소개 두 문장"), "tag", str("열쇠말 2~3개, ' · '로 잇는다"),
            "why", str("어느 인물·세계 설정에서 나왔는지, '~에서'로 끝낸다")), "서로 결이 다른 3개"));
    }
}
