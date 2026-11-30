package com.spring.aichat.domain.promptlab;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface PromptLabVersionRepository extends JpaRepository<PromptLabVersion, Long> {

    /** 라이브 = 모드별 최대 version_no 행(CLEAR 포함). 없으면 v0(운영 코드 경로). */
    Optional<PromptLabVersion> findTopByModeOrderByVersionNoDesc(String mode);

    Page<PromptLabVersion> findByModeOrderByVersionNoDesc(String mode, Pageable pageable);

    /** [1c] 지표 기준선·감시용 — 버전 번호로 행(기간 경계 = 그 행과 다음 행의 created_at). */
    Optional<PromptLabVersion> findByModeAndVersionNo(String mode, Integer versionNo);
}
