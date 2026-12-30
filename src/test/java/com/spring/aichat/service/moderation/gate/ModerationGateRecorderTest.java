package com.spring.aichat.service.moderation.gate;

import com.spring.aichat.config.ModerationGateProperties;
import com.spring.aichat.config.ModerationGateProperties.Mode;
import com.spring.aichat.domain.chat.ChatLogDocument;
import com.spring.aichat.domain.chat.ChatRoom;
import com.spring.aichat.domain.enums.ChatRole;
import com.spring.aichat.service.moderation.gate.ModerationDecisionClient.Decision;
import com.spring.aichat.service.moderation.gate.ModerationGateRecorder.Turn;
import jakarta.persistence.Column;
import jakarta.persistence.Table;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** SQL은 가짜로 두지 않는다 — 실제 마이그레이션 파일로 만든 표와 엔티티의 컬럼 이름으로 돌린다. */
class ModerationGateRecorderTest {

    private final ModerationDecisionClient client = mock(ModerationDecisionClient.class);
    private final DriverManagerDataSource db =
        new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1");
    private final JdbcTemplate jdbc = new JdbcTemplate(db);
    private final ChatLogDocument answer = answer("모델 답", "속마음 글");

    @BeforeEach
    void setUp() throws Exception {
        String rooms = ChatRoom.class.getAnnotation(Table.class).name();
        String id = column("id"), mode = column("chatMode"), sim = column("simParentRoomId");
        jdbc.execute("CREATE TABLE " + rooms + " (" + id + " BIGINT PRIMARY KEY, " + mode + " VARCHAR(20), " + sim + " BIGINT)");
        jdbc.update("INSERT INTO " + rooms + " VALUES (7, 'STORY', NULL), (8, 'STORY', 7)");
        new ResourceDatabasePopulator(new ClassPathResource("db/migration/V49__moderation_gate_checks.sql")).execute(db);
        when(client.decide(any(), any())).thenReturn(score(0.1));
    }

    @Test
    void 유저_글과_모델_답을_각각_검사해_점수만_남긴다() {
        when(client.decide("유저 글", "모델 답\n[속마음] 속마음 글")).thenReturn(score(0.4));

        recorder(Mode.RECORD, Runnable::run).observe(answer, new Turn(false, "u1", "유저 글"));

        List<Map<String, Object>> rows = rows();
        assertThat(rows).hasSize(2);
        assertThat(rows.get(0)).containsEntry("KIND", "INPUT").containsEntry("CHAT_LOG_ID", "u1")
            .containsEntry("EXPLICIT", 0.1).containsEntry("WOULD_BLOCK", false).containsEntry("CHAT_MODE", "STORY");
        assertThat(rows.get(1)).containsEntry("KIND", "OUTPUT").containsEntry("CHAT_LOG_ID", "a1")
            .containsEntry("EXPLICIT", 0.4).containsEntry("WOULD_BLOCK", true).containsEntry("SIMULATION", false);
        assertThat(rows.toString()).doesNotContain("유저 글", "모델 답", "속마음");
        verify(client).decide(isNull(), eq("유저 글"));   // 지난 대화는 보내지 않는다
    }

    @Test
    void 시크릿으로_만든_턴은_외부로_보내지_않는다() {
        recorder(Mode.RECORD, Runnable::run).observe(answer, new Turn(true, "u1", "유저 글"));
        recorder(Mode.RECORD, Runnable::run).observe(answer, Turn.withoutUserText(true));
        verifyNoInteractions(client);
        assertThat(rows()).isEmpty();
    }

    @Test
    void 꺼져_있으면_아무것도_하지_않는다() {
        recorder(Mode.OFF, Runnable::run).observe(answer, new Turn(false, "u1", "유저 글"));
        verifyNoInteractions(client);
        assertThat(rows()).isEmpty();
    }

    @Test
    void 유저_글이_없는_턴은_모델_답만_검사한다() {
        recorder(Mode.RECORD, Runnable::run).observe(answer, Turn.withoutUserText(false));
        assertThat(rows()).hasSize(1).first().extracting("KIND").isEqualTo("OUTPUT");
    }

    @Test
    void 검사_실패도_기록하고_막았을_글로_세지_않는다() {
        when(client.decide(any(), any())).thenReturn(Decision.failed("timeout", 5000));
        recorder(Mode.RECORD, Runnable::run).observe(answer, Turn.withoutUserText(false));
        assertThat(rows().get(0)).containsEntry("ERROR_KIND", "timeout").containsEntry("WOULD_BLOCK", false).containsEntry("EXPLICIT", null);
    }

    @Test
    void 긴_글은_가운데를_빼고_속마음까지_보낸다() {
        recorder(Mode.RECORD, Runnable::run).observe(answer("가".repeat(9000), "끝마음"), Turn.withoutUserText(false));
        verify(client).decide(isNull(), contains("끝마음"));
        assertThat((Integer) rows().get(0).get("TEXT_CHARS")).isGreaterThan(9000);
    }

    @Test
    void 저장소_장애나_꽉_찬_대기열은_대화로_번지지_않는다() {
        Turn turn = Turn.withoutUserText(false);
        assertThatCode(() -> recorder(Mode.RECORD, r -> { throw new RejectedExecutionException(); }).observe(answer, turn)).doesNotThrowAnyException();
        assertThatCode(() -> recorder(Mode.RECORD, Runnable::run).observe(null, turn)).doesNotThrowAnyException();
        assertThatCode(() -> recorder(Mode.RECORD, Runnable::run).observe(answer, null)).doesNotThrowAnyException();
        verify(client, never()).decide(any(), any());
        jdbc.execute("DROP TABLE moderation_gate_checks");
        assertThatCode(() -> recorder(Mode.RECORD, Runnable::run).observe(answer, turn)).doesNotThrowAnyException();
    }

    private ModerationGateRecorder recorder(Mode mode, Executor executor) {
        return new ModerationGateRecorder(new ModerationGateProperties(mode, "typesafe/jev-1.13", 0.4, 5000), client, jdbc, executor);
    }

    private List<Map<String, Object>> rows() {
        return jdbc.queryForList("SELECT * FROM moderation_gate_checks ORDER BY id");
    }

    private static String column(String field) throws Exception {
        return ChatRoom.class.getDeclaredField(field).getAnnotation(Column.class).name();
    }

    private static Decision score(double explicit) {
        return new Decision(explicit, 0.02, 0.03, "typesafe/jev-1.13", 700, 180, null);
    }

    private static ChatLogDocument answer(String text, String inner) {
        return ChatLogDocument.builder().id("a1").roomId(7L).role(ChatRole.ASSISTANT).cleanContent(text).innerThought(inner).build();
    }
}
