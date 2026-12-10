package com.spring.aichat.service.helper;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 도우미 한 턴(유저 메시지 1개)의 상태. 워커 스레드 하나만 만진다.
 *
 * <p>핵심은 <b>이번 턴 조회 화이트리스트</b>(docs/69 §3-1 3): 보여주기 도구는 여기 있는 id만 받는다 —
 * UGC 소개문 인젝션이 모델을 흔들어도 화면에 나갈 수 있는 건 실제로 검색된 대상뿐이다.
 */
public class HelperTurn {

    public record WorldView(String worldId, String name, String tagline, List<String> moodKeywords, int heroineCount,
                            boolean hasExistingRoom, Long existingRoomId, String thumbnailUrl, String source) {}

    final Long userId;
    final String username;
    final String nickname;
    final String sessionId;
    final String policyCategory;
    /** §4-7 리다이렉트 턴 — search_characters에 secretEligible 강제, show_characters도 secretEligible만 */
    final boolean adultRedirect;

    /** 이번 턴 조회 도구가 돌려준 캐릭터(화이트리스트) */
    final Map<Long, HelperCatalogService.Candidate> seenCharacters = new LinkedHashMap<>();
    /** 이번 턴 list_worlds 결과(화이트리스트) */
    final Map<String, WorldView> seenWorlds = new LinkedHashMap<>();

    final List<Map<String, Object>> blocks = new ArrayList<>();
    final List<Map<String, Object>> toolCalls = new ArrayList<>();
    final StringBuilder text = new StringBuilder();
    final Set<String> echoProbes = new LinkedHashSet<>();
    final List<String> summaryParts = new ArrayList<>();

    String tone = "NORMAL";
    boolean handoffShown;
    boolean cardsShown;
    boolean guideOrActionShown;
    boolean troubled;

    long inputTokens;
    long outputTokens;
    long cacheReadTokens;
    long cacheWriteTokens;
    int calls;

    HelperTurn(Long userId, String username, String nickname, String sessionId, String policyCategory, boolean adultRedirect) {
        this.userId = userId;
        this.username = username;
        this.nickname = nickname;
        this.sessionId = sessionId;
        this.policyCategory = policyCategory;
        this.adultRedirect = adultRedirect;
    }

    /**
     * 턴의 최종 감정(§3-3 규칙): 난처함(handoff·회피·필터·거절) > 기쁨(카드) > 안내(인용·버튼) > 기본.
     * THINKING은 도구 실행 중에만 스트림으로 나간다.
     */
    String finalEmotion() {
        if (troubled || handoffShown || "DEFLECT".equals(tone)) return HelperEmotion.TROUBLED;
        if (cardsShown) return HelperEmotion.JOY;
        if (guideOrActionShown) return HelperEmotion.GUIDE;
        return HelperEmotion.IDLE;
    }
}
