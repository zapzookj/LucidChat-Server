package com.spring.aichat.external;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.spring.aichat.dto.openai.OpenAiMessage;
import com.spring.aichat.external.GoogleAiClient.GoogleApiException;
import com.spring.aichat.external.GoogleAiClient.GoogleCall;
import com.spring.aichat.external.OpenRouterClient.JsonCompletion;
import com.spring.aichat.service.llmroute.GoogleFirst;
import com.spring.aichat.service.util.LlmOutputParser;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * [LLM 라우팅 2차 · docs/74 §8] 무거운 JSON 생성(극장 배치·엔딩, 캐릭터·세계관 제작 글)의 창구.
 * 1순위 = Google 직결(Neon), 실패(오류·시간 초과·차단·잘림·JSON 아님)하면 {@link OpenRouterClient}의 원래 호출 그대로.
 * 1순위가 꺼져 있으면(키 없음·스위치) 원래 호출만 한다 — 요청 바이트가 예전과 같다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class HeavyJsonClient {

    /** 사고 토큰이 출력 한도를 같이 쓴다 — GoogleAiClient의 여유분에 더해 준다. */
    private static final int EXTRA_TOKENS = 4096;

    private final OpenRouterClient openRouter;
    private final GoogleFirst googleFirst;
    private final ObjectMapper om;

    public String completeJson(String model, String system, String user, int maxTokens, double temperature) {
        return completeJson(model, system, user, maxTokens, temperature, false);
    }

    public String completeJson(String model, String system, String user, int maxTokens, double temperature, boolean secret) {
        return completeJsonDetailed(model, system, user, maxTokens, temperature, secret, null).content();
    }

    /**
     * model·temperature는 원래 경로에만 쓰인다.
     *
     * @param original true면 Google 직결을 건너뛴다 — 시크릿 방(정책, {@link GoogleFirst#chatStep})이거나 모델을 관리자가 직접 골랐을 때
     * @param list     비어 있으면 안 되는 배열의 이름(null = 보지 않음). 비었으면 못 쓰는 응답으로 보고 원래 경로로 간다
     */
    public JsonCompletion completeJsonDetailed(String model, String system, String user, int maxTokens, double temperature, boolean original, String list) {
        if (!original && googleFirst != null && googleFirst.heavy()) {
            var p = googleFirst.props();
            try {
                GoogleAiClient.Completion c = googleFirst.client().generate(
                    new GoogleCall(p.heavyModel(), p.heavyThinking(), maxTokens + EXTRA_TOKENS, true),
                    List.of(OpenAiMessage.system(system), OpenAiMessage.user(user)), p.heavyTimeoutMs(), true);
                if (!usable(c.text(), list)) throw new GoogleApiException(200, GoogleAiClient.FAIL_NON_JSON, "JSON 객체가 아니거나 비었습니다");
                log.info("🧭 [HEAVY] {} {} | {}ms | in={} out={}(사고 {})", googleFirst.provider(), c.responseModel(), c.latencyMs(), c.inputTokens(),
                    c.outputTokens(), c.thoughtTokens());
                return new JsonCompletion(c.text(), "stop", c.responseModel(), c.inputTokens(), c.outputTokens(), c.cachedTokens(),
                    false, maxTokens, c.latencyMs(), googleFirst.provider(), p.heavyModel());
            } catch (GoogleApiException e) {
                log.warn("🧭 [HEAVY] 1순위 {} {} 실패({}) — 원래 경로 {}로", googleFirst.provider(), p.heavyModel(), e.kind(), model);
            }
        }
        return openRouter.completeJsonDetailed(model, system, user, maxTokens, temperature);
    }

    private boolean usable(String text, String list) {
        try {
            var n = om.readTree(LlmOutputParser.extractJson(text));
            return n.isObject() && (list == null || n.path(list).isArray() && !n.path(list).isEmpty());
        } catch (Exception e) {
            return false;
        }
    }
}
