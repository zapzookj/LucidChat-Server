package com.spring.aichat.service.promptlab;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.spring.aichat.external.ClaudeChatStreamClient;
import com.spring.aichat.external.OpenRouterStreamClient;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.spring.aichat.service.promptlab.ModelChainRequestIdentityTest.props;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * [프롬프트 실험실 1단계 수리 · 리뷰 상-1] 시험 호출의 라이브 파서 판정 — 운영 턴과 같은 {@code extractJson + AiJsonOutput[V2]} 읽기, 씬 수.
 * 게이트 실제 프롬프트 시험은 이 판정(ok + 파싱 + 씬 1개 이상)으로 통과를 정한다.
 */
class PromptLabTesterLiveParseTest {

    private final PromptLabTester tester = new PromptLabTester(mock(ClaudeChatStreamClient.class),
        mock(OpenRouterStreamClient.class), null, new ObjectMapper()
            .configure(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false));

    @Test
    void liveParse_matchesLiveTurnParser() {
        // V1: 코드펜스·앞말이 붙어도 extractJson이 꺼낸다, 모르는 필드는 무시(스프링 공용 매퍼)
        PromptLabTester.LiveParse v1 = tester.liveParse("FREE",
            "좋아요!\n```json\n{\"reasoning\":\"r\",\"scenes\":[{\"narration\":\"n\",\"dialogue\":\"d\",\"emotion\":\"JOY\"}],\"unknown_key\":1}\n```");
        assertThat(v1.parsed()).isTrue();
        assertThat(v1.scenes()).isEqualTo(1);
        // V1 빈 씬: 운영 파서는 읽지만 게이트는 씬 1개 이상을 요구한다(liveUsable)
        PromptLabTester.LiveParse empty = tester.liveParse("FREE", "{\"scenes\":[]}");
        assertThat(empty.parsed()).isTrue();
        assertThat(empty.scenes()).isZero();
        // 자연어 응답 = 파싱 실패
        assertThat(tester.liveParse("FREE", "안녕! 오늘은 날씨가 좋네.").parsed()).isFalse();
        // 타입이 계약과 다르면(scenes가 문자열) 운영 파서가 던진다 = 실패
        assertThat(tester.liveParse("FREE", "{\"scenes\":\"없음\"}").parsed()).isFalse();
        // V2: 빈 씬은 운영도 PARSE_ERROR
        assertThat(tester.liveParse("STORY", "{\"scenes\":[]}").parsed()).isFalse();
        PromptLabTester.LiveParse v2 = tester.liveParse("STORY",
            "{\"scenes\":[{\"speaker\":\"a\",\"dialogue\":\"x\"},{\"speaker\":\"b\",\"dialogue\":\"y\"}],\"dialogue_options\":[\"1\"]}");
        assertThat(v2.parsed()).isTrue();
        assertThat(v2.scenes()).isEqualTo(2);
        // [3단계] 극장 배치 = 운영 배치 파서(extractJson → LlmSceneBatchOutput) + 씬 1개 이상(validateBatch)
        assertThat(tester.liveParse("THEATER_BATCH", "{}").parsed()).isFalse();
        assertThat(tester.liveParse("THEATER_BATCH", "{\"scenes\":[]}").parsed()).isFalse();
        assertThat(tester.liveParse("THEATER_BATCH", "안녕").parsed()).isFalse();
        PromptLabTester.LiveParse th = tester.liveParse("THEATER_BATCH",
            "```json\n{\"scenes\":[{\"narration\":\"n\",\"speaker\":\"AVATAR\"},{\"dialogue\":\"d\"}],\"unknown_key\":1}\n```");
        assertThat(th.parsed()).isTrue();
        assertThat(th.scenes()).isEqualTo(2);
        // 계약 위반 타입(used_director_commands가 문자열 목록) = 운영도 실패
        assertThat(tester.liveParse("THEATER_BATCH", "{\"scenes\":[{\"narration\":\"n\"}],\"used_director_commands\":[\"x\"]}").parsed())
            .isFalse();
        // 모르는 모드는 판정하지 않는다
        assertThat(tester.liveParse("NOPE", "{}")).isNull();
    }

    @Test
    void openRouterCall_carriesLiveParseIntoResult() throws Exception {
        try (LocalSseServer server = new LocalSseServer()) {
            server.responseBody = "data: {\"choices\":[{\"delta\":{\"content\":\"{\\\"scenes\\\":[{\\\"dialogue\\\":\\\"hi\\\"}]}\"}}]}\n\n"
                + "data: {\"choices\":[{\"delta\":{},\"finish_reason\":\"stop\"}]}\n\ndata: [DONE]\n\n";
            PromptLabTester t = new PromptLabTester(mock(ClaudeChatStreamClient.class),
                new OpenRouterStreamClient(props(server.baseUrl()), new ObjectMapper()), null);
            PromptLabTester.Result r = t.callOpenRouter("STORY", "NORMAL", null,
                SlotCodeDefaults.compute(8192, ModelChainRequestIdentityTest.CLAUDE_PROD, "google/x", "google/y").get("NORMAL").openrouter(),
                List.of(com.spring.aichat.dto.openai.OpenAiMessage.user("x")), "gate_live", null);
            assertThat(r.ok()).isTrue();
            assertThat(r.liveParsed()).isTrue();
            assertThat(r.sceneCount()).isEqualTo(1);
            assertThat(r.liveUsable()).isTrue();
        }
    }
}
