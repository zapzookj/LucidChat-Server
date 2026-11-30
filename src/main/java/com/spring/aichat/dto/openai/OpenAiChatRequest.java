package com.spring.aichat.dto.openai;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;
import java.util.Map;

/**
 * OpenAI 호환 ChatCompletion 요청 DTO
 *
 * [Phase 4 Fix] frequency_penalty, presence_penalty 추가
 *   - frequency_penalty: 이미 등장한 토큰의 반복을 억제 (중복 대사 방지)
 *   - presence_penalty: 새로운 주제/표현을 유도 (다양성 향상)
 *   - null이면 JSON 직렬화에서 제외 (기존 동작 유지)
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record OpenAiChatRequest(
    String model,
    List<OpenAiMessage> messages,
    Double temperature,
    Boolean stream,
    @JsonProperty("frequency_penalty") Double frequencyPenalty,
    @JsonProperty("presence_penalty")  Double presencePenalty,
    Map<String, Object> provider,
    @JsonProperty("response_format") Map<String, String> responseFormat,
    @JsonProperty("max_tokens") Integer maxTokens,  // [Q2-Fix] 미지정(null) 시 직렬화 제외(NON_NULL) → 기존 동작 보존
    // [프롬프트 실험실 1b] OpenRouter reasoning 객체(예: {"effort":"low"}). null이면 직렬화 제외 → 기존 요청 바이트 그대로.
    Map<String, Object> reasoning
) {
    /** 하위 호환: reasoning 없는 9-인자 (기존 호출처 보존 — reasoning 미전송) */
    public OpenAiChatRequest(String model, List<OpenAiMessage> messages, Double temperature,
                             Boolean stream, Double frequencyPenalty, Double presencePenalty,
                             Map<String, Object> provider, Map<String, String> responseFormat, Integer maxTokens) {
        this(model, messages, temperature, stream, frequencyPenalty, presencePenalty,
            provider, responseFormat, maxTokens, null);
    }

    /** 하위 호환: maxTokens 없는 8-인자 (기존 호출처 보존) */
    public OpenAiChatRequest(String model, List<OpenAiMessage> messages, Double temperature,
                             Boolean stream, Double frequencyPenalty, Double presencePenalty,
                             Map<String, Object> provider, Map<String, String> responseFormat) {
        this(model, messages, temperature, stream, frequencyPenalty, presencePenalty,
            provider, responseFormat, null, null);
    }

    /** 기본 생성자 — penalty 적용 (일반 대화용) */
    public OpenAiChatRequest(String model, List<OpenAiMessage> messages, Double temperature) {
        this(model, messages, temperature, false, 0.3, 0.15, null, null);
    }

    public OpenAiChatRequest(String model, List<OpenAiMessage> messages, Double temperature, Map<String, Object> provider) {
        this(model, messages, temperature, false, 0.3, 0.15, provider, Map.of("type", "json_object"));
    }

    /** stream 지정 생성자 — penalty 적용 */
    public OpenAiChatRequest(String model, List<OpenAiMessage> messages, Double temperature, Boolean stream) {
        this(model, messages, temperature, stream, 0.3, 0.15, null, null);
    }

    /** penalty 미적용 팩토리 — 엔딩 타이틀 등 창의적 생성용 */
    public static OpenAiChatRequest withoutPenalty(String model, List<OpenAiMessage> messages, Double temperature) {
        return new OpenAiChatRequest(model, messages, temperature, false, null, null, null, null);
    }
}