package com.spring.aichat.external;

import com.spring.aichat.config.ClaudeConsoleProperties;
import com.spring.aichat.external.ClaudeChatStreamClient.ClaudeCall;

/** [프롬프트 실험실 1c 테스트] 다른 패키지 테스트가 쿨다운 상태를 만들 수 있게 package-private 메서드를 연다(네트워크 없음). */
public final class ClaudeCooldownKeyTestAccess {

    private ClaudeCooldownKeyTestAccess() {}

    public static ClaudeConsoleProperties props() {
        return ClaudeCooldownKeyTest.PROPS;
    }

    /** 운영 경로의 스트림 실패 분류(30초 모델 쿨다운)를 그 칸 키에 건다. */
    public static void coolDown(ClaudeChatStreamClient c, ClaudeCall call) {
        c.classifyFailure(new RuntimeException("reset"), call.model(), call.cooldownKey());
    }
}
