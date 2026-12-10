package com.spring.aichat.service.helper;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 도우미 일별 계측 — docs/69 §8. 분석 파이프라인이 없으므로(§8 서두) Redis 해시 하나에 일별로 센다.
 *
 * <p>키 {@code helper:stat:{yyyyMMdd}} (HINCRBY, 40일 보존) + 일별 고유 사용자 HyperLogLog {@code helper:users:{day}}.
 * 원가는 마이크로달러 정수로 누적한다. 전부 best-effort — 실패해도 대화는 계속된다.
 * 원본 기록은 helper_messages(usage·toolCalls·tone)에 있다. 이건 어드민 카드용 요약이다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class HelperStatsService {

    private static final Duration TTL = Duration.ofDays(40);
    private static final Pattern EVENT_NAME = Pattern.compile("^helper_[a-z_]{2,40}$");

    public static final String MSG_OK = "msg_ok";
    public static final String MSG_UNAVAILABLE = "msg_unavailable";
    public static final String QUOTA_HIT = "quota_hit";
    public static final String GLOBAL_CAP_HIT = "global_cap_hit";
    public static final String DEFLECT = "deflect";
    public static final String POLICY_ROUTE = "policy_route";
    public static final String INJECTION_FLAG = "injection_flag";
    public static final String OUTPUT_FILTERED = "output_filtered";
    public static final String POLICY_REWRITE = "policy_rewrite";
    public static final String REFUSAL = "refusal";
    public static final String REDIRECT_OFFERED = "redirect_offered";
    public static final String REDIRECT_TAKEN = "redirect_taken";
    public static final String CARDS_SHOWN = "cards_shown";
    public static final String HANDOFF = "handoff";
    public static final String UGC_ECHO = "ugc_echo";
    public static final String TOOL_ROUNDS = "tool_rounds";
    public static final String COST_MICRO_USD = "cost_micro_usd";
    public static final String TOKENS_IN = "tokens_in";
    public static final String TOKENS_OUT = "tokens_out";
    public static final String TOKENS_CACHE_READ = "tokens_cache_read";
    public static final String TOKENS_CACHE_WRITE = "tokens_cache_write";

    private final StringRedisTemplate redis;

    public void incr(String field) {
        incr(field, 1);
    }

    public void incr(String field, long by) {
        if (by == 0) return;
        String key = statKey(HelperQuotaService.today());
        try {
            redis.opsForHash().increment(key, field, by);
            redis.expire(key, TTL);
        } catch (Exception e) {
            log.debug("[HELPER] stat 실패 {}", field);
        }
    }

    public void markUser(Long userId) {
        String key = "helper:users:" + HelperQuotaService.today();
        try {
            redis.opsForHyperLogLog().add(key, String.valueOf(userId));
            redis.expire(key, TTL);
        } catch (Exception e) {
            log.debug("[HELPER] user hll 실패");
        }
    }

    /** FE 이벤트(§8-2) — 이름만 센다(속성은 저장하지 않는다 — 개인정보·용량). 허용 패턴 밖은 버린다. */
    public int recordClientEvents(List<String> names) {
        if (names == null) return 0;
        int n = 0;
        for (String name : names) {
            if (name == null || !EVENT_NAME.matcher(name).matches()) continue;
            incr("ev:" + name);
            if (++n >= 50) break;
        }
        return n;
    }

    /** 어드민: 최근 days일(오늘 포함, 최신 먼저). */
    public List<Map<String, Object>> daily(int days) {
        List<Map<String, Object>> out = new ArrayList<>();
        LocalDate today = LocalDate.now(HelperQuotaService.KST);
        for (int i = 0; i < days; i++) {
            String day = today.minusDays(i).format(java.time.format.DateTimeFormatter.BASIC_ISO_DATE);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("date", day);
            try {
                Map<Object, Object> h = redis.opsForHash().entries(statKey(day));
                Map<String, Long> counters = new LinkedHashMap<>();
                h.forEach((k, v) -> counters.put(String.valueOf(k), parse(v)));
                row.put("counters", counters);
                Long users = redis.opsForHyperLogLog().size("helper:users:" + day);
                row.put("users", users == null ? 0 : users);
                row.put("costUsd", counters.getOrDefault(COST_MICRO_USD, 0L) / 1_000_000.0);
            } catch (Exception e) {
                row.put("error", "redis");
            }
            out.add(row);
        }
        return out;
    }

    private static long parse(Object v) {
        try {
            return Long.parseLong(String.valueOf(v));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    static String statKey(String day) {
        return "helper:stat:" + day;
    }
}
