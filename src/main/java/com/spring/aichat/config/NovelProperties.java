package com.spring.aichat.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * [docs/76] 이야기(소설 한 편에 끼어드는 스토리 타임라인) 노브. 프리픽스는 {@code novel}.
 *
 * <p>기본은 <b>꺼짐</b>이다 — 꺼져 있으면 모든 엔드포인트가 404다(운영에 실려도 보이지 않는다).
 * 키는 {@code claude-console.api-key}(CLAUDE_API_KEY)를 같이 쓴다.
 *
 * @param enabled        전체 스위치
 * @param planModel      이야기 전체 짜기·뒤 장 다시 쓰기·살 붙이기 모델
 * @param planEffort     전체 짜기 effort
 * @param reviseEffort   뒤 장 다시 쓰기 effort
 * @param sceneModel     장면(대화 턴) 모델
 * @param sceneEffort    장면 effort
 * @param judgeModel     장면 끝 판정 모델
 * @param chapters       새로 짜는 이야기의 장 수
 * @param softTurns      이 턴부터 물음이 정해지도록 이끈다
 * @param maxTurns       한 장면의 유저 턴 상한
 * @param turnEnergy     유저 턴 1회 에너지(첫 장면은 무과금)
 * @param makeEnergy     이야기 1편 짜기 에너지
 * @param maxNovels      유저 1인당 보관 상한
 */
@ConfigurationProperties(prefix = "novel")
public record NovelProperties(
    Boolean enabled,
    String planModel,
    String planEffort,
    String reviseEffort,
    String sceneModel,
    String sceneEffort,
    String judgeModel,
    Integer chapters,
    Integer softTurns,
    Integer maxTurns,
    Integer turnEnergy,
    Integer makeEnergy,
    Integer maxNovels
) {
    public NovelProperties {
        if (enabled == null) enabled = false;
        planModel = or(planModel, "claude-opus-5-6");
        planEffort = or(planEffort, "high");
        reviseEffort = or(reviseEffort, "medium");
        sceneModel = or(sceneModel, "claude-sonnet-5-6");
        sceneEffort = or(sceneEffort, "low");
        judgeModel = or(judgeModel, "claude-sonnet-5-6");
        if (chapters == null || chapters < 3 || chapters > 12) chapters = 6;
        if (softTurns == null || softTurns < 2) softTurns = 6;
        if (maxTurns == null || maxTurns < softTurns) maxTurns = Math.max(14, softTurns);
        if (turnEnergy == null || turnEnergy < 0) turnEnergy = 1;
        if (makeEnergy == null || makeEnergy < 0) makeEnergy = 0;
        if (maxNovels == null || maxNovels <= 0) maxNovels = 30;
    }

    private static String or(String v, String d) {
        return v == null || v.isBlank() ? d : v.trim();
    }
}
