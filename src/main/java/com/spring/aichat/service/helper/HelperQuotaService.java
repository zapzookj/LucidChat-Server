package com.spring.aichat.service.helper;

import com.spring.aichat.config.HelperProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.UUID;

/**
 * 도우미 일일 횟수·전역 상한·동시 스트림 잠금 — docs/69 §5-4.
 *
 * <ul>
 *   <li>키: {@code helper:daily:{userId}:{yyyyMMdd(KST)}}, 전역 {@code helper:global:{yyyyMMdd}}. EXPIRE 48h.</li>
 *   <li><b>선차감</b>: Lua 한 번에 INCR → 한도 초과면 DECR하고 거절. 동시 요청 경쟁에도 한도를 넘지 않는다.</li>
 *   <li>모델 호출이 실패하면 {@link #refund} — DECR(0 밑으로 내려가지 않게).</li>
 *   <li><b>Redis 장애 = 도우미 정지(fail-closed)</b>. ApiRateLimiter(fail-open)와 반대다 — 목적이 비용 상한이라서.
 *       모든 메서드는 Redis 오류를 {@link HelperUnavailableException}으로 던진다.</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class HelperQuotaService {

    public static final ZoneId KST = ZoneId.of("Asia/Seoul");
    private static final DateTimeFormatter DAY = DateTimeFormatter.BASIC_ISO_DATE;
    private static final long KEY_TTL_SEC = Duration.ofHours(48).toSeconds();
    /** 잠금 TTL — SSE 타임아웃(180s)보다 길게: 턴 도중 풀리면 같은 유저 턴이 겹친다(리뷰 3). */
    private static final long LOCK_TTL_SEC = 240;

    /** 반환: 사용 후 횟수(≥1) | -1 유저 한도 초과 | -2 전역 상한 초과 */
    private static final DefaultRedisScript<Long> CONSUME = new DefaultRedisScript<>("""
        local u = redis.call('INCR', KEYS[1])
        if u == 1 then redis.call('EXPIRE', KEYS[1], ARGV[2]) end
        if u > tonumber(ARGV[1]) then
          redis.call('DECR', KEYS[1])
          return -1
        end
        local cap = tonumber(ARGV[3])
        if cap > 0 then
          local g = redis.call('INCR', KEYS[2])
          if g == 1 then redis.call('EXPIRE', KEYS[2], ARGV[2]) end
          if g > cap then
            redis.call('DECR', KEYS[2])
            redis.call('DECR', KEYS[1])
            return -2
          end
        end
        return u
        """, Long.class);

    private static final DefaultRedisScript<Long> REFUND = new DefaultRedisScript<>("""
        for i, k in ipairs(KEYS) do
          local v = tonumber(redis.call('GET', k) or '0')
          if v > 0 then redis.call('DECR', k) end
        end
        return 1
        """, Long.class);

    private static final DefaultRedisScript<Long> UNLOCK = new DefaultRedisScript<>("""
        if redis.call('GET', KEYS[1]) == ARGV[1] then return redis.call('DEL', KEYS[1]) end
        return 0
        """, Long.class);

    private final StringRedisTemplate redis;
    private final HelperProperties props;

    public enum ConsumeOutcome { OK, USER_LIMIT, GLOBAL_CAP }

    public record Consume(ConsumeOutcome outcome, int used, int limit, String day) {}

    public record QuotaView(int used, int limit, String resetAt) {}

    /** 선차감. Redis 오류 → {@link HelperUnavailableException}. */
    public Consume consume(Long userId) {
        String day = today();
        try {
            Long r = redis.execute(CONSUME, List.of(userKey(userId, day), globalKey(day)),
                String.valueOf(props.dailyLimit()), String.valueOf(KEY_TTL_SEC),
                String.valueOf(props.globalDailyMessageCap()));
            if (r == null) throw new HelperUnavailableException("redis returned null");
            if (r == -1L) return new Consume(ConsumeOutcome.USER_LIMIT, props.dailyLimit(), props.dailyLimit(), day);
            if (r == -2L) return new Consume(ConsumeOutcome.GLOBAL_CAP, peekQuietly(userId, day), props.dailyLimit(), day);
            return new Consume(ConsumeOutcome.OK, r.intValue(), props.dailyLimit(), day);
        } catch (HelperUnavailableException e) {
            throw e;
        } catch (Exception e) {
            log.error("🧭 [HELPER] Redis 장애 — 도우미 정지(fail-closed) | userId={}", userId, e);
            throw new HelperUnavailableException("redis", e);
        }
    }

    /** 모델 호출 실패 시 환원. {@code day}는 consume이 돌려준 날짜(자정 경계에서 다른 키를 깎지 않게). */
    public void refund(Long userId, String day) {
        try {
            List<String> keys = props.globalDailyMessageCap() > 0
                ? List.of(userKey(userId, day), globalKey(day))
                : List.of(userKey(userId, day));
            redis.execute(REFUND, keys);
        } catch (Exception e) {
            log.error("🧭 [HELPER] 횟수 환원 실패 | userId={} day={}", userId, day, e);
        }
    }

    /** 오늘 사용 횟수. Redis 오류 → {@link HelperUnavailableException}. */
    public QuotaView view(Long userId) {
        String day = today();
        try {
            String v = redis.opsForValue().get(userKey(userId, day));
            int used = v == null ? 0 : Integer.parseInt(v);
            return new QuotaView(Math.min(used, props.dailyLimit()), props.dailyLimit(), resetAt());
        } catch (Exception e) {
            throw new HelperUnavailableException("redis", e);
        }
    }

    /** 유저당 동시 스트림 1개. 잡으면 토큰, 이미 진행 중이면 null. */
    public String tryLock(Long userId) {
        String token = UUID.randomUUID().toString();
        try {
            Boolean ok = redis.opsForValue().setIfAbsent(lockKey(userId), token, Duration.ofSeconds(LOCK_TTL_SEC));
            return Boolean.TRUE.equals(ok) ? token : null;
        } catch (Exception e) {
            throw new HelperUnavailableException("redis", e);
        }
    }

    public void unlock(Long userId, String token) {
        if (token == null) return;
        try {
            redis.execute(UNLOCK, List.of(lockKey(userId)), token);
        } catch (Exception e) {
            log.warn("🧭 [HELPER] 잠금 해제 실패(TTL {}s 후 자동 해제) | userId={}", LOCK_TTL_SEC, userId);
        }
    }

    public QuotaView viewAfter(Consume c) {
        return new QuotaView(c.used(), c.limit(), resetAt());
    }

    private int peekQuietly(Long userId, String day) {
        try {
            String v = redis.opsForValue().get(userKey(userId, day));
            return v == null ? 0 : Integer.parseInt(v);
        } catch (Exception e) {
            return 0;
        }
    }

    public static String today() {
        return LocalDate.now(KST).format(DAY);
    }

    /** 다음 KST 0시 (ISO-8601, +09:00). */
    public static String resetAt() {
        ZonedDateTime next = LocalDate.now(KST).plusDays(1).atStartOfDay(KST);
        return next.toOffsetDateTime().toString();
    }

    static String userKey(Long userId, String day) {
        return "helper:daily:" + userId + ":" + day;
    }

    static String globalKey(String day) {
        return "helper:global:" + day;
    }

    static String lockKey(Long userId) {
        return "helper:lock:" + userId;
    }
}
