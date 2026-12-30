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
        return completeJsonDetailed(model, system, user, maxTokens, temperature, secret).content();
    }

    /** @param secret 시크릿 방이면 true — Google 직결을 건너뛴다(정책, {@link GoogleFirst#chatStep}). model·temperature는 원래 경로에만 쓰인다 */
    public JsonCompletion completeJsonDetailed(String model, String system, String user, int maxTokens, double temperature, boolean secret) {
        if (!secret && googleFirst != null && googleFirst.heavy()) {
            var p = googleFirst.props();
            try {
                GoogleAiClient.Completion c = googleFirst.client().generate(
                    new GoogleCall(p.heavyModel(), p.heavyThinking(), maxTokens + EXTRA_TOKENS, true),
                    List.of(OpenAiMessage.system(system), OpenAiMessage.user(user)), p.heavyTimeoutMs(), true);
                if (!isObject(c.text())) throw new GoogleApiException(200, GoogleAiClient.FAIL_NON_JSON, "JSON 객체가 아닙니다");
                log.info("🧭 [HEAVY] google {} | {}ms | in={} out={}(사고 {})", c.responseModel(), c.latencyMs(), c.inputTokens(),
                    c.outputTokens(), c.thoughtTokens());
                return new JsonCompletion(c.text(), "stop", c.responseModel(), c.inputTokens(), c.outputTokens(), c.cachedTokens(),
                    false, maxTokens, c.latencyMs(), "google");
            } catch (GoogleApiException e) {
                log.warn("🧭 [HEAVY] 1순위 google {} 실패({}) — 원래 경로 {}로", p.heavyModel(), e.kind(), model);
            }
        }
        return openRouter.completeJsonDetailed(model, system, user, maxTokens, temperature);
    }

    private boolean isObject(String text) {
        try {
            return om.readTree(LlmOutputParser.extractJson(text)).isObject();
        } catch (Exception e) {
            return false;
        }
    }
}
