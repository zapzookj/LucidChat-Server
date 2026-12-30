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
import com.spring.aichat.dto.openai.OpenAiMessage;
import com.spring.aichat.external.GoogleAiClient;
import com.spring.aichat.service.llmroute.GoogleFirst;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * [docs/76] 이야기 전용 LLM 클라이언트 — 1순위 Google 직결, 다음이 Claude(docs/74 §8). 채팅·도우미와 쿨다운을 공유하지 않는다(여기서 실패해도 본편 턴의 경로가 꺼지지 않게).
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

    /** Google이 받는 출력 한도(사고 포함). 설계도의 9만 6천은 여기서 잘린다. */
    private static final int GOOGLE_MAX_OUTPUT = 65_536;
    /** 사고도 한도를 같이 쓴다 — 짧은 호출이 사고만 하다 잘리지 않게 더해 준다. */
    private static final int THINKING_ROOM = 4096;
    /** 장면은 화면이 기다린다(SSE 130초) — 이만큼 지났으면 다시 부르지 않고 다음 경로로. */
    private static final long SCENE_RETRY_MS = 15_000;
    /** 내용 때문에 막힌 것 — 다시 해도 같다. 그 밖의 중단(OTHER·RECITATION…)은 잘림으로 본다. */
    private static final java.util.Set<String> REFUSALS = java.util.Set.of("SAFETY", "PROHIBITED_CONTENT", "BLOCKLIST", "SPII");
    /** 글을 내보내다 끊긴 뒤, 다시 부를 때 다른 공급자부터 시작하는 시간. */
    private static final long GOOGLE_REST_MS = 60_000;

    private final AnthropicClient quick;
    private final AnthropicClient longRun;
    private final ObjectMapper om;
    private final GoogleFirst googleFirst;
    private final String planModel;
    private volatile long googleRestUntil;

    public NovelLlmClient(ClaudeConsoleProperties claude, NovelProperties props, ObjectMapper om, GoogleFirst googleFirst) {
        this.om = om;
        this.googleFirst = googleFirst;
        this.planModel = props.planModel();
        this.quick = claude.enabled() ? client(claude, Duration.ofSeconds(100)) : null;
        this.longRun = claude.enabled() ? client(claude, Duration.ofMinutes(18)) : null;
        log.info("📖 [NOVEL] enabled={} key={} | plan={} scene={} judge={}", props.enabled(), claude.enabled(),
            props.planModel(), props.sceneModel(), props.judgeModel());
    }

    private static AnthropicClient client(ClaudeConsoleProperties claude, Duration timeout) {
        return AnthropicOkHttpClient.builder().apiKey(claude.apiKey().trim()).maxRetries(2).timeout(timeout).build();
    }

    public boolean available() { return quick != null || googleFirst.heavy() && googleFirst.chat(); }

    /**
     * [docs/74 §8] Google 직결 → Claude. 짜기 모델(planModel)을 쓰는 호출은 무거운 작업(Neon), 나머지는 채팅(Helium).
     * 글이 이미 나간 뒤에 끊기면 이 호출 안에서는 공급자를 바꾸지 않는다 — 앞부분을 받아 간 쪽(장 저장·장면 화면)에 다른 글이 섞인다.
     * 부르는 쪽이 다시 시도하면 그때는 Claude부터 부른다.
     */
    private void routed(String purpose, String model, String effort, int maxTokens, boolean longCall, Map<String, Object> schema,
                        List<String> system, List<Turn> turns, Runnable restart, boolean resumable, Consumer<String> onDelta, Consumer<Consumer<String>> viaClaude) {
        boolean heavy = model.equals(planModel);
        if (!(heavy ? googleFirst.heavy() : googleFirst.chat())) {
            viaClaude.accept(onDelta);
            return;
        }
        boolean[] sent = new boolean[1];
        Consumer<String> out = d -> {
            sent[0] = true;
            onDelta.accept(d);
        };
        Runnable claude = () -> viaClaude.accept(out), google = () -> google(purpose, heavy, effort, maxTokens, longCall, schema, system, turns, out, sent);
        boolean rest = System.currentTimeMillis() < googleRestUntil && quick != null;
        Runnable first = rest ? claude : google, second = rest ? google : claude;
        try {
            first.run();
        } catch (NovelLlmException e) {
            if (second == claude && quick == null || sent[0] && !resumable || !List.of("DOWN", "REFUSED", "CUT").contains(e.code())) throw e;
            log.warn("📖 [NOVEL] {} 1순위 실패({}) — 다음 경로로", purpose, e.getMessage());
            restart.run();
            sent[0] = false;
            try {
                second.run();
            } catch (NovelLlmException again) {
                again.addSuppressed(e);
                throw "DOWN".equals(again.code()) ? e : again;   // 뒤 경로가 닿지도 않았으면 앞 경로의 까닭이 진짜 까닭이다
            }
        }
    }

    private void google(String purpose, boolean heavy, String effort, int maxTokens, boolean longCall, Map<String, Object> schema,
                        List<String> system, List<Turn> turns, Consumer<String> onDelta, boolean[] sent) {
        var p = googleFirst.props();
        String model = heavy ? p.heavyModel() : p.chatModel();
        var call = new GoogleAiClient.TextCall(model, effort, Math.min(maxTokens + THINKING_ROOM, GOOGLE_MAX_OUTPUT), schema,
            longCall ? 600_000 : 25_000, longCall ? 90_000 : 30_000, longCall ? 1_080_000 : 100_000);
        List<OpenAiMessage> messages = turns.stream().map(t -> t.me() ? OpenAiMessage.user(t.text()) : OpenAiMessage.assistant(t.text())).toList();
        long began = System.currentTimeMillis();
        for (int left = 2; ; left--) {
            long start = System.currentTimeMillis();
            long[] first = new long[1];
            try {
                var c = googleFirst.client().streamText(call, system, messages, d -> {
                    if (first[0] == 0) first[0] = System.currentTimeMillis() - start;
                    onDelta.accept(d);
                });
                log.info("📖 [NOVEL] {} | {} | 첫 글자 {}ms · 전체 {}ms | in={} cached={} out={}(사고 {})", purpose, c.responseModel(),
                    first[0], c.latencyMs(), c.inputTokens(), c.cachedTokens(), c.outputTokens(), c.thoughtTokens());
                return;
            } catch (GoogleAiClient.GoogleApiException e) {
                log.warn("📖 [NOVEL] {} 실패 | {} | {}ms | {} {}", purpose, model, System.currentTimeMillis() - start, e.kind(), e.getMessage());
                boolean busy = List.of(GoogleAiClient.FAIL_RATE, GoogleAiClient.FAIL_5XX, GoogleAiClient.FAIL_NETWORK).contains(e.kind());
                if (busy && left > 0 && !sent[0] && (longCall || System.currentTimeMillis() - began < SCENE_RETRY_MS) && pause((3 - left) * 2000L)) continue;
                if (sent[0]) googleRestUntil = System.currentTimeMillis() + GOOGLE_REST_MS;
                boolean blocked = e.kind().startsWith(GoogleAiClient.FAIL_BLOCKED);
                throw new NovelLlmException(blocked && REFUSALS.contains(e.kind().substring(e.kind().indexOf(':') + 1)) ? "REFUSED"
                    : blocked || GoogleAiClient.FAIL_MAX_TOKENS.equals(e.kind()) ? "CUT" : "DOWN", purpose + " 실패(google " + e.kind() + ")", e);
            } catch (NovelLlmException e) {
                throw e;
            } catch (RuntimeException e) {   // 받는 쪽에서 난 오류 — 전과 같이 감싼다
                googleRestUntil = System.currentTimeMillis() + GOOGLE_REST_MS;
                throw new NovelLlmException("DOWN", purpose + " 호출 실패", e);
            }
        }
    }

    private static boolean pause(long ms) {
        try {
            Thread.sleep(ms);
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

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
        Consumer<String> take = d -> {
            all.append(d);
            if (onText != null) onText.accept(all);
        };
        routed(purpose, model, effort, maxTokens, true, schema, List.of(system), List.of(new Turn(true, user)),
            () -> all.setLength(0), onText == null, take, out -> run(purpose, longRun, model, b, out));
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
        routed("장면", model, effort, maxTokens, false, null, system, turns, () -> { }, false, onDelta,
            out -> run("장면", quick, model, b, out));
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
