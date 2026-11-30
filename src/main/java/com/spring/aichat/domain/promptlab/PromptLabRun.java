package com.spring.aichat.domain.promptlab;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * [프롬프트 실험실 1a 스키마 · docs/67 §3 실행 기록] 턴 1회의 메타. 쓰기(비동기 유한 큐·14일 삭제)는 1c.
 *
 * <p>라이브 턴({@link #KIND_LIVE})은 메타만 남긴다 — {@code requestBody}는 어드민 시험 호출({@link #KIND_TEST})에만(키 제외).
 * {@code versionNo}: 실험실 버전 번호, 운영 코드 경로 턴이면 0. 문자열 enum 컬럼은 DB CHECK 없이 앱이 검증한다.
 */
@Getter
@NoArgsConstructor
@Entity
@Table(name = "prompt_lab_runs", indexes = {
    @Index(name = "idx_prompt_lab_runs_mode_version", columnList = "mode, version_no, slot, created_at"),
    @Index(name = "idx_prompt_lab_runs_created", columnList = "created_at")
})
public class PromptLabRun {

    public static final String KIND_LIVE = "LIVE";
    public static final String KIND_TEST = "TEST";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @Column(name = "mode", nullable = false, length = 20)
    private String mode;

    /** NORMAL | BOOST | SECRET | SECRET_BOOST */
    @Column(name = "slot", nullable = false, length = 20)
    private String slot;

    @Column(name = "version_no")
    private Integer versionNo;

    /** LIVE | TEST */
    @Column(name = "kind", nullable = false, length = 8)
    private String kind;

    /** claude | openrouter | vertex … (1b가 값을 정한다) */
    @Column(name = "provider", length = 20)
    private String provider;

    @Column(name = "request_model", length = 100)
    private String requestModel;

    @Column(name = "response_model", length = 100)
    private String responseModel;

    @Column(name = "fallback_used", nullable = false)
    private boolean fallbackUsed;

    /** Claude 거절 / 비 JSON / 잘림 / 4xx / 쿨다운 … */
    @Column(name = "fallback_reason", length = 80)
    private String fallbackReason;

    @Column(name = "input_tokens")
    private Integer inputTokens;

    @Column(name = "output_tokens")
    private Integer outputTokens;

    @Column(name = "cached_tokens")
    private Integer cachedTokens;

    @Column(name = "latency_ms")
    private Long latencyMs;

    @Column(name = "stop_reason", length = 40)
    private String stopReason;

    @Column(name = "success", nullable = false)
    private boolean success;

    @Column(name = "error_kind", length = 40)
    private String errorKind;

    /** TEST만 — 요청 본문(API 키 없음). */
    @Column(name = "request_body", columnDefinition = "TEXT")
    private String requestBody;

    /** [3단계] 실행 식별 키 — 극장 배치 "room:{id}/a{막}/c{챕터}/b{배치}"(극장은 채팅 logId가 없다). 채팅 턴은 null. */
    @Column(name = "run_key", length = 120)
    private String runKey;

    @PrePersist
    void prePersist() {
        if (this.createdAt == null) this.createdAt = LocalDateTime.now();
    }

    @SuppressWarnings("java:S107")
    public static PromptLabRun of(String mode, String slot, Integer versionNo, String kind, String provider,
                                  String requestModel, String responseModel, boolean fallbackUsed, String fallbackReason,
                                  Integer inputTokens, Integer outputTokens, Integer cachedTokens, Long latencyMs,
                                  String stopReason, boolean success, String errorKind, String requestBody) {
        PromptLabRun r = new PromptLabRun();
        r.mode = mode;
        r.slot = slot;
        r.versionNo = versionNo;
        r.kind = kind;
        r.provider = provider;
        r.requestModel = requestModel;
        r.responseModel = responseModel;
        r.fallbackUsed = fallbackUsed;
        r.fallbackReason = fallbackReason;
        r.inputTokens = inputTokens;
        r.outputTokens = outputTokens;
        r.cachedTokens = cachedTokens;
        r.latencyMs = latencyMs;
        r.stopReason = stopReason;
        r.success = success;
        r.errorKind = errorKind;
        r.requestBody = KIND_TEST.equals(kind) ? requestBody : null;
        return r;
    }
}
