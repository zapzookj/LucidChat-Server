package com.spring.aichat.external;

import com.anthropic.models.messages.CacheControlEphemeral;
import com.anthropic.models.messages.MessageCreateParams;
import com.anthropic.models.messages.OutputConfig;
import com.anthropic.models.messages.TextBlockParam;
import com.anthropic.models.messages.ThinkingConfigAdaptive;
import com.anthropic.models.messages.ThinkingConfigDisabled;
import com.spring.aichat.config.ClaudeConsoleProperties;
import com.spring.aichat.config.OpenAiProperties;
import com.spring.aichat.dto.openai.OpenAiMessage;
import com.spring.aichat.external.ClaudeChatStreamClient.ClaudeCall;
import com.spring.aichat.external.ClaudeChatStreamClient.Converted;
import com.spring.aichat.service.payment.BoostModeResolver;
import com.spring.aichat.service.promptlab.PromptLabConfig.EffectiveSlot;
import com.spring.aichat.service.promptlab.SlotCodeDefaults;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * [프롬프트 실험실 1b] Claude 요청 동일성 — 칸 코드 기본값 → {@link ClaudeCall} → buildParams가 1b 이전 buildParams(model, boost, messages, maxTokens)와 같은가.
 *
 * <p>오라클 {@link #legacyParams}는 1b 이전 {@code ClaudeChatStreamClient.buildParams} 본문을 그대로 옮긴 것이다
 * (모델명 규칙 사고, boost ? boostEffort : effort, maxTokens + 4096(Haiku 제외)). 설정 3종 × 부스트 × 모드(6144/8192).
 */
class ClaudeCallIdentityTest {

    static final List<OpenAiMessage> MESSAGES = List.of(
        OpenAiMessage.systemCached("STATIC ⟦CHAR⟧", Map.of("type", "ephemeral")),
        OpenAiMessage.user("안녕"),
        OpenAiMessage.assistant("{\"scenes\":[]}"),
        OpenAiMessage.system("OUTPUT"));

    static final ClaudeConsoleProperties[] CONFIGS = {
        // 운영 현행: 일반 Sonnet 5.5, 부스트 공란(= Claude 건너뜀)
        new ClaudeConsoleProperties("", null, null, null, null, null, null, null),
        // 부스트 Haiku(사고 끔 경로) + 부스트 effort 별도
        new ClaudeConsoleProperties("", "claude-sonnet-5-5", "claude-haiku-5-5", "low", "medium", null, null, null),
        // 일반 Haiku + 부스트 Opus
        new ClaudeConsoleProperties("", "claude-haiku-5-5", "claude-opus-5-5", "medium", "high", null, null, null),
    };

    /** 1b 이전 buildParams 원문. */
    static MessageCreateParams legacyParams(ClaudeConsoleProperties props, String model, boolean boost,
                                            List<OpenAiMessage> messages, int maxTokens) {
        Converted c = ClaudeChatStreamClient.convert(messages);
        List<TextBlockParam> systemBlocks = new ArrayList<>();
        for (int i = 0; i < c.system().size(); i++) {
            TextBlockParam.Builder block = TextBlockParam.builder().text(c.system().get(i));
            if (i == 0 && c.cacheFirstSystem()) block.cacheControl(CacheControlEphemeral.builder().build());
            systemBlocks.add(block.build());
        }
        systemBlocks.add(TextBlockParam.builder().text(ClaudeChatStreamClient.JSON_ONLY_RULE).build());
        boolean thinkingOff = model.startsWith("claude-haiku");
        MessageCreateParams.Builder b = MessageCreateParams.builder()
            .model(model)
            .maxTokens((long) maxTokens + (thinkingOff ? 0 : 4096))
            .systemOfTextBlockParams(systemBlocks)
            .outputConfig(OutputConfig.builder()
                .effort(OutputConfig.Effort.of(boost ? props.boostEffort() : props.effort()))
                .build());
        if (thinkingOff) b.thinking(ThinkingConfigDisabled.builder().build());
        else b.thinking(ThinkingConfigAdaptive.builder().build());
        for (ClaudeChatStreamClient.Turn t : c.turns()) {
            if ("assistant".equals(t.role())) b.addAssistantMessage(t.content());
            else b.addUserMessage(t.content());
        }
        return b.build();
    }

    @Test
    void codeDefaultSlot_buildsSameParamsAsBefore_allConfigsTogglesModes() {
        int compared = 0, skipped = 0;
        for (ClaudeConsoleProperties props : CONFIGS) {
            ClaudeChatStreamClient client = new ClaudeChatStreamClient(props);
            SlotCodeDefaults defaults = new SlotCodeDefaults(props,
                new BoostModeResolver(new OpenAiProperties("k", "u", "g/flash", "g/pro", null, null, null)));
            for (String mode : List.of("FREE", "STORY")) {
                int max = SlotCodeDefaults.defaultMaxTokens(mode);
                for (boolean secret : new boolean[]{false, true}) {
                    for (boolean boost : new boolean[]{false, true}) {
                        String slot = SlotCodeDefaults.slotOf(secret, boost);
                        EffectiveSlot eff = defaults.forMode(mode).get(slot);
                        ClaudeCall call = defaults.claudeCall(mode, slot, eff);
                        String legacyModel = boost ? props.boostModel() : props.model();
                        if (secret || legacyModel.isBlank()) {
                            // 예전: 시크릿 또는 모델 공란이면 SKIPPED. 지금: 시크릿 칸·공란 부스트 칸에 Claude 단계 없음.
                            if (secret) assertThat(call).as("secret slot %s/%s", mode, slot).isNull();
                            else assertThat(call).as("blank boost %s", mode).isNull();
                            skipped++;
                            continue;
                        }
                        assertThat(call).isEqualTo(client.codeCall(boost, max));
                        MessageCreateParams now = client.buildParams(call, MESSAGES);
                        MessageCreateParams before = legacyParams(props, legacyModel, boost, MESSAGES, max);
                        assertThat(now.toString()).isEqualTo(before.toString());
                        assertThat(now).isEqualTo(before);
                        compared++;
                    }
                }
            }
        }
        assertThat(compared).isEqualTo(10);   // 설정A 일반×2모드 + B·C 일반·부스트×2모드
        assertThat(skipped).isEqualTo(14);
    }

    @Test
    void explicitCall_controlsThinkingEffortAndHeadroom() {
        ClaudeChatStreamClient client = new ClaudeChatStreamClient(CONFIGS[0]);
        MessageCreateParams p = client.buildParams(new ClaudeCall("claude-sonnet-5-5", "disabled", "medium", 3000), MESSAGES);
        assertThat(p.maxTokens()).isEqualTo(3000L);                 // 사고 끔 → 여유분 없음
        assertThat(p.thinking().orElseThrow().isDisabled()).isTrue();
        assertThat(p.outputConfig().orElseThrow().effort().orElseThrow().toString()).isEqualTo("medium");

        MessageCreateParams q = client.buildParams(new ClaudeCall("claude-haiku-5-5", "adaptive", "low", 3000), MESSAGES);
        assertThat(q.maxTokens()).isEqualTo(3000L + 4096);          // Haiku라도 사고를 켜면 여유분
        assertThat(q.thinking().orElseThrow().isAdaptive()).isTrue();

        // thinking null → 모델명 규칙
        assertThat(new ClaudeCall("claude-haiku-5-5", null, "low", 1).thinking()).isEqualTo("disabled");
        assertThat(new ClaudeCall("claude-sonnet-5-5", null, "low", 1).thinking()).isEqualTo("adaptive");
    }
}
