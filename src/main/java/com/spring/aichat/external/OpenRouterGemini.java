package com.spring.aichat.external;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * [LLM 라우팅 · docs/74 §9] Gemini 요청·응답을 OpenRouter(chat/completions) 형식으로 옮긴다. {@link GoogleAiClient}가 보내기 직전과
 * 받은 직후에만 쓴다 — 부르는 쪽(채팅·작품 모드·시뮬레이터·노아·제작)은 어느 길로 가는지 모른다.
 *
 * <p>도구 호출은 사고 서명이 이어져야 한다. OpenRouter는 그것을 {@code reasoning_details}로 주고 원래 도구 호출 id로 짝을 맞추므로,
 * 둘을 묶어 Gemini의 {@code thoughtSignature} 자리에 싣고 돌아올 때 푼다.
 */
final class OpenRouterGemini {

    private static final ObjectMapper OM = new ObjectMapper();

    private OpenRouterGemini() {}

    static ObjectNode request(String model, JsonNode g, boolean stream) {
        ObjectNode body = OM.createObjectNode().put("model", model.contains("/") ? model : "google/" + model);
        if (stream) body.put("stream", true);
        ArrayNode messages = body.putArray("messages");
        JsonNode sys = g.path("systemInstruction").path("parts");
        if (!sys.isEmpty()) {
            ArrayNode parts = messages.addObject().put("role", "system").putArray("content");
            for (JsonNode p : sys) parts.addObject().put("type", "text").put("text", p.path("text").asText());
        }
        Map<String, String> ids = new HashMap<>();
        for (JsonNode t : g.path("contents")) turn(messages, t, ids);

        ArrayNode tools = OM.createArrayNode();
        for (JsonNode set : g.path("tools")) for (JsonNode f : set.path("functionDeclarations")) {
            ObjectNode fn = tools.addObject().put("type", "function").putObject("function")
                .put("name", f.path("name").asText()).put("description", f.path("description").asText(""));
            fn.set("parameters", f.path("parametersJsonSchema"));
        }
        if (!tools.isEmpty()) {
            body.set("tools", tools);
            JsonNode cfg = g.path("toolConfig").path("functionCallingConfig");
            String only = cfg.path("allowedFunctionNames").path(0).asText("");
            switch (cfg.path("mode").asText("AUTO")) {
                case "NONE" -> body.put("tool_choice", "none");
                case "ANY" -> {
                    if (only.isEmpty()) body.put("tool_choice", "required");
                    else body.putObject("tool_choice").put("type", "function").putObject("function").put("name", only);
                }
                default -> body.put("tool_choice", "auto");
            }
        }

        JsonNode gen = g.path("generationConfig");
        if (gen.has("maxOutputTokens")) body.put("max_tokens", gen.path("maxOutputTokens").asInt());
        String effort = gen.path("thinkingConfig").path("thinkingLevel").asText("").toLowerCase(Locale.ROOT);
        if (!effort.isEmpty()) {
            ObjectNode r = body.putObject("reasoning").put("effort", effort);
            if (tools.isEmpty()) r.put("exclude", true);   // 도구를 쓸 때는 서명을 받아야 한다
        }
        if (gen.has("responseJsonSchema")) {
            body.putObject("response_format").put("type", "json_schema").putObject("json_schema")
                .put("name", "result").put("strict", true).set("schema", gen.path("responseJsonSchema"));
        } else if (gen.path("responseMimeType").asText("").equals("application/json")) {
            body.putObject("response_format").put("type", "json_object");
        }
        return body;
    }

