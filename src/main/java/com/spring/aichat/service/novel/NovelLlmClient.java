package com.spring.aichat.service.novel;

import com.anthropic.client.AnthropicClient;
import com.anthropic.client.okhttp.AnthropicOkHttpClient;
import com.anthropic.core.JsonValue;
import com.anthropic.core.http.StreamResponse;
import com.anthropic.models.messages.CacheControlEphemeral;
import com.anthropic.models.messages.JsonOutputFormat;
import com.anthropic.models.messages.MessageCreateParams;
import com.anthropic.models.messages.OutputConfig;
import com.anthropic.models.messages.RawMessageStreamEvent;
import com.anthropic.models.messages.TextBlockParam;
import com.anthropic.models.messages.ThinkingConfigAdaptive;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.spring.aichat.config.ClaudeConsoleProperties;
import com.spring.aichat.config.NovelProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * [docs/76] 이야기 전용 Claude 클라이언트. 채팅·도우미와 쿨다운을 공유하지 않는다(여기서 실패해도 본편 턴의 경로가 꺼지지 않게).
 *
 * <p>모든 호출은 스트리밍이다 — 이야기 짜기는 출력이 길어 비스트리밍이면 끊긴다.
 * JSON은 강제 도구가 아니라 <b>구조화 출력</b>으로 받는다(5.5 이후 모델은 강제 도구 선택을 400으로 거절한다).
 */
@Slf4j
@Component
public class NovelLlmClient {

    /** @param code DOWN(연결·과부하·키 없음) | REFUSED(거절) | CUT(잘림·형식 실패) */
    public static class NovelLlmException extends RuntimeException {
        private final String code;

        public NovelLlmException(String code, String message, Throwable cause) {
            super(message, cause);
            this.code = code;
        }

        public String code() { return code; }
    }

    public record Turn(boolean me, String text) {}

    private final AnthropicClient quick;
    private final AnthropicClient longRun;
    private final ObjectMapper om;

    public NovelLlmClient(ClaudeConsoleProperties claude, NovelProperties props, ObjectMapper om) {
        this.om = om;
        this.quick = claude.enabled() ? client(claude, Duration.ofSeconds(100)) : null;
        this.longRun = claude.enabled() ? client(claude, Duration.ofMinutes(12)) : null;
        log.info("📖 [NOVEL] enabled={} key={} | plan={} scene={} judge={}", props.enabled(), claude.enabled(),
            props.planModel(), props.sceneModel(), props.judgeModel());
    }

    private static AnthropicClient client(ClaudeConsoleProperties claude, Duration timeout) {
        return AnthropicOkHttpClient.builder().apiKey(claude.apiKey().trim()).maxRetries(2).timeout(timeout).build();
    }

    public boolean available() { return quick != null; }

    /** 구조화 출력 한 번. onText는 지금까지 받은 글 전체를 받는다(진행 표시용). */
    public <T> T json(String purpose, String model, String effort, int maxTokens, String system, String user,
                      Map<String, Object> schema, Class<T> type, Consumer<CharSequence> onText) {
        JsonOutputFormat.Schema.Builder sb = JsonOutputFormat.Schema.builder();
        schema.forEach((k, v) -> sb.putAdditionalProperty(k, JsonValue.from(v)));
        MessageCreateParams.Builder b = MessageCreateParams.builder()
            .model(model).maxTokens(maxTokens).system(system).addUserMessage(user)
            .thinking(ThinkingConfigAdaptive.builder().build())
            .outputConfig(OutputConfig.builder().effort(OutputConfig.Effort.of(effort))
                .format(JsonOutputFormat.builder().schema(sb.build()).build()).build());
        StringBuilder all = new StringBuilder();
        run(purpose, longRun, model, b, d -> {
            all.append(d);
            if (onText != null) onText.accept(all);
        });
        try {
            return om.readValue(all.toString(), type);
        } catch (Exception e) {
            throw new NovelLlmException("CUT", purpose + ": JSON을 읽지 못했습니다", e);
        }
    }

    /** 장면 턴. system의 첫 덩이까지 캐시한다(세계·인물·규칙은 한 이야기 안에서 바뀌지 않는다). */
    public void scene(String model, String effort, int maxTokens, List<String> system, List<Turn> turns, Consumer<String> onDelta) {
        List<TextBlockParam> blocks = new ArrayList<>();
        for (int i = 0; i < system.size(); i++) {
            TextBlockParam.Builder t = TextBlockParam.builder().text(system.get(i));
            if (i < 2) t.cacheControl(CacheControlEphemeral.builder().build());
            blocks.add(t.build());
        }
        MessageCreateParams.Builder b = MessageCreateParams.builder()
            .model(model).maxTokens(maxTokens).systemOfTextBlockParams(blocks)
            .thinking(ThinkingConfigAdaptive.builder().build())
            .outputConfig(OutputConfig.builder().effort(OutputConfig.Effort.of(effort)).build());
        for (Turn t : turns) {
            if (t.me()) b.addUserMessage(t.text());
            else b.addAssistantMessage(t.text());
        }
        run("장면", quick, model, b, onDelta);
    }

    private void run(String purpose, AnthropicClient client, String model, MessageCreateParams.Builder b, Consumer<String> onDelta) {
        if (client == null) throw new NovelLlmException("DOWN", "CLAUDE_API_KEY 미설정", null);
        if (!model.contains("haiku")) {
            // 안전 분류기가 거절하면 서버가 다른 모델로 이어 쓴다(베타). Haiku에는 서버측 대체가 없다.
            b.putAdditionalHeader("anthropic-beta", "server-side-fallback-2026-07-01");
            b.putAdditionalBodyProperty("fallbacks", JsonValue.from("default"));
        }
        long start = System.currentTimeMillis(), first = 0;
        String stop = "";
        long in = 0, cached = 0, out = 0;
        try (StreamResponse<RawMessageStreamEvent> stream = client.messages().createStreaming(b.build())) {
            Iterator<RawMessageStreamEvent> it = stream.stream().iterator();
            while (it.hasNext()) {
                RawMessageStreamEvent e = it.next();
                if (e.messageStart().isPresent()) {
                    var u = e.messageStart().get().message().usage();
                    in = u.inputTokens();
                    cached = u.cacheReadInputTokens().orElse(0L);
                }
                var text = e.contentBlockDelta().flatMap(d -> d.delta().text());
                if (text.isPresent()) {
                    if (first == 0) first = System.currentTimeMillis() - start;
                    onDelta.accept(text.get().text());
                }
                if (e.messageDelta().isPresent()) {
                    var d = e.messageDelta().get();
                    out = d.usage().outputTokens();
                    stop = d.delta().stopReason().map(Object::toString).orElse(stop);
                }
            }
        } catch (NovelLlmException e) {
            throw e;
        } catch (RuntimeException e) {
            log.warn("📖 [NOVEL] {} 실패 | {} | {}ms | {}", purpose, model, System.currentTimeMillis() - start, e.toString());
            throw new NovelLlmException("DOWN", purpose + " 호출 실패", e);
        }
        log.info("📖 [NOVEL] {} | {} | 첫 글자 {}ms · 전체 {}ms | in={} cached={} out={} stop={}", purpose, model, first,
            System.currentTimeMillis() - start, in, cached, out, stop);
        if (stop.contains("refusal")) throw new NovelLlmException("REFUSED", purpose + " 거절", null);
        if (!stop.contains("end_turn") && !stop.contains("stop_sequence")) {
            throw new NovelLlmException("CUT", purpose + " 중단: " + stop, null);
        }
    }
}
