package com.spring.aichat.dto.admin.promptlab;

import com.fasterxml.jackson.databind.JsonNode;
import com.spring.aichat.exception.ErrorCode;
import com.spring.aichat.service.promptlab.PromptLabMetrics;
import com.spring.aichat.service.promptlab.PromptLabMetricsService;
import com.spring.aichat.service.promptlab.PromptLabRunRecorder;
import com.spring.aichat.service.promptlab.PromptLabRuntime;
import com.spring.aichat.service.promptlab.PromptLabValidator;
import com.spring.aichat.service.promptlab.PromptLabVersionService;
import com.spring.aichat.external.ClaudeChatStreamClient;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * [프롬프트 실험실 1c · stage1 spec §6] 어드민 API 요청·응답. 낙관적 잠금(baseVersion)·게이트 토큰은 <b>본문</b>에 싣는다
 * (CORS 허용 헤더가 고정 6종이라 커스텀 헤더를 쓰지 않는다 — 조사 보고서 1-1).
 * {@code config}는 서버 기본 구성 대비 오버라이드 JSON(엄격 해석 — 모르는 필드는 오류).
 */
public final class PromptLabDtos {

    private PromptLabDtos() {}

    // ━━━━━━━━━━ 요청 ━━━━━━━━━━

    public record ConfigRequest(String mode, JsonNode config) {}

    public record PublishRequest(String mode, Integer baseVersion, JsonNode config, String reason, String gateToken) {}

    public record RevertRequest(String mode, Long versionId, Integer baseVersion, String reason) {}

    public record ClearRequest(String mode, Integer baseVersion, String reason) {}

    public record ReloadRequest(String mode) {}

    /**
     * @param config    null = 서버 기본 구성(오버라이드 없음) — 이때 응답에 코드 경로와 바이트 동일 여부가 실린다
     * @param opening   STORY 오프닝 턴으로 조립(기본 false)
     * @param speakerId STORY 현재 화자(기본 = 방의 첫 히로인) / [3단계] THEATER_BATCH 실제 방의 화자 지정(기본 = 시드 고정 규칙)
     * @param sampleId  [3단계] THEATER_BATCH 전용 — 내장 표본 id(GET defaults의 samples). roomId와 둘 중 하나만
     */
    public record PreviewRequest(String mode, Long roomId, String slot, JsonNode config, String message, Boolean opening,
                                 Long speakerId, String sampleId) {
        public PreviewRequest(String mode, Long roomId, String slot, JsonNode config, String message, Boolean opening,
                              Long speakerId) {
            this(mode, roomId, slot, config, message, opening, speakerId, null);
        }
    }

    /**
     * @param stage    claude | openrouter | null(칸 체인의 첫 단계). THEATER_BATCH는 openrouter | null
     * @param message  이번 턴 유저 메시지(FREE·STORY 필수). THEATER_BATCH는 쓰지 않는다(유저 메시지 = th.trigger 블록)
     * @param sampleId [3단계] THEATER_BATCH 전용 — 내장 표본 id. roomId와 둘 중 하나만
     */
    public record TestRequest(String mode, Long roomId, String slot, JsonNode config, String message, String stage,
                              Boolean opening, Long speakerId, String sampleId) {
        public TestRequest(String mode, Long roomId, String slot, JsonNode config, String message, String stage,
                           Boolean opening, Long speakerId) {
            this(mode, roomId, slot, config, message, stage, opening, speakerId, null);
        }
    }

    // ━━━━━━━━━━ 응답 ━━━━━━━━━━

    /** 실험실 전용 오류 본문 — 표준 {@code ApiErrorResponse} 필드 + details(409 현재 라이브 번호, 400 이슈 목록·게이트 사유). */
    public record ErrorResponse(LocalDateTime timestamp, int status, ErrorCode code, String message, String path,
                                Map<String, Object> details) {}

    public record BlockInfo(String id, String kind, String group, String sep, boolean locked, String template, int order,
                            String baseHash) {}

