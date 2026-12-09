package com.spring.aichat.service.helper;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.spring.aichat.domain.user.UserRepository;
import com.spring.aichat.service.LobbyService;
import com.spring.aichat.service.faq.FaqService;
import com.spring.aichat.service.story.StoryV2Service;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * docs/69 §3-1 3 — 보여주기 도구는 <b>이번 턴 조회 결과의 id만</b> 받는다.
 * §4-7 — 리다이렉트 턴은 검색이 secretEligible로 강제되고, 보여주기도 secretEligible만 통과한다.
 */
class HelperToolExecutorWhitelistTest {

    private final ObjectMapper om = new ObjectMapper();
    private HelperCatalogService catalog;
    private HelperToolExecutor exec;

    static HelperCatalogService.Candidate cand(long id, boolean secretEligible) {
        return new HelperCatalogService.Candidate(id, "캐릭" + id, "소개" + id, "역할", List.of("다정"), null, null,
            "EASY", "FEMALE", "OFFICIAL", false, null, null, null, null, secretEligible, "MID", 3);
    }

    @BeforeEach
    void setUp() {
        catalog = mock(HelperCatalogService.class);
        exec = new HelperToolExecutor(catalog, mock(HelperGuideRegistry.class), mock(HelperQuotaService.class),
            mock(HelperSanitizer.class), mock(HelperOutputFilter.class), mock(UserRepository.class),
            mock(StoryV2Service.class), mock(LobbyService.class), mock(FaqService.class), om,
            mock(PlatformTransactionManager.class));
    }

    private HelperTurn turn(boolean redirect) {
        return new HelperTurn(1L, "u", "닉", "s", null, redirect);
    }

    private JsonNode json(String s) throws Exception {
        return om.readTree(s);
    }

    @Test
    @DisplayName("조회하지 않은 id로 카드를 띄우면 거절된다")
    void rejectsUnseenId() throws Exception {
        var t = turn(false);
        var out = exec.execute(HelperPrompt.T_SHOW_CHARS, json("{\"items\":[{\"id\":99,\"reason\":\"x\"}]}"), t);
        assertTrue(out.isError());
        assertNull(out.block());
        assertFalse(t.cardsShown);
    }

    @Test
    @DisplayName("검색으로 본 id만 카드로 나가고, 섞인 미조회 id는 빠진다")
    void acceptsSeenIdOnly() throws Exception {
        when(catalog.search(any())).thenReturn(List.of(cand(1, false), cand(2, false)));
        var t = turn(false);
        exec.execute(HelperPrompt.T_SEARCH, json("{\"tags\":[\"다정\"]}"), t);
        var out = exec.execute(HelperPrompt.T_SHOW_CHARS,
            json("{\"items\":[{\"id\":1,\"reason\":\"a\"},{\"id\":77,\"reason\":\"b\"}]}"), t);
        assertFalse(out.isError());
        @SuppressWarnings("unchecked")
        var items = (List<Map<String, Object>>) out.block().get("items");
        assertEquals(1, items.size());
        assertEquals(1L, items.get(0).get("characterId"));
        assertTrue(out.content().contains("77"));
    }

    @Test
    @DisplayName("START_CHAT 버튼도 화이트리스트 — 미조회 characterId 거절")
    void actionWhitelist() throws Exception {
        var t = turn(false);
        var out = exec.execute(HelperPrompt.T_SHOW_ACTIONS,
            json("{\"items\":[{\"kind\":\"START_CHAT\",\"characterId\":5}]}"), t);
        assertTrue(out.isError());
    }

    @Test
    @DisplayName("상점 버튼은 energy|pass만 — 시크릿 탭 불가")
    void storeSecretTabRejected() throws Exception {
        var out = exec.execute(HelperPrompt.T_SHOW_ACTIONS,
            json("{\"items\":[{\"kind\":\"OPEN_STORE\",\"tab\":\"secret\"}]}"), turn(false));
        assertTrue(out.isError());
    }

    @Test
    @DisplayName("리다이렉트 턴: 검색 쿼리에 secretEligibleOnly가 서버에서 강제된다")
    void redirectForcesEligibleSearch() throws Exception {
        when(catalog.search(any())).thenReturn(List.of());
        exec.execute(HelperPrompt.T_SEARCH, json("{\"tags\":[\"다정\"]}"), turn(true));
        verify(catalog).search(argThat(HelperCatalogService.SearchQuery::secretEligibleOnly));

        reset(catalog);
        when(catalog.search(any())).thenReturn(List.of());
        exec.execute(HelperPrompt.T_SEARCH, json("{\"tags\":[\"다정\"]}"), turn(false));
        verify(catalog).search(argThat(q -> !q.secretEligibleOnly()));
    }

    @Test
    @DisplayName("리다이렉트 턴: 조회됐어도 secretEligible이 아니면 카드·버튼이 안 나간다")
    void redirectRejectsIneligible() throws Exception {
        var t = turn(true);
        // 상세 조회로 화이트리스트에 들어간 비대상 캐릭터
        when(catalog.get(3L)).thenReturn(cand(3, false));
        when(catalog.get(4L)).thenReturn(cand(4, true));
        exec.execute(HelperPrompt.T_DETAIL, json("{\"id\":3}"), t);
        exec.execute(HelperPrompt.T_DETAIL, json("{\"id\":4}"), t);
        var out = exec.execute(HelperPrompt.T_SHOW_CHARS,
            json("{\"items\":[{\"id\":3,\"reason\":\"a\"},{\"id\":4,\"reason\":\"b\"}]}"), t);
        @SuppressWarnings("unchecked")
        var items = (List<Map<String, Object>>) out.block().get("items");
        assertEquals(List.of(4L), items.stream().map(m -> m.get("characterId")).toList());

        var act = exec.execute(HelperPrompt.T_SHOW_ACTIONS,
            json("{\"items\":[{\"kind\":\"START_CHAT\",\"characterId\":3}]}"), t);
        assertTrue(act.isError());
    }

    @Test
    @DisplayName("suggest 칩은 intent를 모델이 정할 수 없다(항상 null) — 리다이렉트 칩은 서버만 붙인다")
    void suggestIntentAlwaysNull() throws Exception {
        var t = turn(false);
        var out = exec.execute(HelperPrompt.T_SUGGEST,
            json("{\"tone\":\"DEFLECT\",\"items\":[\"다른 얘기\",\"다른 얘기\"]}"), t);
        @SuppressWarnings("unchecked")
        var items = (List<Map<String, Object>>) out.block().get("items");
        assertEquals(1, items.size());
        assertNull(items.get(0).get("intent"));
        assertEquals("DEFLECT", t.tone);
    }

    @Test
    @DisplayName("버튼 문구 조사: 받침 유무로 와/과")
    void particle() {
        assertEquals("시에라와 대화 시작", HelperToolExecutor.actionLabel("START_CHAT", null, "시에라"));
        assertEquals("강채린과 대화 시작", HelperToolExecutor.actionLabel("START_CHAT", null, "강채린"));
        assertEquals("Mia와 대화 시작", HelperToolExecutor.actionLabel("START_CHAT", null, "Mia"));
    }

    @Test
    @DisplayName("리다이렉트 턴에서는 모델이 DEFLECT를 줘도 NORMAL로 고정된다")
    void redirectTurnToneNormal() throws Exception {
        var t = turn(true);
        var out = exec.execute(HelperPrompt.T_SUGGEST, json("{\"tone\":\"DEFLECT\",\"items\":[\"처음으로\"]}"), t);
        assertEquals("NORMAL", out.block().get("tone"));
        assertEquals("NORMAL", t.tone);
    }
}
