package com.spring.aichat.service.llmroute;

import com.spring.aichat.external.GoogleAiClient;
import com.spring.aichat.service.llmroute.LlmRouteConfig.Step;
import com.spring.aichat.service.promptlab.SecretModelPolicy;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * [LLM 라우팅 · docs/74 §4] 정적 검증 — 순수 함수. 오류가 하나라도 있으면 저장을 막는다. 런타임도 로드 때 같은 검증을 돌려
 * 오류가 있는 호출 지점만 코드 경로로 내린다(배포로 키가 빠지거나 규칙이 바뀐 경우).
 */
public final class LlmRouteValidator {

    private LlmRouteValidator() {}

    /** 프로바이더 키 유무(서버 env). */
    public record Availability(boolean claude, boolean google, boolean openrouter) {
        public boolean has(String provider) {
            return switch (provider) {
                case LlmRouteConfig.CLAUDE -> claude;
                case LlmRouteConfig.GOOGLE -> google;
                case LlmRouteConfig.OPENROUTER -> openrouter;
                default -> false;
            };
        }
    }

    public record Issue(String point, Integer rank, String code, String message) {}

    private static final Pattern MODEL_ID = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._:/\\-]{1,99}");

    public static List<Issue> validate(LlmRouteConfig cfg, Availability avail, SecretModelPolicy secretPolicy) {
        List<Issue> out = new ArrayList<>();
        if (cfg == null) return out;
        for (Map.Entry<String, List<Step>> e : cfg.routes().entrySet()) {
            String key = e.getKey();
            LlmRouteCatalog.Point p = LlmRouteCatalog.point(key);
            if (p == null) {
                out.add(new Issue(key, null, "UNKNOWN_POINT", "모르는 호출 지점입니다: " + key));
                continue;
            }
            List<Step> steps = e.getValue();
            if (steps.size() > LlmRouteConfig.MAX_STEPS)
                out.add(new Issue(key, null, "TOO_MANY_STEPS", "순위는 " + LlmRouteConfig.MAX_STEPS + "개까지입니다"));
            Set<String> seen = new HashSet<>();
            for (int i = 0; i < steps.size(); i++) {
                Step s = steps.get(i);
                int rank = i + 1;
                if (s == null || s.provider() == null || !LlmRouteConfig.PROVIDERS.contains(s.provider())) {
                    out.add(new Issue(key, rank, "UNKNOWN_PROVIDER", rank + "순위: 프로바이더를 고르세요"));
                    continue;
                }
                String model = s.model();
                if (model == null || model.isBlank()) {
                    out.add(new Issue(key, rank, "MODEL_REQUIRED", rank + "순위: 모델을 적어 주세요"));
                    continue;
                }
                if (!MODEL_ID.matcher(model).matches()) {
                    out.add(new Issue(key, rank, "MODEL_FORMAT", rank + "순위: 모델 이름에 쓸 수 없는 글자가 있습니다"));
                    continue;
                }
                if (!avail.has(s.provider()))
                    out.add(new Issue(key, rank, "PROVIDER_KEY_MISSING",
                        rank + "순위: 서버에 " + s.provider() + " 키가 없습니다(.env 등록 후 재시작)"));
                switch (s.provider()) {
                    case LlmRouteConfig.CLAUDE -> {
                        if (p.secret())
                            out.add(new Issue(key, rank, "SECRET_NO_CLAUDE",
                                rank + "순위: 시크릿에는 Claude를 쓸 수 없습니다(성인 수위는 거절됩니다)"));
                        if (!model.startsWith("claude-"))
                            out.add(new Issue(key, rank, "MODEL_PROVIDER_MISMATCH",
                                rank + "순위: Claude 직결 모델 이름은 claude-로 시작합니다"));
                    }
                    case LlmRouteConfig.GOOGLE -> {
                        if (model.contains("/"))
                            out.add(new Issue(key, rank, "MODEL_PROVIDER_MISMATCH",
                                rank + "순위: AI Studio 직결 모델 이름에는 '/'가 없습니다(예: gemini-3-flash-preview)"));
                        if (s.thinking() != null && !GoogleAiClient.THINKING_LEVELS.contains(s.thinking()))
                            out.add(new Issue(key, rank, "THINKING_LEVEL", rank + "순위: 사고 수준은 minimal·low·medium·high·xhigh 중 하나입니다"));
                    }
                    case LlmRouteConfig.OPENROUTER -> {
                        if (!model.contains("/"))
                            out.add(new Issue(key, rank, "MODEL_PROVIDER_MISMATCH",
                                rank + "순위: OpenRouter 모델 이름은 '제공사/모델' 꼴입니다(예: google/gemini-3-flash-preview)"));
                        else if (p.secret() && secretPolicy != null && !secretPolicy.allows(model))
                            out.add(new Issue(key, rank, "SECRET_MODEL_NOT_ALLOWED",
                                rank + "순위: 시크릿에 허용되지 않은 OpenRouter 모델입니다(허용: " + secretPolicy + ")"));
                    }
                    default -> { }
                }
                if (s.thinking() != null && !LlmRouteConfig.GOOGLE.equals(s.provider()))
                    out.add(new Issue(key, rank, "THINKING_NOT_APPLICABLE", rank + "순위: 사고 수준은 AI Studio 직결에서만 정합니다"));
                if (!seen.add(s.provider() + "|" + model))
                    out.add(new Issue(key, rank, "DUPLICATE_STEP", rank + "순위가 앞 순위와 같습니다"));
            }
        }
        return out;
    }
}
