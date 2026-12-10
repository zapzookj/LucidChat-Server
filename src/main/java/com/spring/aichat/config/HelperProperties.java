package com.spring.aichat.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 로비 도우미(노아) 노브 — docs/69 §5-4·§9-2.
 *
 * <p>CLAUDE.md §2-4 관례대로 yml에 {@code ${ENV:default}}로 두고 <b>기본값은 꺼짐</b>.
 * env 노브는 컨테이너 재생성이 있어야 바뀐다(D-14 — 1차는 env + 전역 상한, DB 오버라이드형 즉시 킬 스위치는 2차).
 *
 * <p>⚠ 프리픽스를 {@code anthropic}으로 두지 않는다(ClaudeConsoleProperties 주석 — OS 환경변수 납치). 키는
 * {@code claude-console.api-key}(= {@code CLAUDE_API_KEY})를 같이 쓴다.
 *
 * @param enabled               킬 스위치. false면 세션 조회는 available=false, 메시지는 HELPER_UNAVAILABLE.
 * @param adminOnly             true면 ROLE_ADMIN 계정만 사용 가능(소수 롤아웃 — docs/69 §9-1 9단계).
 * @param model                 Claude 모델 ID (D-9: Haiku 5.5)
 * @param effort                output_config.effort (low|medium|high)
 * @param thinking              disabled | adaptive
 * @param dailyLimit            유저당 일일 메시지 수 (D-5: 20, KST 0시)
 * @param globalDailyMessageCap 전체 하루 메시지 상한 (0 = 무제한). 초과 시 HELPER_UNAVAILABLE.
 * @param outputFilterEnabled   도우미 출력에 KeywordFilter 적용 (채팅 모더레이션 노브와 분리 — §4-5 4)
 * @param maxInputChars         유저 메시지 상한 (SendChatRequest와 동일 200)
 * @param maxTokens             호출당 max_tokens
 * @param historyTurns          컨텍스트에 넣는 최근 턴 수
 * @param maxToolRounds         한 메시지당 도구 라운드 상한 (§3-1 5: 3)
 * @param callTimeoutMs         API 호출 1회 상한
 * @param priceInputPerMtok     USD / 1M 입력 토큰 (어드민 원가 표시용)
 * @param priceOutputPerMtok    USD / 1M 출력 토큰
 * @param priceCacheReadPerMtok USD / 1M 캐시 읽기
 * @param priceCacheWritePerMtok USD / 1M 캐시 쓰기(5분)
 */
@ConfigurationProperties(prefix = "helper")
public record HelperProperties(
    Boolean enabled,
    Boolean adminOnly,
    String model,
    String effort,
    String thinking,
    Integer dailyLimit,
    Integer globalDailyMessageCap,
    Boolean outputFilterEnabled,
    Integer maxInputChars,
    Integer maxTokens,
    Integer historyTurns,
    Integer maxToolRounds,
    Long callTimeoutMs,
    Double priceInputPerMtok,
    Double priceOutputPerMtok,
    Double priceCacheReadPerMtok,
    Double priceCacheWritePerMtok
) {
    public HelperProperties {
        if (enabled == null) enabled = false;
        if (adminOnly == null) adminOnly = true;
        if (model == null || model.isBlank()) model = "claude-haiku-5-5";
        if (effort == null || effort.isBlank()) effort = "low";
        if (thinking == null || thinking.isBlank()) thinking = "disabled";
        if (dailyLimit == null || dailyLimit <= 0) dailyLimit = 20;
        if (globalDailyMessageCap == null || globalDailyMessageCap < 0) globalDailyMessageCap = 0;
        if (outputFilterEnabled == null) outputFilterEnabled = true;
        if (maxInputChars == null || maxInputChars <= 0) maxInputChars = 200;
        if (maxTokens == null || maxTokens <= 0) maxTokens = 1024;
        if (historyTurns == null || historyTurns < 0) historyTurns = 12;
        if (maxToolRounds == null || maxToolRounds <= 0) maxToolRounds = 3;
        if (callTimeoutMs == null || callTimeoutMs <= 0) callTimeoutMs = 30_000L;
        if (priceInputPerMtok == null) priceInputPerMtok = 0.10;
        if (priceOutputPerMtok == null) priceOutputPerMtok = 0.50;
        if (priceCacheReadPerMtok == null) priceCacheReadPerMtok = 0.01;
        if (priceCacheWritePerMtok == null) priceCacheWritePerMtok = 0.125;
    }

    /** 사용량 → USD. */
    public double costUsd(long input, long output, long cacheRead, long cacheWrite) {
        return (input * priceInputPerMtok + output * priceOutputPerMtok
            + cacheRead * priceCacheReadPerMtok + cacheWrite * priceCacheWritePerMtok) / 1_000_000.0;
    }
}
