package com.spring.aichat.service.llmroute;

import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * [LLM 라우팅 · docs/74 §5] 호출 지점별 최근 24시간 집계 — 메모리만(시간 버킷 24개). <b>재시작하면 0으로 돌아간다</b>(화면에 집계 시작 시각 표시).
 * 열: [0]=호출, [1]=1순위가 응답, [2]=2순위가 응답, [3]=3순위가 응답, [4]=전부 실패.
 */
@Component
public class LlmRouteStats {

    private static final int HOURS = 24;
    private static final int COLS = 5;

    private static final class Buckets {
        final long[] hourId = new long[HOURS];
        final long[][] v = new long[HOURS][COLS];
    }

    private final ConcurrentHashMap<String, Buckets> byPoint = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, String> lastFailure = new ConcurrentHashMap<>();
    private final long startedAt = System.currentTimeMillis();

    /** @param servedRank 응답한 순위(1~3), 전부 실패면 0 */
    public void record(String point, int servedRank) {
        record(point, servedRank, System.currentTimeMillis());
    }

    void record(String point, int servedRank, long nowMs) {
        Buckets b = byPoint.computeIfAbsent(point, k -> new Buckets());
        long hour = nowMs / 3_600_000L;
        int i = (int) (hour % HOURS);
        synchronized (b) {
            if (b.hourId[i] != hour) {
                b.hourId[i] = hour;
                java.util.Arrays.fill(b.v[i], 0);
            }
            b.v[i][0]++;
            b.v[i][servedRank >= 1 && servedRank <= 3 ? servedRank : 4]++;
        }
    }

    /** 순위 실패 1건의 사유(호출 지점별 마지막 것만 — 화면 표시용). */
    public void failure(String point, int rank, String provider, String reason) {
        lastFailure.put(point, rank + "순위 " + provider + ": " + reason + " @" + java.time.LocalDateTime.now().withNano(0));
    }

    public record Row(long calls, long rank1, long rank2, long rank3, long failed, String lastFailure) {}

    public Map<String, Row> snapshot() {
        return snapshot(System.currentTimeMillis());
    }

    Map<String, Row> snapshot(long nowMs) {
        long hour = nowMs / 3_600_000L;
        Map<String, Row> out = new LinkedHashMap<>();
        byPoint.forEach((k, b) -> {
            long[] sum = new long[COLS];
            synchronized (b) {
                for (int i = 0; i < HOURS; i++) {
                    if (hour - b.hourId[i] >= HOURS) continue;
                    for (int c = 0; c < COLS; c++) sum[c] += b.v[i][c];
                }
            }
            out.put(k, new Row(sum[0], sum[1], sum[2], sum[3], sum[4], lastFailure.get(k)));
        });
        return out;
    }

    public long startedAt() {
        return startedAt;
    }
}
