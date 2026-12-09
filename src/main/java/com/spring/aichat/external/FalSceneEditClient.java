package com.spring.aichat.external;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.spring.aichat.config.FalAiProperties;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * [2026-12-10 docs/68 · 결정 §O] 씬 일러 i2i — fal 큐의 GPT Image edit 계약(참조 N장 · 랜드스케이프 · 품질 주입).
 *
 * <p>계약은 {@link FalGptEmotionEditClient}(2026-10-06 실측)와 같다: 제출 영수증을 먼저 저장하고 폴링,
 * <b>모호한 POST(타임아웃·5xx)는 재시도하지 않는다</b>(이중 과금 방지). 제출 422는 같은 입력이 다시 거절되므로
 * {@link FalGptEmotionEditClient.RequestRejected}로 구분한다. 폴링은 호출 스레드(sceneRenderExecutor)에서 블로킹으로 —
 * 기존 RunPod 렌더 루프와 같은 실행 모델.
 */
@Component
@RequiredArgsConstructor
public class FalSceneEditClient {

    private static final String QUEUE = "https://queue.fal.run/";
    /** fal 모델 경로 — 설정 주입값이 URL 경로를 벗어나지 못하게 제한. */
    private static final Pattern MODEL_ID = Pattern.compile("^[a-z0-9][a-z0-9._-]*(/[a-z0-9][a-z0-9._-]*){1,4}$");
    private static final Set<String> QUALITIES = Set.of("low", "medium", "high");
    /** GPT Image edit 참조 상한(공식 스키마의 image_urls) 중 씬 규약 상한 — 화면 인원 ≤2. */
    static final int MAX_REFERENCES = 2;

    private final FalAiProperties properties;
    private final ObjectMapper mapper;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build();

    public record Receipt(String requestId, String statusUrl, String responseUrl) {}

    public boolean configured() {
        return properties != null && properties.apiKey() != null && !properties.apiKey().isBlank();
    }

    /** 요청 본문 — PoC(docs/68 §3)와 같은 필드. 순수 함수(단위 테스트 대상). */
    public static Map<String, Object> input(String prompt, List<String> referenceUrls, String quality,
                                            int width, int height) {
        if (prompt == null || prompt.isBlank()) throw new IllegalArgumentException("Empty scene prompt");
        if (!QUALITIES.contains(quality)) throw new IllegalArgumentException("Unsupported scene quality");
        if (referenceUrls == null || referenceUrls.isEmpty() || referenceUrls.size() > MAX_REFERENCES)
            throw new IllegalArgumentException("Scene references must be 1.." + MAX_REFERENCES);
        for (String url : referenceUrls) {
            URI uri = URI.create(url);
            if (!"https".equals(uri.getScheme()) || uri.getHost() == null)
                throw new IllegalArgumentException("Scene reference must be an https URL");
        }
        if (width % 16 != 0 || height % 16 != 0 || width <= 0 || height <= 0)
            throw new IllegalArgumentException("Scene size must be positive multiples of 16");
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("prompt", prompt);
        body.put("image_urls", List.copyOf(referenceUrls));
        body.put("image_size", Map.of("width", width, "height", height));
        body.put("quality", quality);
        body.put("num_images", 1);
        body.put("output_format", "png");
        body.put("background", "opaque");
        return body;
    }

    public Receipt submit(String model, Map<String, Object> input) throws Exception {
        if (model == null || !MODEL_ID.matcher(model).matches()) throw new IllegalArgumentException("Invalid fal model id");
        HttpRequest request = HttpRequest.newBuilder(URI.create(QUEUE + model)).timeout(Duration.ofSeconds(45))
            .header("Authorization", "Key " + properties.apiKey())
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(input)))
            .build();
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() == 422) throw new FalGptEmotionEditClient.RequestRejected(rejectionType(response.body()));
        if (response.statusCode() < 200 || response.statusCode() >= 300)
            throw new IllegalStateException("fal HTTP " + response.statusCode());
        JsonNode n = mapper.readTree(response.body());
        Receipt r = new Receipt(n.path("request_id").asText(), n.path("status_url").asText(), n.path("response_url").asText());
        if (r.requestId().isBlank()) throw new IllegalStateException("Missing fal receipt");
        FalGptEmotionEditClient.checkedQueueUrl(r.statusUrl());
        FalGptEmotionEditClient.checkedQueueUrl(r.responseUrl());
        return r;
    }

    /** 큐 상태 1회 조회 — IN_QUEUE / IN_PROGRESS / COMPLETED. FAILED는 {@link FalGptEmotionEditClient.ProviderFailure}. */
    public String status(Receipt receipt) throws Exception {
        String status = get(FalGptEmotionEditClient.checkedQueueUrl(receipt.statusUrl())).path("status").asText("");
        if ("FAILED".equals(status)) throw new FalGptEmotionEditClient.ProviderFailure("fal generation failed");
        return status;
    }

    /** 완료 결과의 이미지 URL — 1장·https만 수용. */
    public String resultImageUrl(Receipt receipt) throws Exception {
        JsonNode images = get(FalGptEmotionEditClient.checkedQueueUrl(receipt.responseUrl())).path("images");
        if (!images.isArray() || images.size() != 1) throw new FalGptEmotionEditClient.ProviderFailure("Invalid image count");
        String url = images.get(0).path("url").asText("");
        URI parsed;
        try { parsed = URI.create(url); }
        catch (Exception e) { throw new FalGptEmotionEditClient.ProviderFailure("Invalid image URL"); }
        if (!"https".equals(parsed.getScheme()) || parsed.getHost() == null)
            throw new FalGptEmotionEditClient.ProviderFailure("Invalid image URL");
        return url;
    }

    private JsonNode get(URI uri) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(45))
            .header("Authorization", "Key " + properties.apiKey()).GET().build();
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() == 422 || response.statusCode() == 404)
            throw new FalGptEmotionEditClient.ProviderFailure("fal result rejected or unavailable");
        if (response.statusCode() < 200 || response.statusCode() >= 300)
            throw new IllegalStateException("fal HTTP " + response.statusCode());
        return mapper.readTree(response.body());
    }

    /** 본문엔 프롬프트 echo가 있어 사유 type만 남긴다(FalGptEmotionEditClient와 같은 규칙). */
    private String rejectionType(String body) {
        try {
            String type = mapper.readTree(body).path("detail").path(0).path("type").asText("");
            return type.isBlank() ? "unknown" : type;
        } catch (Exception e) { return "unknown"; }
    }
}
