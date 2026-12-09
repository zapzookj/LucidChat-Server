package com.spring.aichat.service.illustration.scene;

import com.spring.aichat.config.SceneIllustrationProperties;
import com.spring.aichat.domain.character.Character;
import com.spring.aichat.domain.enums.CharacterSource;
import com.spring.aichat.domain.enums.Outfit;
import com.spring.aichat.dto.chat.AiJsonOutput;
import com.spring.aichat.external.FalSceneEditClient;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * [2026-12-10 docs/68 · 결정 §O] 일반 방 씬 i2i 경로 — 요청 본문, 참조 해석, 계획(참조 선택·순서), 프롬프트, 경로 게이트.
 */
class SceneI2iTest {

    private static SceneIllustrationProperties props(boolean i2iEnabled) {
        return new SceneIllustrationProperties(true, "manual", null, null, null, null,
            new SceneIllustrationProperties.I2i(i2iEnabled, null, null, null, null, null));
    }

    private static Character ugc(long id, String name, String imageUrl) {
        Character c = Character.createUgc(new Character.UgcCharacterSpec(
            1L, name, "ugc-" + id, "system", "model",
            "tagline", "desc", "role", null, "personality", "tone",
            "appearance", "clothing", "backstory", "core", "flaws", "quirks",
            "greeting", "intro", imageUrl, "https://thumb", "DEFAULT",
            null, null, "160cm", "likes", "dislikes", "hobby", "무드", "quote",
            "pink hair", "kuudere", null));
        ReflectionTestUtils.setField(c, "id", id);
        return c;
    }

    private static Character official(long id, String name, String slug, String defaultOutfit) {
        Character c = ugc(id, name, null);
        ReflectionTestUtils.setField(c, "source", CharacterSource.OFFICIAL);
        ReflectionTestUtils.setField(c, "slug", slug);
        ReflectionTestUtils.setField(c, "defaultOutfit", defaultOutfit);
        return c;
    }

    private static AiJsonOutput.SceneIllustrationSpec spec(String prose, AiJsonOutput.SceneCast... cast) {
        return new AiJsonOutput.SceneIllustrationSpec("cafe interior", "sitting", List.of(cast), prose);
    }

    private static AiJsonOutput.SceneCast hero(String ref) {
        return new AiJsonOutput.SceneCast(ref, "heroine", "female", "smile", "sitting");
    }

    // ━━━━━━━━━━ 요청 본문 ━━━━━━━━━━

    @Test
    @DisplayName("fal 요청 본문 — 확정 설정(medium·1536×864)과 참조 URL 순서를 그대로 싣는다")
    void inputCarriesConfirmedSettings() {
        Map<String, Object> body = FalSceneEditClient.input("p",
            List.of("https://a/1.png", "https://a/2.png"), "medium", 1536, 864);
        assertEquals("medium", body.get("quality"));
        assertEquals(Map.of("width", 1536, "height", 864), body.get("image_size"));
        assertEquals(List.of("https://a/1.png", "https://a/2.png"), body.get("image_urls"));
        assertEquals("opaque", body.get("background"));
        assertEquals(1, body.get("num_images"));
    }

    @Test
    @DisplayName("fal 요청 본문 — 참조 0장·3장·http·미지원 품질·16배수 아닌 크기는 거부")
    void inputRejectsInvalid() {
        assertThrows(IllegalArgumentException.class, () -> FalSceneEditClient.input("p", List.of(), "medium", 1536, 864));
        assertThrows(IllegalArgumentException.class, () -> FalSceneEditClient.input("p",
            List.of("https://a/1", "https://a/2", "https://a/3"), "medium", 1536, 864));
        assertThrows(IllegalArgumentException.class, () -> FalSceneEditClient.input("p", List.of("http://a/1"), "medium", 1536, 864));
        assertThrows(IllegalArgumentException.class, () -> FalSceneEditClient.input("p", List.of("https://a/1"), "ultra", 1536, 864));
        assertThrows(IllegalArgumentException.class, () -> FalSceneEditClient.input("p", List.of("https://a/1"), "medium", 1500, 864));
    }

    // ━━━━━━━━━━ 참조 해석 ━━━━━━━━━━

