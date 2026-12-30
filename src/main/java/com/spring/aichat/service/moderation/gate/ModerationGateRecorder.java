package com.spring.aichat.service.moderation.gate;

import com.spring.aichat.config.ModerationGateProperties;
import com.spring.aichat.domain.chat.ChatLogDocument;
import com.spring.aichat.domain.enums.ChatRole;
import com.spring.aichat.service.moderation.gate.ModerationDecisionClient.Decision;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * 채팅 모더레이션 게이트 — 기록 상태(docs/78). 저장이 끝난 턴의 유저 글과 모델 답을 뒤에서 검사하고 점수만 남긴다.
 *
 * <ul>
 *   <li><b>대화를 막거나 늦추지 않는다.</b> 전용 스레드에서 돌고, 큐가 차면 버리고, 어떤 실패도 밖으로 나가지 않는다.</li>
 *   <li>시크릿으로 만든 턴은 검사하지 않는다(글을 외부로 보내지도 않는다). 방의 현재 값이 아니라 <b>그 턴이 실제로 쓴 값</b>으로
 *       판단하고, 지난 대화는 함께 보내지 않는다 — 시크릿을 끈 직후 앞 장면이 새어 나가지 않게.</li>
 *   <li>대화 본문은 DB에도 로그에도 남기지 않는다 — 대화 번호와 점수뿐이다.</li>
 * </ul>
 */
@Slf4j
@Component
public class ModerationGateRecorder {

    static final int MAX_TEXT = 6_000;
    static final int MAX_PREVIOUS = 500;
    private static final int THREADS = 2;
    private static final int QUEUE = 200;

    static final String ROOM_SQL =
        "SELECT chat_mode, sim_parent_room_id IS NOT NULL AS simulation FROM chat_rooms WHERE room_id = ?";
    static final String INSERT_SQL = "INSERT INTO moderation_gate_checks (created_at, room_id, chat_log_id, chat_mode, "
        + "simulation, kind, explicit, minor, childlike, would_block, threshold, model, text_chars, input_tokens, "
        + "latency_ms, error_kind) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)";

    record Room(String chatMode, boolean simulation) {}

    /** 답을 만든 턴. userText는 유저가 이 턴에 쓴 글(지켜보기·시간 넘기기·오프닝은 null). */
    public record Turn(boolean secret, String userLogId, String userText) {
        public static Turn withoutUserText(boolean secret) {
            return new Turn(secret, null, null);
        }
    }

    private final ModerationGateProperties props;
    private final ModerationDecisionClient client;
    private final JdbcTemplate jdbc;
    private final Executor executor;

    @Autowired
    public ModerationGateRecorder(ModerationGateProperties props, ModerationDecisionClient client,
                                  JdbcTemplate jdbc) {
        this(props, client, jdbc, newExecutor());
    }

    ModerationGateRecorder(ModerationGateProperties props, ModerationDecisionClient client,
                                  JdbcTemplate jdbc, Executor executor) {
        this.props = props;
        this.client = client;
        this.jdbc = jdbc;
        this.executor = executor;
    }

    private static ExecutorService newExecutor() {
        ThreadPoolExecutor pool = new ThreadPoolExecutor(THREADS, THREADS, 30, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(QUEUE), r -> {
                Thread t = new Thread(r, "moderation-gate");
                t.setDaemon(true);
                return t;
            });
        pool.allowCoreThreadTimeOut(true);
        return pool;
    }

    /** 모델 답이 저장된 직후 부른다. 바로 돌아오며 예외를 던지지 않는다. */
    public void observe(ChatLogDocument saved, Turn turn) {
        try {
            if (props.mode() != ModerationGateProperties.Mode.RECORD) return;
            if (turn == null || turn.secret()) return;
            if (saved == null || saved.getId() == null || saved.getRoomId() == null || saved.getRole() != ChatRole.ASSISTANT) return;
            executor.execute(() -> checkQuietly(saved, turn));
        } catch (RejectedExecutionException e) {
            log.warn("[MOD-GATE] 대기열이 가득 차 검사를 건너뜀 | roomId={} | logId={}", saved.getRoomId(), saved.getId());
        } catch (Throwable t) {
            log.warn("[MOD-GATE] 검사를 시작하지 못함: {}", t.toString());
        }
    }

    private void checkQuietly(ChatLogDocument answer, Turn turn) {
        try {
            check(answer, turn);
        } catch (Throwable t) {
            log.warn("[MOD-GATE] 기록 실패 | roomId={} | logId={} | {}", answer.getRoomId(), answer.getId(), t.toString());
        }
    }

    private void check(ChatLogDocument answer, Turn turn) {
        List<Room> rooms = jdbc.query(ROOM_SQL,
            (rs, i) -> new Room(rs.getString("chat_mode"), rs.getBoolean("simulation")), answer.getRoomId());
        if (rooms.isEmpty()) return;
        Long roomId = answer.getRoomId();
        checkOne(rooms.get(0), roomId, turn.userLogId(), "INPUT", null, turn.userText());
        checkOne(rooms.get(0), roomId, answer.getId(), "OUTPUT", turn.userText(), withInnerThought(answer));
    }

    private void checkOne(Room room, Long roomId, String logId, String kind, String previous, String text) {
        if (text == null || text.isBlank()) return;
        Decision d = client.decide(tail(previous), shorten(text));
        boolean wouldBlock = d.ok() && d.explicit() >= props.explicitThreshold();
        if (wouldBlock) {
            log.info("[MOD-GATE] 막았을 글 | kind={} | roomId={} | logId={} | explicit={}", kind, roomId, logId, d.explicit());
        } else if (!d.ok()) {
            log.warn("[MOD-GATE] 검사 실패 | kind={} | roomId={} | {} | {}ms", kind, roomId, d.errorKind(), d.latencyMs());
        }
        jdbc.update(INSERT_SQL, Timestamp.valueOf(LocalDateTime.now()), roomId, logId, room.chatMode(),
            room.simulation(), kind, d.explicit(), d.minor(), d.childlike(), wouldBlock, props.explicitThreshold(),
            d.model() == null ? props.model() : d.model(), text.length(), d.inputTokens(), d.latencyMs(), d.errorKind());
    }

    private static String withInnerThought(ChatLogDocument answer) {
        String text = answer.getCleanContent() == null ? "" : answer.getCleanContent();
        return answer.hasInnerThought() ? text + "\n[속마음] " + answer.getInnerThought() : text;
    }

    /** 너무 길면 가운데를 뺀다 — 끝에 붙인 속마음과 마지막 장면을 잃지 않게. */
    private static String shorten(String s) {
        int half = MAX_TEXT / 2;
        return s.length() <= MAX_TEXT ? s : s.substring(0, half) + "\n…\n" + s.substring(s.length() - half);
    }

    private static String tail(String s) {
        return s == null || s.length() <= MAX_PREVIOUS ? s : s.substring(s.length() - MAX_PREVIOUS);
    }

    @PreDestroy
    void shutdown() {
        if (executor instanceof ExecutorService pool) pool.shutdown();
    }
}
