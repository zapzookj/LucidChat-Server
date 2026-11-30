package com.spring.aichat.config;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.cors.CorsConfiguration;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * [프롬프트 실험실 2단계] 교차 출처 admin SPA가 429의 Retry-After를 읽을 수 있어야 한다(노출 헤더).
 * 허용 출처·허용 헤더는 바뀌지 않았음을 함께 고정한다.
 */
class SecurityConfigCorsTest {

    @Test
    void retryAfterIsExposed_andAllowedHeadersUnchanged() {
        CorsConfiguration c = new SecurityConfig(null, null, null).corsConfigurationSource()
            .getCorsConfiguration(new MockHttpServletRequest("GET", "/api/v1/admin/prompt-lab/gate/x"));
        assertThat(c).isNotNull();
        assertThat(c.getExposedHeaders()).containsExactly("Retry-After");
        assertThat(c.getAllowedHeaders()).containsExactly("Authorization", "Content-Type", "X-Requested-With", "Accept",
            "Cache-Control", "ngrok-skip-browser-warning");
        assertThat(c.getAllowedOrigins()).contains("https://admin.lucid-chat.com", "http://localhost:5174");
        assertThat(c.getAllowCredentials()).isTrue();
        assertThat(c.checkOrigin("https://evil.example")).isNull();
        assertThat(List.of(c.getAllowedMethods().toArray())).contains("GET", "POST", "PUT");
    }
}
