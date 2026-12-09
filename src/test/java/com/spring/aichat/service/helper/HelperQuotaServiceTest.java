package com.spring.aichat.service.helper;

import com.spring.aichat.config.HelperProperties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.script.RedisScript;

import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * docs/69 §5-3 — 카운터는 fail-closed: Redis가 안 되면 "무제한"이 아니라 HELPER_UNAVAILABLE.
 * (Lua 본문은 2026-12-10 로컬 Redis 7에 EVAL로 실측 — docs/70 §2)
 */
class HelperQuotaServiceTest {

    private final HelperProperties props = new HelperProperties(null, null, null, null, null, 20, 0, null, null,
        null, null, null, null, null, null, null, null);

    @Test
    @DisplayName("Redis 장애면 consume은 HelperUnavailableException — 통과시키지 않는다")
    @SuppressWarnings("unchecked")
    void consumeFailClosed() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        when(redis.execute(any(RedisScript.class), anyList(), any(Object[].class)))
            .thenThrow(new RedisConnectionFailureException("down"));
        HelperQuotaService q = new HelperQuotaService(redis, props);
        assertThrows(HelperUnavailableException.class, () -> q.consume(1L));
    }

    @Test
    @DisplayName("Lua가 null을 돌려도 통과시키지 않는다")
    @SuppressWarnings("unchecked")
    void consumeNullFailClosed() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        when(redis.execute(any(RedisScript.class), anyList(), any(Object[].class))).thenReturn(null);
        assertThrows(HelperUnavailableException.class, () -> new HelperQuotaService(redis, props).consume(1L));
    }

    @Test
    @DisplayName("-1은 유저 한도, -2는 전역 상한으로 해석된다")
    @SuppressWarnings("unchecked")
    void outcomes() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        ValueOperations<String, String> ops = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(ops);
        when(redis.execute(any(RedisScript.class), anyList(), any(Object[].class))).thenReturn(-1L, -2L, 7L);
        HelperQuotaService q = new HelperQuotaService(redis, props);
        assertEquals(HelperQuotaService.ConsumeOutcome.USER_LIMIT, q.consume(1L).outcome());
        assertEquals(HelperQuotaService.ConsumeOutcome.GLOBAL_CAP, q.consume(1L).outcome());
        var ok = q.consume(1L);
        assertEquals(HelperQuotaService.ConsumeOutcome.OK, ok.outcome());
        assertEquals(7, ok.used());
    }

    @Test
    @DisplayName("잠금: Redis 장애면 예외(동시 스트림을 무제한 허용하지 않는다), 이미 잡혀 있으면 null")
    @SuppressWarnings("unchecked")
    void lock() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        ValueOperations<String, String> ops = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(ops);
        when(ops.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(false);
        HelperQuotaService q = new HelperQuotaService(redis, props);
        assertNull(q.tryLock(1L));
        when(ops.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenThrow(new RedisConnectionFailureException("down"));
        assertThrows(HelperUnavailableException.class, () -> q.tryLock(1L));
    }

    @Test
    @DisplayName("환원 실패는 삼킨다(응답이 우선) — 예외를 밖으로 던지지 않는다")
    @SuppressWarnings("unchecked")
    void refundSwallows() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        when(redis.execute(any(RedisScript.class), anyList(), any(Object[].class))).thenThrow(new RedisConnectionFailureException("down"));
        assertDoesNotThrow(() -> new HelperQuotaService(redis, props).refund(1L, "20261210"));
        assertEquals(List.of("helper:daily:1:20261210"), List.of(HelperQuotaService.userKey(1L, "20261210")));
    }
}
