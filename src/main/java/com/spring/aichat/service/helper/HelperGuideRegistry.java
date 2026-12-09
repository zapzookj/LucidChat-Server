package com.spring.aichat.service.helper;

import com.spring.aichat.config.HelperProperties;
import com.spring.aichat.config.SceneIllustrationProperties;
import com.spring.aichat.config.TtsProperties;
import com.spring.aichat.domain.enums.ChatMode;
import com.spring.aichat.domain.enums.ChatModePolicy;
import com.spring.aichat.domain.enums.ProductType;
import com.spring.aichat.domain.payment.UserSubscription;
import com.spring.aichat.domain.user.EnergyRegenPolicy;
import com.spring.aichat.domain.user.UserPersona;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;
import org.yaml.snakeyaml.Yaml;

import java.io.InputStream;
import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 이용 안내 정본 레지스트리 — docs/69 §3-4. {@code helper/guide.yml}을 읽고 {@code {{KEY}}}를 <b>코드 상수</b>로 채운다.
 *
 * <p>숫자의 정본은 코드다: 비용은 {@link ChatMode}, 상품가는 {@link ProductType}, 회복은 {@link EnergyRegenPolicy}(스케줄러·JPQL이
 * 같은 상수를 쓴다), 씬 일러·TTS는 운영 설정값. 그래서 안내문과 실제 동작이 갈라질 수 없다.
 *
 * <p>모르는 자리표시자가 남은 주제는 <b>로드하지 않는다</b>(ERROR 로그) — 부팅은 막지 않는다. {@code HelperGuideRegistryTest}가
 * 전 주제 해석을 검증한다.
 */
@Slf4j
@Component
public class HelperGuideRegistry {

    static final String RESOURCE = "helper/guide.yml";
    private static final Pattern PLACEHOLDER = Pattern.compile("\\{\\{([A-Z0-9_]+)}}");

    public record Topic(String key, String title, String body, List<List<String>> rows) {}

    private final Map<String, String> values;
    private volatile Map<String, Topic> topics = Map.of();
    private volatile String version = "unknown";
    private volatile String status = "DRAFT";
    private volatile String sourceLabel = "이용 안내";

    public HelperGuideRegistry(HelperProperties helperProps, SceneIllustrationProperties sceneProps, TtsProperties ttsProps) {
        this.values = buildValues(helperProps.dailyLimit(), sceneProps.energyCostOrDefault(), ttsProps.getEnergyCost());
    }

    /** 코드 상수 → 자리표시자 값. 테스트에서도 같은 표를 쓴다. */
    static Map<String, String> buildValues(int helperDailyLimit, int sceneIllustCost, int ttsCost) {
        Map<String, String> v = new LinkedHashMap<>();
        NumberFormat won = NumberFormat.getIntegerInstance(Locale.KOREA);
        v.put("SANDBOX_COST", String.valueOf(ChatMode.SANDBOX.getBaseCost()));
        v.put("STORY_COST", String.valueOf(ChatMode.STORY.getBaseCost()));
        v.put("THEATER_COST", String.valueOf(ChatMode.THEATER.getBaseCost()));
        v.put("THEATER_INTERVENTION_COST", String.valueOf(ChatModePolicy.INTERVENTION_ENERGY_COST));
        // 부스트 배수 — ChatMode의 산식에서 역산(비구독 부스트 비용 / 기본 비용). 하드코딩하지 않는다.
        v.put("BOOST_MULTIPLIER", String.valueOf(
            ChatMode.SANDBOX.getEnergyCost(true, false) / ChatMode.SANDBOX.getBaseCost()));
        v.put("SCENE_ILLUST_COST", String.valueOf(sceneIllustCost));
        v.put("TTS_COST", String.valueOf(ttsCost));
        v.put("FREE_REGEN_MIN", String.valueOf(EnergyRegenPolicy.FREE_INTERVAL_MINUTES));
        v.put("FREE_MAX", String.valueOf(EnergyRegenPolicy.FREE_MAX));
        v.put("SUB_REGEN_MIN", String.valueOf(EnergyRegenPolicy.SUBSCRIBER_INTERVAL_MINUTES));
        v.put("SUB_MAX", String.valueOf(EnergyRegenPolicy.SUBSCRIBER_MAX));
        ProductType[] tiers = {ProductType.ENERGY_T1, ProductType.ENERGY_T2, ProductType.ENERGY_T3};
        for (int i = 0; i < tiers.length; i++) {
            v.put("T" + (i + 1) + "_NAME", tiers[i].getDisplayName());
            v.put("T" + (i + 1) + "_PRICE", won.format(tiers[i].getPriceKrw()));
            v.put("T" + (i + 1) + "_ENERGY", String.valueOf(tiers[i].getEnergyAmount()));
        }
        v.put("LUCID_PASS_PRICE", won.format(ProductType.LUCID_PASS.getPriceKrw()));
        v.put("PASS_PERIOD_DAYS", String.valueOf(UserSubscription.PERIOD_DAYS));
        v.put("PERSONA_FREE_SLOTS", String.valueOf(UserPersona.FREE_SLOT_LIMIT));
        v.put("PERSONA_SUB_SLOTS", String.valueOf(UserPersona.SUBSCRIBER_SLOT_LIMIT));
        v.put("HELPER_DAILY_LIMIT", String.valueOf(helperDailyLimit));
        return Collections.unmodifiableMap(v);
    }

