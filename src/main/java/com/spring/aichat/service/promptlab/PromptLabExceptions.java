package com.spring.aichat.service.promptlab;

import com.spring.aichat.exception.BusinessException;
import com.spring.aichat.exception.ErrorCode;

/** [프롬프트 실험실 1a] 버전 서비스 예외 — 1c 컨트롤러가 본문(현재 라이브 번호·검증 결과)을 응답에 싣는다. */
public final class PromptLabExceptions {

    private PromptLabExceptions() {}

    /** baseVersion ≠ 현재 라이브 → 409. */
    public static class Conflict extends BusinessException {
        private final String mode;
        private final int baseVersion;
        private final int currentLiveVersion;

        public Conflict(String mode, int baseVersion, int currentLiveVersion) {
            super(ErrorCode.PROMPT_LAB_VERSION_CONFLICT, "그사이 " + mode + " v" + currentLiveVersion
                + "이(가) 저장됐다(요청 기반 v" + baseVersion + ") — 비교 후 다시 저장");
            this.mode = mode;
            this.baseVersion = baseVersion;
            this.currentLiveVersion = currentLiveVersion;
        }

        public int currentLiveVersion() {
            return currentLiveVersion;
        }

        public String mode() {
            return mode;
        }

        public int baseVersion() {
            return baseVersion;
        }
    }

    /** 정적 검증 실패 → 400(본문 details.errors·warnings). */
    public static class Invalid extends BusinessException {
        private final transient PromptLabValidator.Result result;

        public Invalid(PromptLabValidator.Result result) {
            super(ErrorCode.PROMPT_LAB_INVALID_CONFIG, "프롬프트 실험실 설정 검증 실패: " + result.summary());
            this.result = result;
        }

        public PromptLabValidator.Result result() {
            return result;
        }
    }

    /** [1c] 게이트 토큰 문제 → 400. {@code reason} = MISSING | EXPIRED | MISMATCH. */
    public static class GateRequired extends BusinessException {
        public static final String MISSING = "MISSING";
        public static final String EXPIRED = "EXPIRED";
        public static final String MISMATCH = "MISMATCH";
        private final String reason;

        public GateRequired(String reason, String message) {
            super(ErrorCode.PROMPT_LAB_GATE_REQUIRED, message);
            this.reason = reason;
        }

        public String reason() {
            return reason;
        }
    }

    /** [1c] 발행 허용 목록 밖 → 403. */
    public static class NotPublisher extends BusinessException {
        public NotPublisher(String username) {
            super(ErrorCode.PROMPT_LAB_NOT_PUBLISHER, "라이브 저장·되돌리기·해제는 발행 허용 목록(PROMPT_LAB_PUBLISHERS)의 관리자만 할 수 있다: "
                + username);
        }
    }
}
