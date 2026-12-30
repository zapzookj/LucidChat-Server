package com.spring.aichat.service.helper;

import com.anthropic.core.ObjectMappers;
import com.anthropic.models.messages.Message;
import com.anthropic.models.messages.MessageCreateParams;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.spring.aichat.config.HelperProperties;
import com.spring.aichat.external.GoogleAiClient;
import com.spring.aichat.external.GoogleAiClient.GoogleApiException;
import com.spring.aichat.service.llmroute.GoogleFirst;
import org.springframework.stereotype.Component;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * [LLM 라우팅 2차 · docs/74 §8] 도우미의 Claude 요청·응답을 Gemini generateContent로 옮긴다 — 도구 루프는 Claude 형식 그대로 둔다.
 *
 * <p>Gemini 3 이후는 도구 호출에 딸려 온 {@code thoughtSignature}를 다음 라운드에 그대로 돌려줘야 한다(없으면 400).
 * Claude 형식에는 담을 자리가 없어 도구 호출 id로 잠깐 기억한다(한 턴 안에서만 쓰인다).
 */
@Component
public class HelperGoogleBridge {

    private static final int THINKING_TOKENS = 4096;
    private static final int REMEMBER = 500;
    /** 여기서 만든 도구 호출의 표시 — 이 표시가 없으면 다른 공급자가 시작한 턴이다(서명이 없어 이어받으면 400). */
    static final String ID = "toolu_g_";

