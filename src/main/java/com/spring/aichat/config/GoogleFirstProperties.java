package com.spring.aichat.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * [LLM 라우팅 2차 · docs/74 §8] Google AI Studio를 1순위로 두는 기본 경로(종원 결정 2026-12-31: 채팅 = Helium, 무거운 작업 = Neon).
 * 실패하면 원래 경로(Claude 직결·OpenRouter)로 넘어간다. 키({@code GOOGLE_AI_STUDIO_API_KEY})가 없으면 전부 원래 경로 그대로다.
 *
 * <p>되돌리기: {@code LLM_GOOGLE_FIRST_CHAT=false} / {@code LLM_GOOGLE_FIRST_HEAVY=false} 후 재시작. 채팅 칸은 어드민에 저장한 순위가 이 기본값보다 우선한다.
 *
 * @param chat          채팅 계열(자유·스토리 턴, 작품 모드 장면·짧은 판정, 시뮬레이터 보조, 노아). 시크릿 턴은 대상이 아니다
 * @param heavy         무거운 작업(작품 모드 이야기 짜기, 극장 배치·엔딩, 캐릭터·세계관 제작 글)
 * @param chatModel     채팅 모델
 * @param chatThinking  채팅 사고 수준(일반)
 * @param boostThinking 채팅 사고 수준(부스트)
 * @param heavyModel    무거운 작업 모델
 * @param heavyThinking 극장·제작의 사고 수준(작품 모드는 자기 effort 설정을 따른다)
 * @param heavyTimeoutMs 극장·제작 1회 상한 — 넘으면 원래 경로로
 */
@ConfigurationProperties(prefix = "llm-routing.google-first")
public record GoogleFirstProperties(
    Boolean chat,
    Boolean heavy,
    String chatModel,
    String chatThinking,
    String boostThinking,
    String heavyModel,
    String heavyThinking,
    Long heavyTimeoutMs
) {
    public GoogleFirstProperties {
        if (chat == null) chat = false;
        if (heavy == null) heavy = false;
        chatModel = or(chatModel, "gemini-helium");
        chatThinking = or(chatThinking, "low");
        boostThinking = or(boostThinking, "medium");
        heavyModel = or(heavyModel, "gemini-helium");
        heavyThinking = or(heavyThinking, "low");
        if (heavyTimeoutMs == null || heavyTimeoutMs <= 0) heavyTimeoutMs = 60_000L;
    }

    private static String or(String v, String d) {
        return v == null || v.isBlank() ? d : v.trim();
    }
}
