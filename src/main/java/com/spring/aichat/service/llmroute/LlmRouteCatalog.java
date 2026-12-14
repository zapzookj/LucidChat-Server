package com.spring.aichat.service.llmroute;

import com.spring.aichat.service.promptlab.PromptLabCatalog;

import java.util.ArrayList;
import java.util.List;

/**
 * [LLM 라우팅 · docs/74] 라우팅할 수 있는 호출 지점 목록. 키 = {@code 모드.칸}(프롬프트 실험실의 모드·칸 이름과 같다).
 * 1차 범위는 스트리밍 채팅 8칸(자유·스토리 × 일반·부스트·시크릿·시크릿+부스트). 극장·보조 호출은 아직 코드 경로만(docs/74 §6).
 */
public final class LlmRouteCatalog {

    private LlmRouteCatalog() {}

    public record Point(String key, String group, String label, String mode, String slot, boolean secret) {}

    private static final List<Point> POINTS = build();

    private static List<Point> build() {
        List<Point> out = new ArrayList<>();
        String[][] modes = {{PromptLabCatalog.FREE, "채팅 — 자유 모드"}, {PromptLabCatalog.STORY, "채팅 — 스토리 모드"}};
        String[][] slots = {{PromptLabCatalog.NORMAL, "일반"}, {PromptLabCatalog.BOOST, "부스트"},
            {PromptLabCatalog.SECRET, "시크릿"}, {PromptLabCatalog.SECRET_BOOST, "시크릿 + 부스트"}};
        for (String[] m : modes)
            for (String[] s : slots)
                out.add(new Point(key(m[0], s[0]), m[1], s[1], m[0], s[0],
                    PromptLabCatalog.SECRET.equals(s[0]) || PromptLabCatalog.SECRET_BOOST.equals(s[0])));
        return List.copyOf(out);
    }

    public static String key(String mode, String slot) {
        return mode + "." + slot;
    }

    public static List<Point> points() {
        return POINTS;
    }

    public static Point point(String key) {
        for (Point p : POINTS) if (p.key().equals(key)) return p;
        return null;
    }
}
