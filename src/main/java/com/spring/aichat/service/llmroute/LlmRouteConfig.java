package com.spring.aichat.service.llmroute;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * [LLM 라우팅 · docs/74] 라우팅 설정 = 호출 지점 → 순위 목록(최대 3). 목록이 없거나 빈 호출 지점은 <b>코드 경로</b>(설정 전과 같은 동작).
 * 빈 설정({@code {"routes":{}}})은 모든 호출 지점이 코드 경로다.
 */
public record LlmRouteConfig(Map<String, List<Step>> routes) {

    public static final String CLAUDE = "CLAUDE";
    public static final String GOOGLE = "GOOGLE";
    public static final String OPENROUTER = "OPENROUTER";
    public static final List<String> PROVIDERS = List.of(CLAUDE, GOOGLE, OPENROUTER);
    public static final int MAX_STEPS = 3;

    public LlmRouteConfig {
        Map<String, List<Step>> m = new LinkedHashMap<>();
        if (routes != null) routes.forEach((k, v) -> { if (v != null && !v.isEmpty()) m.put(k, List.copyOf(v)); });
        routes = Collections.unmodifiableMap(m);
    }

    public static LlmRouteConfig empty() {
        return new LlmRouteConfig(null);
    }

    /** 순위 1칸. {@code thinking}은 GOOGLE 전용 사고 수준(minimal|low|medium|high, null = low). */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Step(String provider, String model, String thinking) {
        public Step {
            provider = provider == null ? null : provider.trim().toUpperCase(java.util.Locale.ROOT);
            model = model == null ? null : model.trim();
            thinking = thinking == null || thinking.isBlank() ? null : thinking.trim().toLowerCase(java.util.Locale.ROOT);
        }
    }
}