    /**
     * 칸 기본 실효값. 값 null = 그 칸에 없음(Claude) / 코드값 미상. {@code claude.thinking} null은 "자동(모델명 규칙)" —
     * 화면은 thinkingDisplay를 보여 주고, 설정에 thinking을 쓰지 않는다(쓰면 모델을 바꿔도 따라가지 않는다).
     */
    public record SlotInfo(String slot, String defaultParent, Map<String, Object> claude, Map<String, Object> openrouter,
                           Map<String, String> sources, String note) {}

    /**
     * @param secretModelPrefixes [2단계 통합] 시크릿 칸 OpenRouter 모델 허용 접두어(소문자, {@code SecretModelPolicy}) — 화면의 즉시 검사용.
     *                            판정은 여전히 서버(validate·게이트·저장·런타임)가 한다. 빈 목록 = 시크릿 칸은 코드 기본 모델만.
     */
    /**
     * @param characterModelOverrideDefault [3단계] THEATER_BATCH만 false(칸 옵션 기본값), 그 밖은 null(옵션 없음)
     * @param samples                       [3단계] THEATER_BATCH 내장 표본 목록(그 밖은 빈 목록)
     * @param applyNote                     [3단계] THEATER_BATCH 적용 시점 안내(그 밖은 null)
     */
    public record DefaultsResponse(String mode, List<String> groups, String cachedGroup, List<BlockInfo> blocks,
                                   List<String> axes, List<String> perTurnAxes, List<String> variables, List<SlotInfo> slots,
                                   List<String> secretSlots, boolean claudeAllowed, Map<String, String> baseHashes,
                                   List<String> notes, List<String> secretModelPrefixes, Boolean characterModelOverrideDefault,
                                   List<SampleInfo> samples, String applyNote) {}

    /** [3단계] 극장 배치 내장 표본 한 줄. */
    public record SampleInfo(String id, String label) {}

    /**
     * [3단계] 극장 배치 미리보기·시험의 입력 요약. 시크릿은 극장에서 항상 false(호출부 고정)라 필드가 없다.
     *
     * @param speakerDecision forced(요청 speakerId) · room_character · single_heroine · hint(peek한 화자 hint) · chapter_current ·
     *                        main_heroine · seeded_random(시드 고정 — 실제 배치는 다른 화자일 수 있다) · sample_first(내장 표본)
     * @param codeModel       리졸버 결과(캐릭터 llm_model_name 우선) — 설정이 없을 때 이 칸이 쓰는 모델
     * @param requestModel    이 설정으로 실제 보낼 모델(characterModelOverride·칸 모델이 이기면 그것)
     * @param userMessage     user 메시지(= th.trigger 렌더 결과)
     */
    public record TheaterInfo(String sampleId, String sampleLabel, Long roomId, String speakerName, String speakerSlug,
                              String speakerDecision, int act, int chapter, int batchId, int scenesInChapter,
                              int chapterTargetScenes, int heroineCount, int targetSceneCount, String branchLevel,
                              boolean directorCommandActive, boolean branchContextActive, boolean rollingSummaryPresent,
                              boolean recentScenesPresent, boolean justBranched, boolean lastChapter, String codeModel,
                              String requestModel, boolean characterModelOverride, int maxTokens, double temperature,
                              int systemChars, String userMessage) {}

    public record CodeDefaultChange(String blockId, String savedHash, String currentHash) {}

    public record LiveResponse(String mode, int versionNo, Long versionId, String kind, JsonNode config, String savedBy,
                               String reason, LocalDateTime savedAt, boolean applied, boolean degraded,
                               String degradedReason, boolean runtimeEnabled, List<CodeDefaultChange> codeDefaultChanged,
                               List<String> newBlocks, List<String> removedBlocks, List<PromptLabMetrics.Alert> alerts,
                               boolean publisher, Map<String, Object> shadow) {}

    public record VersionSummary(Long id, String mode, int versionNo, String kind, String savedBy, String reason,
                                 LocalDateTime createdAt) {}