    private final GoogleFirst googleFirst;
    private final HelperProperties props;
    private final ObjectMapper om = new ObjectMapper();
    private final Map<String, String> signatures = Collections.synchronizedMap(new LinkedHashMap<>() {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, String> eldest) {
            return size() > REMEMBER;
        }
    });

    public HelperGoogleBridge(GoogleFirst googleFirst, HelperProperties props) {
        this.googleFirst = googleFirst;
        this.props = props;
    }

    Message create(MessageCreateParams params) {
        var p = googleFirst.props();
        JsonNode claude = ObjectMappers.jsonMapper().valueToTree(params._body());
        for (JsonNode m : claude.path("messages")) for (JsonNode b : m.path("content"))
            if ("tool_use".equals(b.path("type").asText()) && !b.path("id").asText().startsWith(ID)) throw new GoogleApiException(null, GoogleAiClient.FAIL_SKIPPED, "Claude가 시작한 턴");
        JsonNode res = googleFirst.client().generateRaw(p.chatModel(), toGemini(claude, p.chatThinking()), props.callTimeoutMs(), false);   // 채팅의 쿨다운을 건드리지 않는다
        try {
            return ObjectMappers.jsonMapper().readValue(om.writeValueAsString(toClaude(res, p.chatModel())), Message.class);
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalStateException("도우미 응답 변환 실패", e);
        }
    }

    ObjectNode toGemini(JsonNode c, String thinking) {
        ObjectNode body = om.createObjectNode();
        ArrayNode sys = body.putObject("systemInstruction").putArray("parts");
        for (JsonNode s : c.path("system")) sys.addObject().put("text", s.path("text").asText());

        Map<String, String> toolNames = new LinkedHashMap<>();   // 도구 결과에는 이름이 없다 — 앞의 호출에서 찾는다
        ArrayNode contents = body.putArray("contents");
        for (JsonNode m : c.path("messages")) {
            ObjectNode turn = contents.addObject().put("role", "assistant".equals(m.path("role").asText()) ? "model" : "user");
            ArrayNode parts = turn.putArray("parts");
            JsonNode content = m.path("content");
            if (content.isTextual()) {
                parts.addObject().put("text", content.asText());
                continue;
            }
            for (JsonNode b : content) {
                switch (b.path("type").asText()) {
                    case "text" -> parts.addObject().put("text", b.path("text").asText());
                    case "tool_use" -> {
                        String id = b.path("id").asText(), name = b.path("name").asText();
                        toolNames.put(id, name);
                        ObjectNode part = parts.addObject();
                        ObjectNode call = part.putObject("functionCall").put("id", id).put("name", name);
                        call.set("args", b.path("input").isObject() ? b.path("input") : om.createObjectNode());
                        String sig = signatures.get(id);
                        if (sig != null) part.put("thoughtSignature", sig);
                    }
                    case "tool_result" -> {
                        String id = b.path("tool_use_id").asText();
                        ObjectNode r = parts.addObject().putObject("functionResponse").put("id", id).put("name", toolNames.getOrDefault(id, "tool"));
                        r.putObject("response").put(b.path("is_error").asBoolean(false) ? "error" : "result", text(b.path("content")));
                    }
                    default -> { }
                }
            }
        }

        ArrayNode fns = om.createArrayNode();
        for (JsonNode t : c.path("tools")) {
            ObjectNode f = fns.addObject().put("name", t.path("name").asText()).put("description", t.path("description").asText(""));
            f.set("parametersJsonSchema", t.path("input_schema"));
        }
        if (!fns.isEmpty()) {
            body.putArray("tools").addObject().set("functionDeclarations", fns);
            JsonNode choice = c.path("tool_choice");
            ObjectNode cfg = body.putObject("toolConfig").putObject("functionCallingConfig");
            switch (choice.path("type").asText("auto")) {
                case "none" -> cfg.put("mode", "NONE");
                case "tool" -> cfg.put("mode", "ANY").putArray("allowedFunctionNames").add(choice.path("name").asText());
                case "any" -> cfg.put("mode", "ANY");
                default -> cfg.put("mode", "AUTO");
            }
        }
        ObjectNode gen = body.putObject("generationConfig");
        gen.put("maxOutputTokens", c.path("max_tokens").asInt(1024) + THINKING_TOKENS);
        gen.putObject("thinkingConfig").put("thinkingLevel", thinking.toUpperCase(java.util.Locale.ROOT));
        body.set("safetySettings", om.valueToTree(GoogleAiClient.SAFETY_OFF));
        return body;
    }

    ObjectNode toClaude(JsonNode res, String model) {
        JsonNode cand = res.path("candidates").path(0);
        String finish = cand.path("finishReason").asText("");
        if (res.path("promptFeedback").hasNonNull("blockReason") || !"STOP".equals(finish) && !"MAX_TOKENS".equals(finish))
            throw new GoogleApiException(200, GoogleAiClient.FAIL_BLOCKED + ":" + res.path("promptFeedback").path("blockReason").asText(finish), "못 쓰는 응답");
        ObjectNode msg = om.createObjectNode().put("id", "msg_google").put("type", "message").put("role", "assistant")
            .put("model", res.path("modelVersion").asText(model));
        ArrayNode content = msg.putArray("content");
        StringBuilder text = new StringBuilder();
        boolean tool = false;
        for (JsonNode part : cand.path("content").path("parts")) {
            if (part.path("thought").asBoolean(false)) continue;
            JsonNode call = part.path("functionCall");
            if (call.isObject()) {
                flush(content, text);
                String id = ID + UUID.randomUUID().toString().replace("-", "");
                if (part.hasNonNull("thoughtSignature")) signatures.put(id, part.path("thoughtSignature").asText());
                ObjectNode use = content.addObject().put("type", "tool_use").put("id", id).put("name", call.path("name").asText());
                use.set("input", call.path("args").isObject() ? call.path("args") : om.createObjectNode());
                tool = true;
            } else if (part.hasNonNull("text")) {
                text.append(part.path("text").asText());
            }
        }
        flush(content, text);
        if (content.isEmpty()) throw new GoogleApiException(200, GoogleAiClient.FAIL_EMPTY, "빈 응답");
        msg.put("stop_reason", tool ? "tool_use" : "MAX_TOKENS".equals(finish) ? "max_tokens" : "end_turn").putNull("stop_sequence");
        JsonNode u = res.path("usageMetadata");
        int cached = u.path("cachedContentTokenCount").asInt(0);
        msg.putObject("usage").put("input_tokens", Math.max(0, u.path("promptTokenCount").asInt(0) - cached))
            .put("cache_read_input_tokens", cached).put("cache_creation_input_tokens", 0)
            .put("output_tokens", u.path("candidatesTokenCount").asInt(0) + u.path("thoughtsTokenCount").asInt(0));
        return msg;
    }

    private static void flush(ArrayNode content, StringBuilder text) {
        if (!text.toString().isBlank()) content.addObject().put("type", "text").put("text", text.toString());
        text.setLength(0);
    }

    private static String text(JsonNode content) {
        if (content.isTextual()) return content.asText();
        StringBuilder sb = new StringBuilder();
        for (JsonNode b : content) sb.append(b.path("text").asText(""));
        return sb.toString();
    }
}
