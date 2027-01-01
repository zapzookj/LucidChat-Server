package com.spring.aichat.service.llmroute;

import com.spring.aichat.config.GoogleFirstProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.spring.aichat.config.GoogleAiStudioProperties;
import com.spring.aichat.config.OpenAiProperties;
import com.spring.aichat.external.GoogleAiClient;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * [LLM 라우팅 2차 · docs/74 §8] "Google을 먼저 부를까"의 유일한 판정. 키 없음·스위치 꺼짐·{@code LLM_ROUTING_ENABLED=false}면 아니오 —
 * 그때 호출부는 원래 경로를 그대로 탄다.
 *
 * <p>[docs/74 §9 · 종원 결정 2027-01-02] 가는 길은 둘이다: OpenRouter(기본) 또는 Google AI Studio 직결({@code LLM_GOOGLE_VIA=google}).
 * 모델과 나머지 동작은 같다. 어드민에 저장한 GOOGLE 순위는 이 값과 무관하게 직결이다.
 */
@Slf4j
@Component
public class GoogleFirst {

    private final GoogleFirstProperties props;
    private final GoogleAiClient google;
    private final boolean routing;
    private final boolean openRouter;

    @Autowired
    public GoogleFirst(GoogleFirstProperties props, GoogleAiClient direct, GoogleAiStudioProperties studio, OpenAiProperties or, ObjectMapper om,
                       @Value("${llm-routing.google-first.via:openrouter}") String via, @Value("${llm-routing.enabled:true}") boolean routing) {
        this(props, "google".equalsIgnoreCase(via.trim()) ? direct : new GoogleAiClient(new GoogleAiStudioProperties(or.apiKey(), or.baseUrl(),
            studio.firstTextDeadlineMs(), studio.idleTimeoutMs(), studio.keyCooldownSec(), studio.errorCooldownSec()), om, true),
            routing, !"google".equalsIgnoreCase(via.trim()));
    }

    public GoogleFirst(GoogleFirstProperties props, GoogleAiClient google, boolean routing) {
        this(props, google, routing, false);
    }

    private GoogleFirst(GoogleFirstProperties props, GoogleAiClient google, boolean routing, boolean openRouter) {
        this.props = props;
        this.google = google;
        this.routing = routing;
        this.openRouter = openRouter;
        log.info("🧭 [GOOGLE-FIRST] {} 경유 · 채팅 {} ({}) · 무거운 작업 {} ({})", provider(), chat() ? "1순위" : "꺼짐", props.chatModel(),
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
        return new LlmRouteConfig.Step(openRouter ? LlmRouteConfig.OPENROUTER : LlmRouteConfig.GOOGLE, props.chatModel(), boost ? props.boostThinking() : props.chatThinking());
    }

    public GoogleFirstProperties props() { return props; }

    public GoogleAiClient client() { return google; }

    /** 기록에 남길 공급자 이름. */
    public String provider() { return openRouter ? "openrouter" : "google"; }
}
