package com.spring.aichat.service.novel;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.spring.aichat.config.*;
import com.spring.aichat.external.GoogleAiClient;
import com.spring.aichat.service.llmroute.GoogleFirst;
import com.spring.aichat.service.novel.NovelDocs.*;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * [docs/74 §8] 실제 호출 — 작품 모드의 스키마·출력 길이가 Neon에 맞는지. {@code NOVEL_LIVE=outline|part|judge}를 줘야 돈다(값이 든다).
 * 설계도는 {@code NOVEL_LIVE_DIR}에 남기고 장 쓰기가 그것을 읽는다. 인물·세계는 이 시험을 위해 지어낸 것이다.
 */
class NovelGoogleLiveTest {

    static final ObjectMapper OM = new ObjectMapper().configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    static Setup setup() {
        String[][] who = {{"서린", "등대지기", "말수가 적고 고집이 세다"}, {"도담", "연락선 선장", "농담으로 불안을 감춘다"}, {"해온", "섬 의사", "원칙을 앞세우다 후회한다"},
            {"미루", "우편배달부", "소문을 다 안다"}, {"가을", "조선소 주인", "계산이 빠르고 정이 깊다"}, {"노을", "전직 측량사", "숨기는 것이 많다"}};
        List<Cast> cast = new ArrayList<>();
        for (int i = 0; i < who.length; i++) cast.add(new Cast("c" + i, who[i][0], who[i][0].substring(0, 1), who[i][1], "성인", "", who[i][2], "짧게 말한다", List.of(), "섬을 지키고 싶다", "", "", "", null, null, null, null, i < 2 ? Cast.LEAD : null, null));
        List<Place> places = new ArrayList<>();
        for (String[] p : new String[][]{{"light", "등대"}, {"dock", "부두"}, {"clinic", "진료소"}, {"yard", "조선소"}, {"post", "우체국"}, {"cliff", "북쪽 벼랑"}})
            places.add(new Place(p[0], p[1], p[1] + " 둘레", Map.of(), null, null));
        return new Setup("사라진 항로를 되찾으려는 한 해의 이야기", "", "잔잔하지만 뒤로 갈수록 조여 오는 미스터리",
            new World("", "", "안개섬", "뭍과 하루 한 번 연락선이 오가는 작은 섬. 삼 년 전부터 안개가 짙어지고 항로 하나가 지도에서 사라졌다.", List.of("안개가 짙은 날에는 배가 뜨지 않는다")),
            new Me("이안", "섬에 돌아온 해도 제작자", "섬에서 자랐고 뭍에서 해도를 그렸다. 아버지의 마지막 해도를 찾으러 왔다.", "아버지가 그린 마지막 항로가 진짜인지 확인하는 것", true),
            cast, places, List.of(), null, null);
    }

    static NovelLlmClient client() {
        GoogleAiClient g = new GoogleAiClient(new GoogleAiStudioProperties(System.getenv("GEMINI_API_KEY"), null, null, null, null, null), OM);
        return new NovelLlmClient(new ClaudeConsoleProperties("", null, null, null, null, null, null, null), props(), OM,
            new GoogleFirst(new GoogleFirstProperties(true, true, null, null, null, null, null, null), g, true));
    }

    static NovelProperties props() { return new NovelProperties(true, null, null, null, null, null, null, null, null, null, null, null, null, null); }

    static void only(String step) { Assumptions.assumeTrue(List.of(String.valueOf(System.getenv("NOVEL_LIVE")).split(",")).contains(step)); }
    static Path file() { return Path.of(System.getenv("NOVEL_LIVE_DIR"), "outline.json"); }

    @Test
    void 설계도() throws Exception {
        only("outline");
        Setup s = setup();
        long t = System.currentTimeMillis();
        Outline o = client().json("이야기 설계", props().planModel(), props().planEffort(), 96000, NovelPrompts.outlineSystem(), NovelPrompts.outlineUser(s, 20),
            NovelSchemas.outline(20, s.cast().stream().map(Cast::name).toList()), Outline.class, null);
        Files.writeString(file(), OM.writerWithDefaultPrettyPrinter().writeValueAsString(o));
        System.out.println("[LIVE] 설계도 " + (System.currentTimeMillis() - t) + "ms 장 " + o.chapters().size() + " 부 " + o.parts() + " 인물 " + o.arcs().size() + " 제목 " + o.title());
        assertEquals(20, o.chapters().size());
        assertTrue(o.chapters().stream().noneMatch(c -> NovelBook.nn(c.episodes()).isEmpty()));
    }

    @Test
    void 한_장_쓰기() throws Exception {
        only("part");
        Setup s = setup();
        Outline o = OM.readValue(Files.readString(file()), Outline.class);
        long t = System.currentTimeMillis();
        Map<?, ?> m = client().json("1장 쓰기", props().planModel(), props().draftEffort(), 48000, NovelPrompts.partSystem(), NovelPrompts.partUser(s, o, 1, 1, null),
            NovelSchemas.part(s.cast().stream().map(Cast::key).toList(), s.places().stream().map(Place::key).toList(), 1, false), Map.class, null);
        System.out.println("[LIVE] 한 장 " + (System.currentTimeMillis() - t) + "ms " + OM.writeValueAsString(m));
        Chapter c = OM.convertValue(((List<?>) m.get("chapters")).get(0), Chapter.class);
        assertFalse(NovelBook.normalize(c, 1, s).episodes().isEmpty());
    }

    @Test
    void 주인공_후보() {
        only("judge");
        Setup s = setup();
        Map<?, ?> m = client().json("주인공 후보", props().judgeModel(), "medium", 8000, NovelPrompts.heroSystem(), NovelPrompts.heroUser(s), NovelSchemas.heroes(), Map.class, null);
        System.out.println("[LIVE] 후보 " + m);
        assertEquals(3, ((List<?>) m.get("heroes")).size());
    }
}
