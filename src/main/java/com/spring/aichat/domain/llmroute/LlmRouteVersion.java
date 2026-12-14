package com.spring.aichat.domain.llmroute;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * [LLM 라우팅 · docs/74] 라우팅 설정 버전 1행 — 저장·되돌리기·비우기마다 새 행(불변). 라이브 = 최대 {@code versionNo}.
 * 동시 저장은 UNIQUE(version_no)가 막는다(두 번째 = 409).
 */
@Getter
@NoArgsConstructor
@Entity
@Table(name = "llm_route_versions",
    uniqueConstraints = @UniqueConstraint(name = "uk_llm_route_versions_no", columnNames = "version_no"))
public class LlmRouteVersion {

    public static final String KIND_SAVE = "SAVE";
    public static final String KIND_REVERT = "REVERT";
    public static final String KIND_CLEAR = "CLEAR";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "version_no", nullable = false)
    private Integer versionNo;

    @Column(name = "kind", nullable = false, length = 10)
    private String kind;

    @Column(name = "config_json", nullable = false, columnDefinition = "TEXT")
    private String configJson;

    /** 직전 버전과 달라진 호출 지점(쉼표 구분) — 이력 표시용. */
    @Column(name = "changed_points", length = 500)
    private String changedPoints;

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

    public static LlmRouteVersion of(int versionNo, String kind, String configJson, String changedPoints,
                                     String savedBy, String reason) {
        LlmRouteVersion v = new LlmRouteVersion();
        v.versionNo = versionNo;
        v.kind = kind;
        v.configJson = configJson;
        v.changedPoints = changedPoints;
        v.savedBy = savedBy;
        v.reason = reason;
        return v;
    }
}
