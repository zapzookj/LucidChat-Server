package com.spring.aichat.dto.admin.promptlab;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.http.converter.json.Jackson2ObjectMapperBuilder;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * [프롬프트 실험실 3단계] 요청 레코드에 sampleId를 더하면서 옛 인자 수 생성자를 남겼다 — 스프링 MVC 매퍼가 정규 생성자로 읽는지
 * (보조 생성자 때문에 생성자 선택이 흔들리지 않는지), sampleId가 없는 옛 본문도 그대로 읽히는지.
 */
class PromptLabDtosJsonTest {

    final ObjectMapper mvc = Jackson2ObjectMapperBuilder.json().build();

    @Test
    void previewAndTestRequests_readSampleId_andOldBodies() throws Exception {
        PromptLabDtos.PreviewRequest p = mvc.readValue("{\"mode\":\"THEATER_BATCH\",\"slot\":\"BOOST\",\"sampleId\":\"s_act4_2h_none\","
            + "\"speakerId\":7,\"config\":{\"slots\":{}}}", PromptLabDtos.PreviewRequest.class);
        assertThat(p.sampleId()).isEqualTo("s_act4_2h_none");
        assertThat(p.roomId()).isNull();
        assertThat(p.speakerId()).isEqualTo(7L);
        assertThat(p.config().has("slots")).isTrue();
        PromptLabDtos.TestRequest t = mvc.readValue("{\"mode\":\"THEATER_BATCH\",\"roomId\":12,\"slot\":\"NORMAL\",\"stage\":\"openrouter\"}",
            PromptLabDtos.TestRequest.class);
        assertThat(t.roomId()).isEqualTo(12L);
        assertThat(t.sampleId()).isNull();
        assertThat(t.stage()).isEqualTo("openrouter");
        PromptLabDtos.PreviewRequest old = mvc.readValue("{\"mode\":\"FREE\",\"roomId\":55,\"slot\":\"NORMAL\",\"opening\":true}",
            PromptLabDtos.PreviewRequest.class);
        assertThat(old.opening()).isTrue();
        assertThat(old.sampleId()).isNull();
    }
}
