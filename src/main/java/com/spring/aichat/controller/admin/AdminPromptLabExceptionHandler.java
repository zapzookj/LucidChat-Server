package com.spring.aichat.controller.admin;

import com.spring.aichat.dto.admin.promptlab.PromptLabDtos.ErrorResponse;
import com.spring.aichat.exception.ErrorCode;
import com.spring.aichat.service.promptlab.PromptLabExceptions;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * [프롬프트 실험실 1c] 실험실 컨트롤러 전용 오류 본문 — 표준 {@code ApiErrorResponse} 필드에 {@code details}를 더한다.
 * 화면이 409에서 "그사이 vN 저장됨 — 비교"를, 400에서 블록·칸별 이슈와 게이트 재실행을 그릴 수 있게.
 *
 * <p>{@code GlobalExceptionHandler}의 BusinessException 핸들러보다 먼저 보도록 최우선 순서 — 범위는 이 컨트롤러로 한정한다.
 * 같은 ErrorCode는 GlobalExceptionHandler switch에도 매핑돼 있어(상태 코드 보증) 이 advice가 빠져도 500이 되지 않는다.
 */
@Order(Ordered.HIGHEST_PRECEDENCE)
@RestControllerAdvice(assignableTypes = AdminPromptLabController.class)
public class AdminPromptLabExceptionHandler {

    @ExceptionHandler(PromptLabExceptions.Conflict.class)
    public ResponseEntity<ErrorResponse> conflict(PromptLabExceptions.Conflict e, HttpServletRequest req) {
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("mode", e.mode());
        d.put("baseVersion", e.baseVersion());
        d.put("currentLiveVersion", e.currentLiveVersion());
        return body(409, e.getErrorCode(), e.getMessage(), req, d);
    }

    @ExceptionHandler(PromptLabExceptions.Invalid.class)
    public ResponseEntity<ErrorResponse> invalid(PromptLabExceptions.Invalid e, HttpServletRequest req) {
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("errors", e.result() == null ? java.util.List.of() : e.result().errors());
        d.put("warnings", e.result() == null ? java.util.List.of() : e.result().warnings());
        return body(400, e.getErrorCode(), e.getMessage(), req, d);
    }

    @ExceptionHandler(PromptLabExceptions.GateRequired.class)
    public ResponseEntity<ErrorResponse> gate(PromptLabExceptions.GateRequired e, HttpServletRequest req) {
        return body(400, e.getErrorCode(), e.getMessage(), req, Map.of("gate", e.reason()));
    }

    @ExceptionHandler(PromptLabExceptions.NotPublisher.class)
    public ResponseEntity<ErrorResponse> notPublisher(PromptLabExceptions.NotPublisher e, HttpServletRequest req) {
        return body(403, e.getErrorCode(), e.getMessage(), req, Map.of());
    }

    private static ResponseEntity<ErrorResponse> body(int status, ErrorCode code, String message, HttpServletRequest req,
                                                      Map<String, Object> details) {
        return ResponseEntity.status(status)
            .body(new ErrorResponse(LocalDateTime.now(), status, code, message, req.getRequestURI(), details));
    }
}
