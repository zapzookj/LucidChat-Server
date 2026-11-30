package com.spring.aichat.service.promptlab;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.cfg.CoercionAction;
import com.fasterxml.jackson.databind.cfg.CoercionInputShape;

/**
 * [프롬프트 실험실 1a] 설정 JSON 전용 매퍼 — 스프링 공용 ObjectMapper 설정과 무관하게 결정적이다.
 * <b>엄격</b>: 모르는 필드·중복 키·숫자 자리에 문자열 강제 변환을 오류로 본다(오타가 조용히 무시되면 안 된다).
 * 저장 검증과 기동 로드가 같은 해석기를 쓴다 — 저장된 설정이 로드에서 다르게 읽히는 일이 없다.
 */
public final class PromptLabJson {

    static final ObjectMapper MAPPER = mapper();

    private static ObjectMapper mapper() {
        ObjectMapper m = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, true)
            .configure(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES, true)
            .configure(DeserializationFeature.ACCEPT_FLOAT_AS_INT, false)
            .configure(JsonParser.Feature.STRICT_DUPLICATE_DETECTION, true)
            .configure(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS, false);
        // 전역 NON_NULL을 두지 않는다 — 칸의 "claude": null(명시 = Claude 단계 없음)이 지워지면 의미가 바뀐다.
        // null 생략은 레코드마다 @JsonInclude(NON_NULL)로 한다.
        // "0.8"(문자열) → 0.8 같은 조용한 강제 변환 금지
        m.coercionConfigDefaults().setCoercion(CoercionInputShape.String, CoercionAction.Fail);
        return m;
    }

    private PromptLabJson() {}

    /** 설정 JSON 해석. 실패하면 {@link IllegalArgumentException}(메시지에 경로 포함). */
    public static PromptLabConfig parse(String json) {
        if (json == null || json.isBlank()) throw new IllegalArgumentException("config json is empty");
        try {
            PromptLabConfig c = MAPPER.readValue(json, PromptLabConfig.class);
            if (c == null) throw new IllegalArgumentException("config json is null");
            return c;
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("config json invalid: " + e.getOriginalMessage()
                + (e.getLocation() == null ? "" : " @" + e.getLocation().getLineNr() + ":" + e.getLocation().getColumnNr()), e);
        }
    }

    public static PromptLabConfig fromTree(JsonNode node) {
        if (node == null || node.isNull()) throw new IllegalArgumentException("config is null");
        return parse(node.toString());
    }

    public static String write(Object value) {
        try {
            return MAPPER.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("prompt-lab json write failed", e);
        }
    }

    /**
     * [1단계 수리 · 리뷰 하-12] 해시 전용 정규 직렬화 — 모든 객체의 키를 사전순으로 정렬한다(배열 순서는 의미가 있으니 그대로).
     * 화면이 blocks·slots 키 순서를 바꿔 보내도 같은 설정이면 같은 문자열이다. 저장 본문은 {@link #write} 그대로 둔다.
     */
    public static String canonical(Object value) {
        try {
            JsonNode tree = MAPPER.readTree(write(value));
            return MAPPER.writeValueAsString(sorted(tree));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("prompt-lab canonical json failed", e);
        }
    }

    private static JsonNode sorted(JsonNode n) {
        if (n.isObject()) {
            com.fasterxml.jackson.databind.node.ObjectNode out = MAPPER.createObjectNode();
            java.util.List<String> names = new java.util.ArrayList<>();
            n.fieldNames().forEachRemaining(names::add);
            java.util.Collections.sort(names);
            for (String k : names) out.set(k, sorted(n.get(k)));
            return out;
        }
        if (n.isArray()) {
            com.fasterxml.jackson.databind.node.ArrayNode out = MAPPER.createArrayNode();
            for (JsonNode e : n) out.add(sorted(e));
            return out;
        }
        return n;
    }

    static <T> T convert(JsonNode node, Class<T> type) {
        if (node == null || node.isNull()) return null;
        try {
            return MAPPER.treeToValue(node, type);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException(type.getSimpleName() + ": " + e.getOriginalMessage(), e);
        }
    }
}