    @Test
    @DisplayName("공식 캐릭터 — 방 캐릭터는 방의 현재 의상, 동석 캐릭터는 기본 의상 스탠딩")
    void officialReferenceUsesOutfit() {
        SceneReferenceResolver resolver = new SceneReferenceResolver(props(true));
        Character airi = official(1L, "아이리", "airi", "MAID");
        Character rosetta = official(2L, "로제타", "rosetta", "DAILY");
        assertEquals("https://assets.lucid-chat.com/characters/airi/date_neutral.png",
            resolver.resolve(airi, Outfit.DATE, 1L));
        assertEquals("https://assets.lucid-chat.com/characters/rosetta/daily_neutral.png",
            resolver.resolve(rosetta, Outfit.DATE, 1L));
    }

    @Test
    @DisplayName("일반 방 참조에 시크릿 전용 의상(네글리제)은 쓰지 않는다 — 기본 의상으로 대체")
    void negligeeFallsBackToDefault() {
        SceneReferenceResolver resolver = new SceneReferenceResolver(props(true));
        Character airi = official(1L, "아이리", "airi", "MAID");
        assertEquals("https://assets.lucid-chat.com/characters/airi/maid_neutral.png",
            resolver.resolve(airi, Outfit.NEGLIGEE, 1L));
    }

    @Test
    @DisplayName("UGC — defaultImageUrl(https)만 참조로 쓴다")
    void ugcReferenceUsesDefaultImage() {
        SceneReferenceResolver resolver = new SceneReferenceResolver(props(true));
        assertEquals("https://cdn/x/default_neutral.png",
            resolver.resolve(ugc(3L, "미아", "https://cdn/x/default_neutral.png"), Outfit.DEFAULT, 3L));
        assertNull(resolver.resolve(ugc(4L, "미아", "http://cdn/x.png"), Outfit.DEFAULT, 4L));
        assertNull(resolver.resolve(ugc(5L, "미아", null), Outfit.DEFAULT, 5L));
    }

    // ━━━━━━━━━━ 계획 ━━━━━━━━━━

    private static SceneRenderService service(boolean i2iEnabled) {
        return new SceneRenderService(props(i2iEnabled), new ScenePromptAssembler(), null, null, null, null, null, null,
            null, new SceneI2iPromptAssembler());
    }

    @Test
    @DisplayName("계획 — 디렉터 cast 순서대로 참조를 싣고 이름을 참조 번호에 묶는다")
    void planFollowsDirectorCastOrder() {
        Character a = ugc(1L, "아이리", "https://cdn/a.png");
        Character r = ugc(2L, "로제타", "https://cdn/r.png");
        Map<Long, String> refs = new LinkedHashMap<>(Map.of(1L, "https://cdn/a.png", 2L, "https://cdn/r.png"));
        SceneRenderService.I2iPlan plan = service(true).planI2i(List.of(a, r),
            spec("로제타 feeds 아이리 a spoonful.", hero("로제타"), hero("아이리")), refs);
        assertEquals(List.of("https://cdn/r.png", "https://cdn/a.png"), plan.referenceUrls());
        assertTrue(plan.prompt().contains("Reference image 1 is 로제타. Reference image 2 is 아이리."), plan.prompt());
        assertTrue(plan.prompt().contains("Scene: 로제타 feeds 아이리 a spoonful."), plan.prompt());
        assertTrue(plan.prompt().endsWith(SceneI2iPromptAssembler.SUFFIX), "전체 이용가 꼬리말이 마지막에 붙는다");
    }

    @Test
    @DisplayName("계획 — 디렉터가 히로인을 안 넣으면 캐스트의 참조 보유 인물로 채운다(유저만 있는 cast 포함)")
    void planFallsBackToCast() {
        Character a = ugc(1L, "아이리", "https://cdn/a.png");
        SceneRenderService.I2iPlan plan = service(true).planI2i(List.of(a),
            spec(null, new AiJsonOutput.SceneCast("user", "user", "male", "", "standing")), Map.of(1L, "https://cdn/a.png"));
        assertEquals(List.of("https://cdn/a.png"), plan.referenceUrls());
    }

    @Test
    @DisplayName("계획 — 참조가 하나도 없으면 null(호출측이 RunPod로 내린다)")
    void planNullWithoutReferences() {
        Character a = ugc(1L, "아이리", null);
        assertNull(service(true).planI2i(List.of(a), spec(null, hero("아이리")), Map.of()));
    }

