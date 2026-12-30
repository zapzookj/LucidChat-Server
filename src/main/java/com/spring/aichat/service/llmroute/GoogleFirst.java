package com.spring.aichat.service.llmroute;

import com.spring.aichat.config.GoogleFirstProperties;
import com.spring.aichat.external.GoogleAiClient;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * [LLM 라우팅 2차 · docs/74 §8] "Google을 먼저 부를까"의 유일한 판정. 키 없음·스위치 꺼짐·{@code LLM_ROUTING_ENABLED=false}면 아니오 —
 * 그때 호출부는 원래 경로를 그대로 탄다.
 */
@Slf4j
@Component
public class GoogleFirst {

    private final GoogleFirstProperties props;
    private final GoogleAiClient google;
    private final boolean routing;

    public GoogleFirst(GoogleFirstProperties props, GoogleAiClient google, @Value("${llm-routing.enabled:true}") boolean routing) {
        this.props = props;
        this.google = google;
        this.routing = routing;
        log.info("🧭 [GOOGLE-FIRST] 채팅 {} ({}) · 무거운 작업 {} ({})", chat() ? "1순위" : "꺼짐", props.chatModel(),
            heavy() ? "1순위" : "꺼짐", props.heavyModel());
    }

    public boolean chat() { return routing && props.chat() && google.enabled(); }

    public boolean heavy() { return routing && props.heavy() && google.enabled(); }

    /**
     * 채팅 턴의 기본 1순위. 시크릿 턴은 null — Google 정책이 노골적인 성적 내용의 생성을 성인 인증과 무관하게 금지한다
     * (Generative AI Prohibited Use Policy). 시크릿을 어디로 보낼지는 종원 결정 대기, 그때까지 원래 경로.
     */
    public LlmRouteConfig.Step chatStep(boolean secret, boolean boost) {
        if (secret || !chat()) return null;
        return new LlmRouteConfig.Step(LlmRouteConfig.GOOGLE, props.chatModel(), boost ? props.boostThinking() : props.chatThinking());
    }

    public GoogleFirstProperties props() { return props; }

    public GoogleAiClient client() { return google; }
}