    public record VersionDetail(Long id, String mode, int versionNo, String kind, JsonNode config, JsonNode baseHashes,
                                String savedBy, String reason, LocalDateTime createdAt) {}

    public record ValidateResponse(String mode, boolean ok, List<PromptLabValidator.Issue> errors,
                                   List<PromptLabValidator.Issue> warnings, Integer liveVersion,
                                   PromptLabVersionService.Diff diffFromLive) {}

    public record PublishResponse(String mode, Long versionId, int versionNo, String kind, int previousVersionNo,
                                  PromptLabVersionService.Diff diff, List<PromptLabValidator.Issue> warnings,
                                  List<String> cooldownsReset) {}

    public record GroupText(String group, String text, int chars, boolean differsFromCode) {}

    /** state: in | off(꺼짐) | out_condition(설정 조건 거짓) | out_code(코드 조건 거짓 — 이 상황에선 빠짐). */
    public record BlockState(String id, String group, String state, boolean added, boolean overridden) {}

    public record ChainView(String slot, boolean secret, boolean boost, Map<String, Object> claude, String claudeNote,
                            Map<String, Object> openrouter, List<String> labStages) {}

    /** [3단계] sampleId·theater는 THEATER_BATCH만(그 밖은 null). 극장 groups = S·D·O(system 세 부분)·U(user). */
    public record PreviewResponse(String mode, Long roomId, String slot, boolean roomSecretActive, List<String> axes,
                                  List<GroupText> groups, List<BlockState> blocks, ChainView chain,
                                  Boolean codePathIdentical, String firstDiff, List<PromptLabValidator.Issue> warnings,
                                  List<String> notes, String sampleId, TheaterInfo theater) {
        public PreviewResponse(String mode, Long roomId, String slot, boolean roomSecretActive, List<String> axes,
                               List<GroupText> groups, List<BlockState> blocks, ChainView chain,
                               Boolean codePathIdentical, String firstDiff, List<PromptLabValidator.Issue> warnings,
                               List<String> notes) {
            this(mode, roomId, slot, roomSecretActive, axes, groups, blocks, chain, codePathIdentical, firstDiff, warnings,
                notes, null, null);
        }
    }

    /** [3단계] sampleId·theater는 THEATER_BATCH만(그 밖은 null). */
    public record TestResponse(String mode, Long roomId, String slot, String stage, String provider, String requestModel,
                               String responseModel, boolean ok, boolean parsed, String responseHead, String stopReason,
                               Integer inputTokens, Integer outputTokens, Integer cachedTokens, long latencyMs,
                               long ttftMs, String errorKind, String error, int messageCount, List<String> notes,
                               Boolean liveParsed, Integer sceneCount, String sampleId, TheaterInfo theater) {
        public TestResponse(String mode, Long roomId, String slot, String stage, String provider, String requestModel,
                            String responseModel, boolean ok, boolean parsed, String responseHead, String stopReason,
                            Integer inputTokens, Integer outputTokens, Integer cachedTokens, long latencyMs,
                            long ttftMs, String errorKind, String error, int messageCount, List<String> notes,
                            Boolean liveParsed, Integer sceneCount) {
            this(mode, roomId, slot, stage, provider, requestModel, responseModel, ok, parsed, responseHead, stopReason,
                inputTokens, outputTokens, cachedTokens, latencyMs, ttftMs, errorKind, error, messageCount, notes, liveParsed,
                sceneCount, null, null);
        }
    }

    public record StatusResponse(List<PromptLabRuntime.ModeStatus> runtime, Map<String, Object> circuit,
                                 boolean claudeEnabled, long claudeKeyCooldownMs,
                                 List<ClaudeChatStreamClient.CooldownStatus> claudeCooldowns,
                                 PromptLabRunRecorder.Stats runs, Map<String, Long> assemblerFailures,
                                 long slotResolveFailures, Map<String, Object> shadow) {}

    public record MetricsResponse(PromptLabMetricsService.Report report, StatusResponse status) {}

}
