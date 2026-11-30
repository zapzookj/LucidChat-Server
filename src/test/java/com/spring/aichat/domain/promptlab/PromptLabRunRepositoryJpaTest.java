package com.spring.aichat.domain.promptlab;

import com.spring.aichat.service.promptlab.PromptLabMetrics;
import com.spring.aichat.service.promptlab.PromptLabRunRecorder;
import com.spring.aichat.service.promptlab.PromptLabRunRecorder.RunRow;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.domain.EntityScan;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * [프롬프트 실험실 1c] 실행 기록 쿼리 실DB(H2) 확인 — 기록기의 JDBC 배치 insert 컬럼이 엔티티 스키마와 맞는지, 14일 삭제, 칸 집계
 * (요일·시 추출 포함 HQL), 첫 N턴 순서. 운영은 Postgres(V43) — 같은 HQL을 Hibernate가 방언별로 번역한다.
 */
@DataJpaTest(showSql = false, properties = {"spring.flyway.enabled=false", "spring.jpa.hibernate.ddl-auto=create-drop",
    "spring.jpa.properties.hibernate.dialect=org.hibernate.dialect.H2Dialect"})
@ContextConfiguration(classes = PromptLabRunRepositoryJpaTest.Config.class)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class PromptLabRunRepositoryJpaTest {

    @Configuration
    @EntityScan(basePackageClasses = PromptLabRun.class)
    @EnableJpaRepositories(basePackageClasses = PromptLabRunRepository.class)
    static class Config {}

    @Autowired PromptLabRunRepository runs;
    @Autowired JdbcTemplate jdbc;

    static RunRow live(LocalDateTime at, String slot, int version, boolean ok, boolean fb, String reason, String err,
                       Long latency, Integer in, Integer cached) {
        return new RunRow(at, "FREE", slot, version, "LIVE", "openrouter", "google/gemini-3-flash-preview", null, fb, reason,
            in, 10, cached, latency, "stop", ok, err, null);
    }

    @Test
    void batchInsert_retention_aggregate_firstRuns() {
        PromptLabRunRecorder recorder = new PromptLabRunRecorder(jdbc, runs, 100, false);
        LocalDateTime base = LocalDateTime.of(2026, 11, 30, 14, 5);   // 월요일 14시
        recorder.enqueue(live(base.minusDays(20), "NORMAL", 3, true, false, null, null, 100L, 1000, 100));   // 14일 넘음
        recorder.enqueue(live(base, "NORMAL", 3, true, false, null, null, 1000L, 1000, 400));
        recorder.enqueue(live(base.plusMinutes(1), "NORMAL", 3, true, true, "claude:refusal", null, 3000L, 1000, 0));
        recorder.enqueue(live(base.plusMinutes(2), "NORMAL", 3, false, false, null, "parse", 2000L, 1000, 600));
        recorder.enqueue(live(base.plusHours(1), "NORMAL", 3, true, false, null, null, null, null, null));
        recorder.enqueue(live(base, "BOOST", 3, true, false, null, null, 500L, 2000, 0));
        recorder.enqueue(live(base, "NORMAL", 2, true, false, null, null, 500L, 1000, 0));   // 다른 버전
        recorder.enqueue(new RunRow(base, "FREE", "NORMAL", null, "TEST", "claude", "claude-sonnet-5-5", null, false, null,
            1, 1, 0, 1L, "end_turn", true, null, "{\"purpose\":\"admin_test\"}"));         // 시험 호출 — 집계 제외
        assertThat(recorder.flush()).isEqualTo(8);
        assertThat(runs.count()).isEqualTo(8);
        PromptLabRun test = runs.findAll().stream().filter(r -> "TEST".equals(r.getKind())).findFirst().orElseThrow();
        assertThat(test.getRequestBody()).contains("admin_test");
        assertThat(test.getVersionNo()).isNull();

        // 14일 보존: 기준 시각 14일 전 이전만 지운다
        assertThat(runs.deleteOlderThan(base.minusDays(14))).isEqualTo(1);
        assertThat(runs.count()).isEqualTo(7);

        List<Object[]> raw = runs.aggregate("FREE", 3, base.minusDays(1), base.plusDays(1));
        List<PromptLabMetrics.AggRow> rows = raw.stream().map(PromptLabMetrics.AggRow::of).toList();
        Map<String, PromptLabMetrics.SlotMetrics> m = PromptLabMetrics.summarize(rows, null);
        PromptLabMetrics.SlotMetrics n = m.get("NORMAL");
        assertThat(n.turns()).isEqualTo(4);
        assertThat(n.failures()).isEqualTo(1);
        assertThat(n.parseFailures()).isEqualTo(1);
        assertThat(n.fallbackReasons()).containsEntry("claude:refusal", 1L);
        assertThat(n.avgLatencyMs()).isEqualTo(2000.0);            // 지연 null 행은 평균에서 빠진다
        assertThat(n.cachedTokenRatio()).isEqualTo(1000.0 / 3000.0); // 입력 null 행은 비율에서 빠진다
        assertThat(m.get("BOOST").turns()).isEqualTo(1);
        // 요일·시 버킷: NORMAL은 14시·15시 두 칸, 같은 요일
        var buckets = PromptLabMetrics.buckets(rows).get("NORMAL");
        assertThat(buckets).hasSize(2);
        assertThat(rows.stream().filter(r -> r.slot().equals("NORMAL")).map(PromptLabMetrics.AggRow::dow).distinct()).hasSize(1);

        List<PromptLabRun> first = runs.firstRuns("FREE", 3, "NORMAL", base, PageRequest.of(0, 2));
        assertThat(first).hasSize(2);
        assertThat(first.get(0).getCreatedAt()).isEqualTo(base);
        assertThat(first.get(1).getFallbackReason()).isEqualTo("claude:refusal");

        // [1단계 수리 · 리뷰 하-8] 시험 호출 본문 72시간 — 본문만 지우고 행은 남긴다(라이브 행은 원래 본문 없음)
        recorder.enqueue(new RunRow(base.minusHours(80), "FREE", "NORMAL", null, "TEST", "openrouter", "m", null, false, null,
            1, 1, 0, 1L, "stop", true, null, "{\"old\":\"대화 원문\"}"));
        recorder.flush();
        long before = runs.count();
        assertThat(runs.clearTestBodiesOlderThan(base.minusHours(72))).isEqualTo(1);
        assertThat(runs.count()).isEqualTo(before);
        assertThat(runs.findAll().stream().filter(r -> "TEST".equals(r.getKind())).map(PromptLabRun::getRequestBody))
            .containsExactlyInAnyOrder(null, "{\"purpose\":\"admin_test\"}");
        assertThat(runs.clearTestBodiesOlderThan(base.minusHours(72))).isZero();   // 이미 지운 행은 다시 세지 않는다
    }
}