    @Test
    @DisplayName("계획 — 참조는 최대 2장(화면 인원 규약)")
    void planCapsAtTwo() {
        Character a = ugc(1L, "A", "https://cdn/a.png");
        Character b = ugc(2L, "B", "https://cdn/b.png");
        Character c = ugc(3L, "C", "https://cdn/c.png");
        Map<Long, String> refs = Map.of(1L, "https://cdn/a.png", 2L, "https://cdn/b.png", 3L, "https://cdn/c.png");
        assertEquals(2, service(true).planI2i(List.of(a, b, c), spec(null, hero("A"), hero("B"), hero("C")), refs)
            .referenceUrls().size());
    }

    @Test
    @DisplayName("scene_prose가 비면 태그 스펙으로 최소 문장을 만들고, 유저는 얼굴 없이 지칭한다")
    void proseFallbackFromTags() {
        String body = SceneI2iPromptAssembler.sceneBody(new AiJsonOutput.SceneIllustrationSpec(
            "rainy bus stop, night", "standing side by side",
            List.of(hero("아이리"), new AiJsonOutput.SceneCast("user", "user", "male", "", "holding umbrella")), null));
        assertTrue(body.startsWith("Setting: rainy bus stop, night."), body);
        assertTrue(body.contains("아이리: sitting; expression: smile."), body);
        assertTrue(body.contains("A man seen from behind: holding umbrella."), body);
    }

    // ━━━━━━━━━━ 경로 게이트 ━━━━━━━━━━

    @Test
    @DisplayName("i2i 노브가 꺼져 있으면 i2iReady=false (fal 키와 무관하게 현행 동작)")
    void i2iGateOffByDefault() {
        assertFalse(service(false).i2iReady());
        assertFalse(new SceneIllustrationProperties(true, null, null).i2i().isEnabled(), "기본값은 꺼짐");
    }

    @Test
    @DisplayName("설정 바인딩 — application.yml의 illustration.scene.i2i 키가 레코드로 들어온다(kebab-case 포함)")
    void bindsI2iBlock() {
        var source = new org.springframework.boot.context.properties.source.MapConfigurationPropertySource(Map.of(
            "illustration.scene.enabled", "true",
            "illustration.scene.i2i.enabled", "true",
            "illustration.scene.i2i.model", "openai/gpt-image-2.5/sunburst/edit",
            "illustration.scene.i2i.quality", "medium",
            "illustration.scene.i2i.width", "1536",
            "illustration.scene.i2i.height", "864",
            "illustration.scene.i2i.reference-base-url", "https://assets.example.com/"));
        SceneIllustrationProperties bound = new org.springframework.boot.context.properties.bind.Binder(source)
            .bind("illustration.scene", SceneIllustrationProperties.class).get();
        assertTrue(bound.i2i().isEnabled());
        assertEquals("medium", bound.i2i().qualityOrDefault());
        assertEquals(1536, bound.i2i().widthOrDefault());
        assertEquals("https://assets.example.com", bound.i2i().referenceBaseUrlOrDefault(), "끝 슬래시 정리");

        var empty = new org.springframework.boot.context.properties.source.MapConfigurationPropertySource(
            Map.of("illustration.scene.enabled", "true"));
        assertFalse(new org.springframework.boot.context.properties.bind.Binder(empty)
            .bind("illustration.scene", SceneIllustrationProperties.class).get().i2i().isEnabled(), "블록이 없으면 꺼짐");
    }

    @Test
    @DisplayName("디렉터 — i2i 방이면 scene_prose 지시를 덧붙이고 파싱 결과에 보존한다")
    void directorKeepsProse() {
        SceneDirectorService director = new SceneDirectorService(null, new com.fasterxml.jackson.databind.ObjectMapper(),
            props(true), "m");
        Character a = ugc(1L, "아이리", "https://cdn/a.png");
        AiJsonOutput.SceneIllustrationSpec parsed = director.parseSpec("""
            {"location_description":"cafe","action_description":"sitting",
             "cast":[{"ref":"아이리","kind":"heroine","gender":"female","emotion":"smile","pose":"sitting"},
                     {"ref":"유령","kind":"heroine","gender":"female","emotion":"","pose":""}],
             "scene_prose":"아이리 sips tea by the window."}
            """, List.of(a));
        assertEquals(1, parsed.cast().size(), "명단 밖 cast 제거는 그대로");
        assertEquals("아이리 sips tea by the window.", parsed.sceneProse(), "제거 경로에서도 prose 보존");
        assertTrue(SceneDirectorService.PROSE_INSTRUCTION.contains("\"scene_prose\""));
    }
}
