package com.spring.aichat.service.helper;

import com.spring.aichat.domain.enums.ChatMode;
import com.spring.aichat.domain.user.EnergyRegenPolicy;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * docs/69 §4-3 — 안내 문서의 숫자는 코드 상수에서 주입한다. 자리표시자가 하나라도 안 풀리면 그 주제는 빠진다.
 * 이 테스트가 그 "조용히 빠짐"을 빌드 단계에서 잡는다.
 */
class HelperGuideRegistryTest {

    private HelperGuideRegistry load() throws Exception {
        HelperGuideRegistry r = newRegistry();
        try (InputStream in = new ClassPathResource(HelperGuideRegistry.RESOURCE).getInputStream()) {
            r.load(in);
        }
        return r;
    }

    private static HelperGuideRegistry newRegistry() {
        var helper = new com.spring.aichat.config.HelperProperties(null, null, null, null, null, null, null, null,
            null, null, null, null, null, null, null, null, null);
        var scene = org.mockito.Mockito.mock(com.spring.aichat.config.SceneIllustrationProperties.class);
        org.mockito.Mockito.when(scene.energyCostOrDefault()).thenReturn(3);
        var tts = org.mockito.Mockito.mock(com.spring.aichat.config.TtsProperties.class);
        org.mockito.Mockito.when(tts.getEnergyCost()).thenReturn(1);
        return new HelperGuideRegistry(helper, scene, tts);
    }

    @Test
    @DisplayName("guide.yml의 모든 주제가 자리표시자 미해결 없이 로드된다")
    void allTopicsResolve() throws Exception {
        HelperGuideRegistry r = load();
        List<String> expected = List.of("modes.overview", "modes.free", "modes.story", "modes.theater", "energy.what",
            "energy.costs", "energy.regen", "pass.lucid", "persona.what", "studio.what", "archive.what",
            "story.restart", "support.how", "helper.free", "secret.notice");
        assertEquals(expected, r.keys(), "빠진 주제가 있으면 로그의 '안내 주제 제외'를 보라");
        for (String k : r.keys()) {
            var t = r.get(k);
            String all = t.title() + t.body() + t.rows();
            assertFalse(all.contains("{{"), k + " 자리표시자 잔존");
            assertFalse(all.contains("null"), k + " null 주입");
        }
    }

    @Test
    @DisplayName("숫자는 코드 상수에서 온다 — 회복 주기·대화 비용")
    void numbersComeFromCode() throws Exception {
        HelperGuideRegistry r = load();
        String regen = r.get("energy.regen").toString();
        assertTrue(regen.contains(EnergyRegenPolicy.FREE_INTERVAL_MINUTES + "분"), regen);
        assertTrue(regen.contains(String.valueOf(EnergyRegenPolicy.SUBSCRIBER_MAX)), regen);
        String costs = r.get("energy.costs").toString();
        assertTrue(costs.contains(String.valueOf(ChatMode.SANDBOX.getBaseCost())), costs);
    }

    @Test
    @DisplayName("모르는 자리표시자를 쓴 주제는 제외되고 나머지는 살아남는다")
    void unknownPlaceholderSkipsTopic() {
        HelperGuideRegistry r = newRegistry();
        String yml = "version: t\nstatus: DRAFT\ntopics:\n"
            + "  good:\n    title: 좋음\n    body: \"{{FREE_MAX}}\"\n"
            + "  bad:\n    title: 나쁨\n    body: \"{{NO_SUCH_KEY}}\"\n";
        r.load(new ByteArrayInputStream(yml.getBytes(StandardCharsets.UTF_8)));
        assertEquals(List.of("good"), r.keys());
        assertEquals(String.valueOf(EnergyRegenPolicy.FREE_MAX), r.get("good").body());
    }

    @Test
    @DisplayName("초안 표시 — 카피 검수자 미정(D-10)")
    void markedDraft() throws Exception {
        assertEquals("DRAFT", load().status());
    }

    @Test
    @DisplayName("환불·시크릿 가격 주제는 없다(정책 판단은 운영팀)")
    void noRefundOrSecretPrice() throws Exception {
        HelperGuideRegistry r = load();
        for (String k : r.keys()) {
            String all = r.get(k).toString();
            assertFalse(all.contains("환불 가능"), k);
        }
        assertNull(r.get("refund"));
    }
}
