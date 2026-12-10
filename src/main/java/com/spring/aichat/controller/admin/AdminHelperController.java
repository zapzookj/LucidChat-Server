package com.spring.aichat.controller.admin;

import com.spring.aichat.config.HelperProperties;
import com.spring.aichat.service.helper.HelperGuideRegistry;
import com.spring.aichat.service.helper.HelperLlmClient;
import com.spring.aichat.service.helper.HelperStatsService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 어드민 — 도우미 일별 지표 카드(docs/69 §9-1 8단계) + 킬 스위치 상태 표시(토글은 env — D-14).
 * /api/v1/admin/** 는 ROLE_ADMIN 게이트(SecurityConfig).
 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/admin/helper")
public class AdminHelperController {

    private final HelperProperties props;
    private final HelperStatsService stats;
    private final HelperGuideRegistry guides;
    private final HelperLlmClient llm;

    @GetMapping("/metrics")
    public Map<String, Object> metrics(@RequestParam(defaultValue = "14") int days) {
        Map<String, Object> out = new LinkedHashMap<>();
        Map<String, Object> knobs = new LinkedHashMap<>();
        knobs.put("enabled", props.enabled());
        knobs.put("adminOnly", props.adminOnly());
        knobs.put("apiKeyPresent", llm.available());
        knobs.put("model", props.model());
        knobs.put("effort", props.effort());
        knobs.put("dailyLimit", props.dailyLimit());
        knobs.put("globalDailyMessageCap", props.globalDailyMessageCap());
        knobs.put("outputFilterEnabled", props.outputFilterEnabled());
        out.put("knobs", knobs);
        out.put("guide", Map.of("version", guides.version(), "status", guides.status(), "topics", guides.keys().size()));
        out.put("days", stats.daily(Math.min(Math.max(days, 1), 40)));
        return out;
    }
}
