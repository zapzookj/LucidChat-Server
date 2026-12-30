package com.spring.aichat.service.helper;

import com.anthropic.core.ObjectMappers;
import com.anthropic.models.messages.*;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.spring.aichat.config.*;
import com.spring.aichat.external.GoogleAiClient;
import com.spring.aichat.service.llmroute.GoogleFirst;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** [docs/74 §8] 노아: Claude 형식 ↔ Gemini 형식. 도구 호출의 서명이 다음 라운드에 그대로 돌아가야 한다. */
class HelperGoogleBridgeTest {

    static final ObjectMapper OM = new ObjectMapper();

    static HelperProperties helper() {
        return new org.springframework.boot.context.properties.bind.Binder(new org.springframework.boot.context.properties.source.MapConfigurationPropertySource(
            java.util.Map.of("helper.enabled", "true"))).bind("helper", HelperProperties.class).get();
    }

    static HelperGoogleBridge bridge(GoogleAiClient g) {
        return new HelperGoogleBridge(new GoogleFirst(new GoogleFirstProperties(true, true, null, null, null, null, null, null), g, true), helper());
    }

    static MessageCreateParams.Builder params() {
        MessageCreateParams.Builder b = MessageCreateParams.builder().model("claude-haiku-5-5").maxTokens(900)
            .systemOfTextBlockParams(List.of(TextBlockParam.builder().text(HelperPrompt.system(List.of("start"))).build(),
                TextBlockParam.builder().text(HelperPrompt.turnContext("손님", 10, 20, "", null, false, false)).build()));
        for (Tool t : HelperPrompt.tools(List.of("start"))) b.addTool(t);
        return b.toolChoice(ToolChoiceTool.builder().name(HelperPrompt.T_SEARCH).build()).addUserMessage("다정한 캐릭터 추천해 줘");
    }

    @Test
    void 도구_호출이_서명과_함께_왕복한다() throws Exception {
        GoogleAiClient g = mock(GoogleAiClient.class);
        when(g.enabled()).thenReturn(true);
        when(g.generateRaw(any(), any(), anyLong(), anyBoolean())).thenReturn(OM.readTree("""
            {"candidates":[{"content":{"parts":[{"functionCall":{"name":"%s","args":{"query":"다정"}},"thoughtSignature":"SIG"}]},"finishReason":"STOP"}],
             "usageMetadata":{"promptTokenCount":10,"candidatesTokenCount":3,"thoughtsTokenCount":4},"modelVersion":"gemini-helium"}""".formatted(HelperPrompt.T_SEARCH)));
        HelperGoogleBridge b = bridge(g);
        Message m = b.create(params().build());
        ToolUseBlock use = m.content().get(0).asToolUse();
        assertThat(use.name()).isEqualTo(HelperPrompt.T_SEARCH);
        assertThat(m.stopReason()).contains(StopReason.TOOL_USE);
        assertThat(m.usage().outputTokens()).isEqualTo(7);

        JsonNode next = b.toGemini(ObjectMappers.jsonMapper().valueToTree(params().addMessage(m).addUserMessageOfContentBlockParams(List.of(
            ContentBlockParam.ofToolResult(ToolResultBlockParam.builder().toolUseId(use.id()).content("없음").build()))).build()._body()), "low");
        JsonNode call = next.at("/contents/1/parts/0"), result = next.at("/contents/2/parts/0/functionResponse");
        assertThat(call.path("thoughtSignature").asText()).isEqualTo("SIG");
        assertThat(call.at("/functionCall/args/query").asText()).isEqualTo("다정");
        assertThat(result.path("name").asText()).isEqualTo(HelperPrompt.T_SEARCH);
        assertThat(result.at("/response/result").asText()).isEqualTo("없음");
        assertThat(next.at("/toolConfig/functionCallingConfig/allowedFunctionNames/0").asText()).isEqualTo(HelperPrompt.T_SEARCH);
    }

    /** Claude가 시작한 턴은 서명이 없어 이어받지 않는다(부르지도 않는다). */
    @Test
    void 다른_공급자가_시작한_턴은_건너뛴다() {
        GoogleAiClient g = mock(GoogleAiClient.class);
        when(g.enabled()).thenReturn(true);
        MessageCreateParams p = params().addAssistantMessageOfContentBlockParams(List.of(ContentBlockParam.ofToolUse(ToolUseBlockParam.builder()
            .id("toolu_01abc").name(HelperPrompt.T_SEARCH).input(com.anthropic.core.JsonValue.from(java.util.Map.of("query", "다정"))).build()))).build();
        assertThatThrownBy(() -> bridge(g).create(p)).isInstanceOf(GoogleAiClient.GoogleApiException.class);
        verify(g, never()).generateRaw(any(), any(), anyLong(), anyBoolean());
    }

    /** 실제 호출(GOOGLE_AI_LIVE_TEST=1): 강제 검색 → 결과 돌려주기 → 다음 응답. */
    @Test
    void 실제_도구_왕복() {
        Assumptions.assumeTrue("1".equals(System.getenv("GOOGLE_AI_LIVE_TEST")));
        HelperGoogleBridge b = bridge(new GoogleAiClient(new GoogleAiStudioProperties(System.getenv("GEMINI_API_KEY"), null, null, null, null, null), OM));
        Message m = b.create(params().build());
        System.out.println("[LIVE] 노아 1: " + m.content() + " " + m.usage().outputTokens());
        ToolUseBlock use = m.content().stream().filter(ContentBlock::isToolUse).findFirst().orElseThrow().asToolUse();
        Message n = b.create(params().toolChoice(ToolChoiceAuto.builder().build()).addMessage(m).addUserMessageOfContentBlockParams(List.of(ContentBlockParam.ofToolResult(
            ToolResultBlockParam.builder().toolUseId(use.id()).content("[{\"id\":1,\"name\":\"유나\",\"tagline\":\"말수가 적지만 다정한 사서\"}]").build()))).build());
        System.out.println("[LIVE] 노아 2: " + n.content());
        assertThat(n.content()).isNotEmpty();
    }
}