    private static void turn(ArrayNode messages, JsonNode t, Map<String, String> ids) {
        boolean model = "model".equals(t.path("role").asText());
        StringBuilder text = new StringBuilder();
        ArrayNode calls = OM.createArrayNode();
        JsonNode details = null;
        for (JsonNode p : t.path("parts")) {
            if (p.has("functionCall")) {
                JsonNode c = p.path("functionCall");
                String id = c.path("id").asText();
                JsonNode sig = signature(p.path("thoughtSignature").asText(""));
                if (sig != null) {
                    ids.put(id, sig.path("id").asText(id));
                    if (details == null && sig.path("details").isArray()) details = sig.path("details");
                }
                calls.addObject().put("id", ids.getOrDefault(id, id)).put("type", "function").putObject("function")
                    .put("name", c.path("name").asText()).put("arguments", c.path("args").toString());
            } else if (p.has("functionResponse")) {
                JsonNode r = p.path("functionResponse");
                String id = r.path("id").asText();
                messages.addObject().put("role", "tool").put("tool_call_id", ids.getOrDefault(id, id))
                    .put("content", r.path("response").path("error").asText(r.path("response").path("result").asText("")));
            } else {
                text.append(p.path("text").asText(""));
            }
        }
        if (text.isEmpty() && calls.isEmpty()) return;
        ObjectNode m = messages.addObject().put("role", model ? "assistant" : "user").put("content", text.toString());
        if (!calls.isEmpty()) m.set("tool_calls", calls);
        if (details != null) m.set("reasoning_details", details);
    }

    private static JsonNode signature(String s) {
        if (s.isEmpty()) return null;
        try {
            JsonNode n = OM.readTree(s);
            return n.isObject() ? n : null;
        } catch (Exception e) {
            return null;
        }
    }

    /** 응답(일반) 또는 청크(스트림) → Gemini 모양. 오류 본문은 부르는 쪽이 먼저 거른다. */
    static ObjectNode response(JsonNode o) {
        ObjectNode g = OM.createObjectNode();
        if (o.path("model").isTextual()) g.put("modelVersion", o.path("model").asText());
        JsonNode choice = o.path("choices").path(0);
        if (choice.isObject()) {
            ObjectNode cand = g.putArray("candidates").addObject();
            JsonNode m = choice.has("message") ? choice.path("message") : choice.path("delta");
            ArrayNode parts = cand.putObject("content").putArray("parts");
            String text = m.path("content").asText("");
            if (m.path("content").isTextual() && !text.isEmpty()) parts.addObject().put("text", text);
            for (JsonNode c : m.path("tool_calls")) {
                ObjectNode part = parts.addObject();
                ObjectNode call = part.putObject("functionCall").put("name", c.path("function").path("name").asText());
                JsonNode args = signature(c.path("function").path("arguments").asText(""));
                call.set("args", args == null ? OM.createObjectNode() : args);
                ObjectNode sig = OM.createObjectNode().put("id", c.path("id").asText());
                sig.set("details", m.path("reasoning_details").isArray() ? m.path("reasoning_details") : OM.createArrayNode());
                part.put("thoughtSignature", sig.toString());
            }
            String finish = choice.path("finish_reason").asText("");
            if (choice.hasNonNull("finish_reason")) cand.put("finishReason", switch (finish) {
                case "stop", "tool_calls" -> "STOP";
                case "length" -> "MAX_TOKENS";
                case "content_filter" -> choice.path("native_finish_reason").asText("SAFETY").toUpperCase(Locale.ROOT);
                default -> finish.toUpperCase(Locale.ROOT);
            });
        }
        JsonNode u = o.path("usage");
        if (u.isObject()) {
            int thought = u.path("completion_tokens_details").path("reasoning_tokens").asInt(0);
            ObjectNode m = g.putObject("usageMetadata").put("promptTokenCount", u.path("prompt_tokens").asInt(0))
                .put("candidatesTokenCount", Math.max(0, u.path("completion_tokens").asInt(0) - thought)).put("thoughtsTokenCount", thought);
            int cached = u.path("prompt_tokens_details").path("cached_tokens").asInt(0);
            if (cached > 0) m.put("cachedContentTokenCount", cached);
        }
        return g;
    }
}
