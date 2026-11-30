package com.spring.aichat.domain.promptlab;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

/**
 * [프롬프트 실험실 1a 스키마 · 1c 쿼리] 쓰기는 {@code PromptLabRunRecorder}(JDBC 배치 insert)가 한다 — 여기는 집계·삭제만.
 */
public interface PromptLabRunRepository extends JpaRepository<PromptLabRun, Long> {

    /** 14일 보존 정리. */
    @Modifying
    @Transactional
    @Query("delete from PromptLabRun r where r.createdAt < :cutoff")
    int deleteOlderThan(@Param("cutoff") LocalDateTime cutoff);

    /**
     * [1단계 수리 · 리뷰 하-8] 시험 호출 요청 본문(대화 기록 원문 포함) 보존 72시간 — 본문만 지우고 메타 행은 14일 유지한다.
     */
    @Modifying
    @Transactional
    @Query("update PromptLabRun r set r.requestBody = null where r.kind = 'TEST' and r.requestBody is not null "
        + "and r.createdAt < :cutoff")
    int clearTestBodiesOlderThan(@Param("cutoff") LocalDateTime cutoff);

    /**
     * 칸 지표 집계(라이브 턴만) — (칸, 요일, 시, 성공, 폴백, 폴백 사유, 오류 종류)별 묶음. 요일·시는 같은 시간대 기준선 비교용.
     * 열: slot, dow, hour, success, fallbackUsed, fallbackReason, errorKind, turns, latencySum, latencyCount,
     * inputSum, cachedSum, tokenRows.
     */
    @Query("select r.slot, extract(day of week from r.createdAt), extract(hour from r.createdAt), r.success, r.fallbackUsed, "
        + "r.fallbackReason, r.errorKind, count(r), coalesce(sum(r.latencyMs), 0), count(r.latencyMs), "
        + "coalesce(sum(r.inputTokens), 0), coalesce(sum(r.cachedTokens), 0), count(r.inputTokens) "
        + "from PromptLabRun r where r.mode = :mode and r.versionNo = :versionNo and r.kind = 'LIVE' "
        + "and r.createdAt >= :from and r.createdAt < :to "
        + "group by r.slot, extract(day of week from r.createdAt), extract(hour from r.createdAt), r.success, "
        + "r.fallbackUsed, r.fallbackReason, r.errorKind")
    List<Object[]> aggregate(@Param("mode") String mode, @Param("versionNo") Integer versionNo,
                             @Param("from") LocalDateTime from, @Param("to") LocalDateTime to);

    /** 저장 후 칸별 첫 N턴(감시) — 시각순. */
    @Query("select r from PromptLabRun r where r.mode = :mode and r.versionNo = :versionNo and r.slot = :slot "
        + "and r.kind = 'LIVE' and r.createdAt >= :from order by r.createdAt asc, r.id asc")
    List<PromptLabRun> firstRuns(@Param("mode") String mode, @Param("versionNo") Integer versionNo,
                                 @Param("slot") String slot, @Param("from") LocalDateTime from, Pageable page);
}
