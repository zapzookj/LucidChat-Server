package com.spring.aichat.domain.promptlab;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * [프롬프트 실험실 1a · docs/67 §3] 모드별 설정 버전 1행 — 저장·되돌리기·해제마다 새 행(불변, 세터 없음).
 *
 * <p>라이브 = 모드별 최대 {@code versionNo} 행. {@link #KIND_CLEAR}면 {@code configJson}이 NULL이고 그 모드는 운영 코드 경로다.
 * {@code configJson}은 서버 기본 구성 대비 <b>오버라이드만</b> 담는다(코드를 포크하지 않는다 — 자동 채움·잠금 블록은 항상 배포 코드에서 렌더).
 * 동시 저장은 UNIQUE(mode, version_no)가 막는다(두 번째 저장 = 409).
 */
@Getter
@NoArgsConstructor
@Entity
@Table(name = "prompt_lab_versions",
    uniqueConstraints = @UniqueConstraint(name = "uk_prompt_lab_versions_mode_no", columnNames = {"mode", "version_no"}))
public class PromptLabVersion {

    public static final String KIND_SAVE = "SAVE";
    public static final String KIND_REVERT = "REVERT";
    public static final String KIND_CLEAR = "CLEAR";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** FREE | STORY | THEATER_BATCH */
    @Column(name = "mode", nullable = false, length = 20)
    private String mode;

    @Column(name = "version_no", nullable = false)
    private Integer versionNo;

    /** SAVE | REVERT | CLEAR */
    @Column(name = "kind", nullable = false, length = 10)
    private String kind;

    /** PromptLabConfig JSON(오버라이드만). CLEAR면 NULL. */
    @Column(name = "config_json", columnDefinition = "TEXT")
    private String configJson;

    /** 저장 시점 블록별 기본값 해시 {id: hash} — 배포로 기본값이 바뀐 블록을 찾는 기준. */
    @Column(name = "base_hashes_json", columnDefinition = "TEXT")
    private String baseHashesJson;

    @Column(name = "saved_by", nullable = false, length = 100)
    private String savedBy;

    @Column(name = "reason", nullable = false, columnDefinition = "TEXT")
    private String reason;

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @PrePersist
    void prePersist() {
        if (this.createdAt == null) this.createdAt = LocalDateTime.now();
    }

    public static PromptLabVersion of(String mode, int versionNo, String kind, String configJson,
                                      String baseHashesJson, String savedBy, String reason) {
        PromptLabVersion v = new PromptLabVersion();
        v.mode = mode;
        v.versionNo = versionNo;
        v.kind = kind;
        v.configJson = configJson;
        v.baseHashesJson = baseHashesJson;
        v.savedBy = savedBy;
        v.reason = reason;
        return v;
    }

    public boolean isClear() {
        return KIND_CLEAR.equals(kind);
    }
}
