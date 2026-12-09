package com.spring.aichat.service.helper;

/** 도우미를 지금 쓸 수 없음(Redis 장애·모델 장애·전역 상한) → SSE error HELPER_UNAVAILABLE, 횟수 차감 없음. */
public class HelperUnavailableException extends RuntimeException {
    public HelperUnavailableException(String message) {
        super(message);
    }

    public HelperUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