    @PostConstruct
    public void load() {
        try (InputStream in = new ClassPathResource(RESOURCE).getInputStream()) {
            load(in);
            log.info("🧭 [HELPER] 이용 안내 로드 | version={} status={} topics={}", version, status, topics.keySet());
        } catch (Exception e) {
            log.error("🧭 [HELPER] 이용 안내 로드 실패 — get_guide/show_guide가 빈다", e);
        }
    }

    @SuppressWarnings("unchecked")
    void load(InputStream in) {
        Map<String, Object> root = new Yaml().load(in);
        this.version = String.valueOf(root.getOrDefault("version", "unknown"));
        this.status = String.valueOf(root.getOrDefault("status", "DRAFT"));
        this.sourceLabel = String.valueOf(root.getOrDefault("source-label", "이용 안내"));
        Map<String, Object> raw = (Map<String, Object>) root.getOrDefault("topics", Map.of());
        Map<String, Topic> loaded = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : raw.entrySet()) {
            String key = e.getKey();
            try {
                Map<String, Object> t = (Map<String, Object>) e.getValue();
                String title = resolve(String.valueOf(t.get("title")));
                String body = resolve(String.valueOf(t.getOrDefault("body", "")));
                List<List<String>> rows = new ArrayList<>();
                Object rawRows = t.get("rows");
                if (rawRows instanceof List<?> list) {
                    for (Object r : list) {
                        List<?> cells = (List<?>) r;
                        if (cells.size() != 2) throw new IllegalStateException("row는 두 칸이어야 한다: " + cells);
                        rows.add(List.of(resolve(String.valueOf(cells.get(0))), resolve(String.valueOf(cells.get(1)))));
                    }
                }
                loaded.put(key, new Topic(key, title, body, List.copyOf(rows)));
            } catch (Exception ex) {
                log.error("🧭 [HELPER] 안내 주제 '{}' 제외 — {}", key, ex.getMessage());
            }
        }
        this.topics = Collections.unmodifiableMap(loaded);
    }

    private String resolve(String text) {
        Matcher m = PLACEHOLDER.matcher(text);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            String val = values.get(m.group(1));
            if (val == null) throw new IllegalStateException("모르는 자리표시자 {{" + m.group(1) + "}}");
            m.appendReplacement(sb, Matcher.quoteReplacement(val));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    public Topic get(String key) {
        return key == null ? null : topics.get(key);
    }

    public List<String> keys() {
        return List.copyOf(topics.keySet());
    }

    public String version() {
        return version;
    }

    public String status() {
        return status;
    }

    public String sourceLabel() {
        return sourceLabel;
    }
}
