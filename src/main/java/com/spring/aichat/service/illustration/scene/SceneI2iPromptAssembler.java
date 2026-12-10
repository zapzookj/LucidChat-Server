package com.spring.aichat.service.illustration.scene;

import com.spring.aichat.dto.chat.AiJsonOutput;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * [2026-12-10 docs/68 · 결정 §O] i2i 경로 프롬프트 — 자연어. 머리말·꼬리말은 PoC 시험 세트
 * ({@code docs/68_assets/scripts/scenes.json}의 common_prefix/suffix, 종원 판정을 받은 문구)를 그대로 옮겼다.
 * 꼬리말이 전체 이용가 수위 가드다(이 경로는 일반 방 전용).
 *
 * <p>장면 본문은 씬 디렉터의 {@code scene_prose}. 비어 있으면(디렉터가 빠뜨림) 태그 스펙으로 최소 문장을 만든다.
 */
@Component
public class SceneI2iPromptAssembler {

    static final String PREFIX =
        "Create a single anime visual-novel event CG illustration in landscape 16:9 with a fully painted background "
            + "(no transparency, no white void, no text, no speech bubbles, no UI). The reference image(s) are character "
            + "design sheets: keep each character's face, hairstyle, hair color, eye colors, body proportions and outfit "
            + "exactly as in their reference, including small details. Only change pose, expression, camera and setting "
            + "as described.";

    static final String SUFFIX =
        "Style: clean modern anime illustration, soft cel shading, consistent with the reference art. "
            + "Natural hands with five fingers. All characters are adults. Wholesome, fully clothed, all-ages content.";

    /**
     * @param referenceNames 참조 이미지 순서대로의 캐릭터 이름(1번 = 첫 번째)
     */
    public String assemble(List<String> referenceNames, AiJsonOutput.SceneIllustrationSpec spec) {
        StringBuilder sb = new StringBuilder(PREFIX).append("\n\n");
        List<String> lines = new ArrayList<>();
        for (int i = 0; i < referenceNames.size(); i++) {
            lines.add("Reference image " + (i + 1) + " is " + referenceNames.get(i) + ".");
        }
        sb.append("Characters: ").append(String.join(" ", lines)).append("\n\n");
        sb.append("Scene: ").append(sceneBody(spec)).append("\n\n");
        sb.append(SUFFIX);
        return sb.toString();
    }

    static String sceneBody(AiJsonOutput.SceneIllustrationSpec spec) {
        if (spec == null) return "A quiet everyday moment.";
        if (spec.sceneProse() != null && !spec.sceneProse().isBlank()) return spec.sceneProse().trim();
        // 폴백 — 태그 스펙을 문장 틀에 그대로 싣는다(재작성 없음, docs/09 §B-1 원칙과 같은 방향)
        StringBuilder sb = new StringBuilder();
        if (notBlank(spec.locationDescription())) sb.append("Setting: ").append(spec.locationDescription().trim()).append(". ");
        if (notBlank(spec.actionDescription())) sb.append("Action: ").append(spec.actionDescription().trim()).append(". ");
        if (spec.cast() != null) {
            for (AiJsonOutput.SceneCast c : spec.cast()) {
                String who = c.isUser() ? (c.isMale() ? "A man seen from behind" : "A woman seen from behind") : c.ref();
                if (!notBlank(who)) continue;
                List<String> parts = new ArrayList<>();
                if (notBlank(c.pose())) parts.add(c.pose().trim());
                if (!c.isUser() && notBlank(c.emotion())) parts.add("expression: " + c.emotion().trim());
                if (!parts.isEmpty()) sb.append(who).append(": ").append(String.join("; ", parts)).append(". ");
            }
        }
        String body = sb.toString().trim();
        return body.isEmpty() ? "A quiet everyday moment." : body;
    }

    private static boolean notBlank(String s) {
        return s != null && !s.isBlank();
    }
}
