package com.spring.aichat.service.moderation.gate;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.spring.aichat.config.ModerationGateProperties;
import com.spring.aichat.config.ModerationGateProperties.Mode;
import com.spring.aichat.config.OpenAiProperties;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/** 실제 설정 파일로 빈이 뜨는지, 운영에서만 기록 상태인지 본다. */
class ModerationGateWiringTest {

    @Configuration
    @EnableConfigurationProperties(ModerationGateProperties.class)
    @Import({ModerationDecisionClient.class, ModerationGateRecorder.class})
    static class Beans {
        @Bean ObjectMapper objectMapper() { return new ObjectMapper(); }
        @Bean JdbcTemplate jdbcTemplate() { return mock(JdbcTemplate.class); }
        @Bean OpenAiProperties openAiProperties() { return new OpenAiProperties("k", "http://localhost", null, null, null, null, null); }
    }

    @Test
    void 운영은_기록_나머지는_꺼짐() {
        assertMode(Mode.OFF, "spring.profiles.active=default");
        assertMode(Mode.RECORD, "spring.profiles.active=prod,characters,worlds,v2");
        assertMode(Mode.OFF, "spring.profiles.active=prod", "MODERATION_GATE_MODE=OFF");
    }

    private void assertMode(Mode expected, String... properties) {
        new ApplicationContextRunner().withInitializer(new ConfigDataApplicationContextInitializer())
            .withPropertyValues(properties).withUserConfiguration(Beans.class).run(ctx -> {
                assertThat(ctx).hasNotFailed().hasSingleBean(ModerationGateRecorder.class);
                ModerationGateProperties p = ctx.getBean(ModerationGateProperties.class);
                assertThat(p.mode()).isEqualTo(expected);
                assertThat(p.model()).isEqualTo("typesafe/jev-1.13");
                assertThat(p.explicitThreshold()).isEqualTo(0.4);
            });
    }
}
