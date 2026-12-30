package com.spring.aichat.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * 채팅 모더레이션 게이트(moderation.gate.*). 옛 사전 필터 스위치(moderation.chat-enabled)와는 별개다.
 *
 * @param mode              OFF = 검사 안 함, RECORD = 검사하고 결과만 남김(대화는 막지 않는다)
 * @param model             OpenRouter 결정 모델. 점수 기준선이 버전에 묶이므로 버전을 고정한다
 * @param explicitThreshold 이 값 이상이면 "막았을 글"로 적는다
 */
@ConfigurationProperties(prefix = "moderation.gate")
public record ModerationGateProperties(
    @DefaultValue("OFF") Mode mode,
    @DefaultValue("typesafe/jev-1.13") String model,
    @DefaultValue("0.4") double explicitThreshold,
    @DefaultValue("5000") int timeoutMs
) {
    public enum Mode { OFF, RECORD }
}
