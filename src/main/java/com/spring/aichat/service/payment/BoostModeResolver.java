package com.spring.aichat.service.payment;

import com.spring.aichat.config.OpenAiProperties;
import com.spring.aichat.domain.enums.ChatMode;
import com.spring.aichat.domain.user.User;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * 부스트 모드 결정 헬퍼
 *
 * ChatService에서 주입받아 사용.
 * LLM 모델 선택과 에너지 비용 계산을 중앙화.
 *
 * [모델 선택 로직]
 * boostMode ON  → proModel (Gemini 3.1 Pro — 2026-11-14~ 부스트는 Claude 직결을 건너뛴다)
 * boostMode OFF → model (Claude 직결 Sonnet 5.5가 1차, 이 값은 폴백)
 *
 * [비용 계산 로직]
 * boostMode OFF:
 *   SANDBOX=1, STORY=2 (기본 비용)
 *
 * boostMode ON + 비구독자:
 *   SANDBOX=5, STORY=10 (5배 — 체험용)
 *
 * boostMode ON + 구독자:
 *   SANDBOX=1, STORY=2 (기본 비용 — 구독 핵심 혜택)
 */
@Component
@RequiredArgsConstructor
public class BoostModeResolver {

    private final OpenAiProperties props;

    /**
     * 사용할 LLM 모델 결정
     */
    public String resolveModel(User user) {
        return resolveModel(Boolean.TRUE.equals(user.getBoostMode()));
    }

    /** [프롬프트 실험실 1b] 토글 칸 코드 기본값용 — 부스트 여부만으로 OpenRouter 모델을 정한다(위와 같은 규칙). */
    public String resolveModel(boolean boost) {
        return boost ? props.proModel() : props.model();
    }

    /**
     * 에너지 비용 계산
     */
    public int resolveEnergyCost(ChatMode chatMode, User user) {
        return chatMode.getEnergyCost(
            Boolean.TRUE.equals(user.getBoostMode()),
            user.isSubscriber()
        );
    }

    /**
     * 부스트 모드 상태 요약 (프론트엔드용)
     */
    public BoostModeInfo getInfo(User user, ChatMode chatMode) {
        boolean boost = Boolean.TRUE.equals(user.getBoostMode());
        boolean subscriber = user.isSubscriber();
        int cost = resolveEnergyCost(chatMode, user);
        String model = boost ? "Pro" : "Standard";

        return new BoostModeInfo(boost, subscriber, cost, model);
    }

    public record BoostModeInfo(
        boolean boostEnabled,
        boolean isSubscriber,
        int energyCost,
        String modelTier
    ) {}
}