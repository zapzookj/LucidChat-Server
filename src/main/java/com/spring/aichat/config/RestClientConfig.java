package com.spring.aichat.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.web.client.RestClient;

/**
 * OpenRouter API 통신용 RestClient 설정
 *
 * [Polish · World Seed] WorldSeedProperties도 함께 활성화.
 *   기존엔 캐릭터 시드만 yml로 받았으나 이제 세계관 시드도 yml로 받음.
 */
@Configuration
@EnableConfigurationProperties({
    OpenAiProperties.class,
    ModerationGateProperties.class, // [docs/78] 채팅 모더레이션 게이트
    ClaudeConsoleProperties.class,  // Claude Console 직결 채팅 경로
    GoogleAiStudioProperties.class,
    GoogleFirstProperties.class, // [LLM 라우팅 · docs/74] Google AI Studio 직결 경로
    HelperProperties.class,         // [docs/69] 로비 도우미(노아)
    CharacterSeedProperties.class,
    WorldSeedProperties.class,
    WorldLocationSeedProperties.class,
    CharacterRoutineSeedProperties.class,
    UserPersonaPresetSeedProperties.class,
    SceneIllustrationProperties.class  // [2026-07-30 A-1 재피벗] illustration.scene.*
})
public class RestClientConfig {

    @Bean
    public RestClient openRouterRestClient(OpenAiProperties props) {
        // OpenRouter는 Authorization: Bearer <KEY> 사용 :contentReference[oaicite:6]{index=6}
        return RestClient.builder()
            .baseUrl(props.baseUrl())
            .defaultHeader(HttpHeaders.AUTHORIZATION, "Bearer " + props.apiKey())
            // 아래 헤더들은 Optional (앱 식별용) :contentReference[oaicite:7]{index=7}
            .defaultHeader("HTTP-Referer", props.appReferer())
            .defaultHeader("X-Title", props.appTitle())
            .defaultHeader(HttpHeaders.CONTENT_TYPE, "application/json")
            .build();
    }
}