package com.spring.aichat.service.helper;

import com.anthropic.client.AnthropicClient;
import com.anthropic.client.okhttp.AnthropicOkHttpClient;
import com.anthropic.models.messages.Message;
import com.anthropic.models.messages.MessageCreateParams;
import com.spring.aichat.config.ClaudeConsoleProperties;
import com.spring.aichat.config.HelperProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * 도우미 전용 Anthropic 클라이언트 — 채팅 경로({@code ClaudeChatStreamClient})와 <b>쿨다운·서킷을 공유하지 않는다</b>
 * (도우미 실패가 일반 채팅의 Claude 경로를 끄면 안 된다). 키는 같은 {@code CLAUDE_API_KEY}.
 *
 * <p>스트리밍이 아니라 라운드당 1회 비스트리밍 호출이다 — 출력 후처리(정책 약속 문장 교체·출력 필터)가 문장 전체를 본 뒤에
 * 화면에 내보내야 하기 때문이다(스트리밍하면 이미 나간 문장을 지울 수 없다). Haiku 5.5 응답이 짧아 체감 차이가 작다.
 * 두 경로가 모두 실패하면 호출부가 HELPER_UNAVAILABLE + 횟수 환원으로 처리한다.
 */
@Slf4j
@Component
public class HelperLlmClient {

    /** Google이 실패한 뒤 Claude부터 부르는 시간 — 채팅의 쿨다운과 따로 둔다. */
    private static final long GOOGLE_REST_MS = 60_000;

    private final AnthropicClient client;
    private final HelperGoogleBridge google;
    private final com.spring.aichat.service.llmroute.GoogleFirst googleFirst;
    private volatile long googleRestUntil;

    public HelperLlmClient(ClaudeConsoleProperties claudeProps, HelperProperties props, HelperGoogleBridge google,
                           com.spring.aichat.service.llmroute.GoogleFirst googleFirst) {
        this.google = google;
        this.googleFirst = googleFirst;
        if (claudeProps.enabled()) {
            this.client = AnthropicOkHttpClient.builder()
                .apiKey(claudeProps.apiKey().trim())
                .maxRetries(1)
                .timeout(Duration.ofMillis(props.callTimeoutMs()))
                .build();
        } else {
            this.client = null;
        }
        log.info("🧭 [HELPER] LLM 클라이언트 {} | model={} effort={} thinking={} enabled={} adminOnly={}",
            client != null ? "준비" : "없음(CLAUDE_API_KEY 미설정 — 도우미 사용 불가)",
            props.model(), props.effort(), props.thinking(), props.enabled(), props.adminOnly());
    }

    public boolean available() {
        return client != null || googleFirst.chat();
    }

    /** 1순위 Google 직결(docs/74 §8), 실패하면 Claude. 둘 다 안 되면 예외. */
    public Message create(MessageCreateParams params) {
        if (googleFirst.chat() && (client == null || System.currentTimeMillis() >= googleRestUntil)) {
            try {
                return google.create(params);
            } catch (RuntimeException e) {
                googleRestUntil = System.currentTimeMillis() + GOOGLE_REST_MS;
                log.warn("🧭 [HELPER] google 실패 — {} | {}", client != null ? "Claude로" : "남은 경로 없음", e.toString());
                if (client == null) throw e;
            }
        }
        if (client == null) throw new HelperUnavailableException("CLAUDE_API_KEY 미설정");
        return client.messages().create(params);
    }
}
