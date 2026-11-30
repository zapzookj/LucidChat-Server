package com.spring.aichat.service.theater;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.spring.aichat.dto.theater.TheaterResponses.BranchSignal;
import com.spring.aichat.dto.theater.TheaterResponses.SceneBatch;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.time.Duration;
import java.util.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * [프롬프트 실험실 3단계 · 결정 5·6] 배치 캐시 본문에 생성 실험실 버전을 하위 호환으로 남긴다 — SceneBatch(API 응답)는 그대로,
 * 필드 없는 옛 본문도 읽힌다. 미리보기용 peek은 지우지 않는다.
 */
class TheaterBatchCacheLabVersionTest {

    @SuppressWarnings("unchecked")
    final ValueOperations<String, String> ops = mock(ValueOperations.class);
    final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    final ObjectMapper mapper = new ObjectMapper();   // FAIL_ON_UNKNOWN_PROPERTIES 기본 true — 필드를 떼고 읽는지까지 본다
    final Map<String, String> store = new HashMap<>();
    TheaterBatchCacheService cache;

    @BeforeEach
    void setUp() {
        when(redis.opsForValue()).thenReturn(ops);
        doAnswer(inv -> store.put(inv.getArgument(0), inv.getArgument(1))).when(ops).set(anyString(), anyString(), any(Duration.class));
        when(ops.get(anyString())).thenAnswer(inv -> store.get((String) inv.getArgument(0)));
        cache = new TheaterBatchCacheService(redis, mapper);
    }

    static SceneBatch batch() {
        Map<Long, Integer> deltas = new LinkedHashMap<>();
        deltas.put(101L, 2);
        return new SceneBatch(3, 1, 2, 101L, "로제타", List.of(), false, new BranchSignal("MINOR", "ctx"), false, deltas);
    }

    @Test
    void labVersionRidesInCacheBody_butSceneBatchUnchanged() throws Exception {
        cache.putBatch(77L, 3, batch(), 5, "lab_4xx");
        ArgumentCaptor<String> json = ArgumentCaptor.forClass(String.class);
        verify(ops).set(anyString(), json.capture(), eq(Duration.ofHours(6)));
        var tree = mapper.readTree(json.getValue());
        assertThat(tree.path("labVersion").asInt()).isEqualTo(5);
        assertThat(tree.path("labFallback").asText()).isEqualTo("lab_4xx");
        assertThat(cache.getBatch(77L, 3)).contains(batch());
        assertThat(cache.getBatchLabVersion(77L, 3)).contains(5);

        cache.putBatch(77L, 4, batch(), 0, null);
        assertThat(mapper.readTree(store.values().stream().filter(s -> !s.contains("lab_4xx")).findFirst().orElseThrow())
            .has("labFallback")).isFalse();
        assertThat(cache.getBatchLabVersion(77L, 4)).contains(0);
    }

    @Test
    void oldPayloadWithoutField_stillDeserializes() throws Exception {
        cache.putBatch(77L, 3, batch());   // 종전 메서드(필드 없음)
        assertThat(mapper.readTree(store.values().iterator().next()).has("labVersion")).isFalse();
        assertThat(cache.getBatch(77L, 3)).contains(batch());
        assertThat(cache.getBatchLabVersion(77L, 3)).isEmpty();
        assertThat(cache.getBatch(77L, 99)).isEmpty();
    }

    @Test
    void peeks_doNotDelete_consumeDoes() {
        store.put("theater:branch:ctx:77:active", "ctx");
        store.put("theater:heroine:hint:77", "101");
        for (int i = 0; i < 3; i++) {   // 몇 번을 peek해도 그대로
            assertThat(cache.peekBranchContext(77L, "active")).contains("ctx");
            assertThat(cache.peekHeroineHint(77L)).contains(101L);
        }
        verify(redis, never()).delete(anyString());
        assertThat(cache.consumeBranchContext(77L, "active")).contains("ctx");   // 같은 키를 실제 배치는 consume
        verify(redis).delete("theater:branch:ctx:77:active");
        assertThat(cache.consumeHeroineHint(77L)).contains(101L);
        verify(redis).delete("theater:heroine:hint:77");
    }
}
