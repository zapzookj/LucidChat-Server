package com.spring.aichat.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * [LLM 라우팅 · docs/74] Google AI Studio(Gemini API 직결) 경로 설정.
 *
 * <p>⚠ 프리픽스를 {@code gemini}·{@code google}로 두지 않는다 — OS 환경변수 {@code GEMINI_API_KEY}·{@code GOOGLE_API_KEY}가
 * relaxed binding으로 {@code gemini.api-key}·{@code google.api-key}를 덮어쓴다(OPENAI_API_KEY 납치 사고와 같은 함정,
 * 개발기에는 실제로 GEMINI_API_KEY가 전역 등록돼 있다). 키는 {@code GOOGLE_AI_STUDIO_API_KEY} 환경변수로만 받는다.
 *
 * <p>apiKey가 비어 있으면 경로 전체가 꺼진다(라우팅 검증이 이 프로바이더 선택을 막고, 런타임은 건너뛴다).
 *
 * @param apiKey            AI Studio API 키 (공란 = 비활성)
 * @param baseUrl           기본 {@code https://generativelanguage.googleapis.com/v1beta}
 * @param firstTextDeadlineMs 연결 + 사고 + 첫 텍스트까지의 상한 — 초과 시 다음 순위로
 * @param idleTimeoutMs     첫 텍스트 이후 청크 간 최대 무응답
 * @param keyCooldownSec    키 오류(잘못된 키·권한·결제) 감지 후 이 경로를 건너뛰는 시간
 * @param errorCooldownSec  429·5xx·시간 초과 후 그 모델을 건너뛰는 시간
 */
@ConfigurationProperties(prefix = "google-ai-studio")
public record GoogleAiStudioProperties(
    String apiKey,
    String baseUrl,
    Long firstTextDeadlineMs,
    Long idleTimeoutMs,
    Long keyCooldownSec,
    Long errorCooldownSec
) {
    public GoogleAiStudioProperties {
        apiKey = apiKey == null ? "" : apiKey.trim();
        if (baseUrl == null || baseUrl.isBlank()) baseUrl = "https://generativelanguage.googleapis.com/v1beta";
        if (firstTextDeadlineMs == null || firstTextDeadlineMs <= 0) firstTextDeadlineMs = 20_000L;
        if (idleTimeoutMs == null || idleTimeoutMs <= 0) idleTimeoutMs = 30_000L;
        if (keyCooldownSec == null || keyCooldownSec <= 0) keyCooldownSec = 600L;
        if (errorCooldownSec == null || errorCooldownSec <= 0) errorCooldownSec = 30L;
    }

    public boolean enabled() {
        return !apiKey.isBlank();
    }
}
