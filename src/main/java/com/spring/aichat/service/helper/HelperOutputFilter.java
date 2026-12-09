package com.spring.aichat.service.helper;

import com.spring.aichat.config.HelperProperties;
import com.spring.aichat.security.KeywordFilter;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * 도우미 출력 점검 — docs/69 §4-5 4·5. 도우미 발화는 항상 전체 이용가.
 *
 * <p>기존 {@link KeywordFilter}(Aho-Corasick)를 <b>도우미 출력에만</b> 켠다. 채팅 모더레이션 전역 노브
 * ({@code moderation.chat-enabled})와 분리된 {@code helper.output-filter-enabled}. 적중 시 응답을 정적 회피문으로 교체.
 * 사전 오탐률은 §9-4 미결정(실측 대상).
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class HelperOutputFilter {

    /** 필터 적중·모델 거절 시 정적 회피문 — 노아 말투, 전체 이용가. */
    public static final String STATIC_DEFLECT = "에헤헤… 그 이야기는 제가 안내해 드릴 수 있는 범위 밖이에요. 캐릭터 찾기나 이용 방법이라면 뭐든 물어봐 주세요!";

    private final KeywordFilter keywordFilter;
    private final HelperProperties props;

    /** 통과면 null, 막혔으면 카테고리 이름. */
    public String blockedCategory(String text) {
        if (!props.outputFilterEnabled() || text == null || text.isBlank()) return null;
        KeywordFilter.FilterResult r = keywordFilter.check(text);
        if (r.passed()) return null;
        log.warn("🧭 [HELPER] 출력 필터 적중 — 정적 회피문으로 교체 | category={} keyword={}", r.category(), r.matchedKeyword());
        return r.category().name();
    }
}
