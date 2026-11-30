package com.spring.aichat.controller.admin;

import com.spring.aichat.dto.admin.promptlab.PromptLabDtos.PublishRequest;
import com.spring.aichat.exception.BusinessException;
import com.spring.aichat.exception.ErrorCode;
import com.spring.aichat.exception.GlobalExceptionHandler;
import com.spring.aichat.exception.RateLimitException;
import com.spring.aichat.service.prompt.fragment.PromptShadowComparator;
import com.spring.aichat.service.promptlab.PromptLabAdminService;
import com.spring.aichat.service.promptlab.PromptLabExceptions;
import com.spring.aichat.service.promptlab.PromptLabGate;
import com.spring.aichat.service.promptlab.PromptLabGateJobs;
import com.spring.aichat.service.promptlab.PromptLabValidator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * [프롬프트 실험실 1c] HTTP 매핑 — 409 본문의 현재 라이브 번호, 400의 이슈 목록·게이트 사유, 403 발행자, 429 레이트리밋,
 * 본문의 baseVersion·gateToken이 서비스로 그대로 가는지(커스텀 헤더 없음), 0d 섀도 엔드포인트 유지.
 */
class AdminPromptLabControllerTest {

    private final PromptLabAdminService service = mock(PromptLabAdminService.class);
    private final PromptShadowComparator shadow = mock(PromptShadowComparator.class);
    private MockMvc mvc;
    private final TestingAuthenticationToken boss = new TestingAuthenticationToken("boss", null, "ROLE_ADMIN");

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.standaloneSetup(new AdminPromptLabController(shadow, service))
            .setControllerAdvice(new AdminPromptLabExceptionHandler(), new GlobalExceptionHandler())
            .build();
    }

    private static final String PUT_BODY = "{\"mode\":\"FREE\",\"baseVersion\":2,\"config\":{\"blocks\":{}},"
        + "\"reason\":\"충분히 긴 사유\",\"gateToken\":\"tok-1\"}";

    @Test
    void stale409_carriesCurrentLiveVersion() throws Exception {
        when(service.publish(any(), eq("boss"))).thenThrow(new PromptLabExceptions.Conflict("FREE", 2, 5));
        mvc.perform(put("/api/v1/admin/prompt-lab/live").principal(boss).contentType(MediaType.APPLICATION_JSON).content(PUT_BODY))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("PROMPT_LAB_VERSION_CONFLICT"))
            .andExpect(jsonPath("$.details.currentLiveVersion").value(5))
            .andExpect(jsonPath("$.details.baseVersion").value(2))
            .andExpect(jsonPath("$.path").value("/api/v1/admin/prompt-lab/live"));
        verify(service).publish(argThat((PublishRequest r) -> r.baseVersion() == 2 && "tok-1".equals(r.gateToken())
            && r.config().has("blocks")), eq("boss"));
    }

    @Test
    void invalid400_carriesIssues_gate400_carriesReason_403_429() throws Exception {
        when(service.publish(any(), anyString())).thenThrow(new PromptLabExceptions.Invalid(new PromptLabValidator.Result(
            List.of(new PromptLabValidator.Issue("ERROR", "LOCKED_BLOCK", "block:v1.output_format", "잠금")), List.of())));
        mvc.perform(put("/api/v1/admin/prompt-lab/live").principal(boss).contentType(MediaType.APPLICATION_JSON).content(PUT_BODY))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("PROMPT_LAB_INVALID_CONFIG"))
            .andExpect(jsonPath("$.details.errors[0].code").value("LOCKED_BLOCK"))
            .andExpect(jsonPath("$.details.errors[0].target").value("block:v1.output_format"));

        reset(service);
        when(service.publish(any(), anyString())).thenThrow(
            new PromptLabExceptions.GateRequired(PromptLabExceptions.GateRequired.EXPIRED, "만료"));
        mvc.perform(put("/api/v1/admin/prompt-lab/live").principal(boss).contentType(MediaType.APPLICATION_JSON).content(PUT_BODY))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("PROMPT_LAB_GATE_REQUIRED"))
            .andExpect(jsonPath("$.details.gate").value("EXPIRED"));

        when(service.clear(any(), anyString())).thenThrow(new PromptLabExceptions.NotPublisher("boss"));
        mvc.perform(post("/api/v1/admin/prompt-lab/clear").principal(boss).contentType(MediaType.APPLICATION_JSON)
                .content("{\"mode\":\"FREE\",\"baseVersion\":1,\"reason\":\"해제합니다요\"}"))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value("PROMPT_LAB_NOT_PUBLISHER"));

        when(service.test(any(), anyString())).thenThrow(new RateLimitException("분당 5회", 60));
        mvc.perform(post("/api/v1/admin/prompt-lab/test").principal(boss).contentType(MediaType.APPLICATION_JSON)
                .content("{\"mode\":\"FREE\",\"roomId\":1,\"slot\":\"NORMAL\",\"message\":\"hi\"}"))
            .andExpect(status().isTooManyRequests())
            .andExpect(header().string("Retry-After", "60"));
    }

    private static PromptLabGateJobs.GateJob job(String status) {
        List<PromptLabGateJobs.GateStep> steps = PromptLabGate.STEPS.entrySet().stream()
            .map(e -> new PromptLabGateJobs.GateStep(e.getKey(), e.getValue(), PromptLabGateJobs.STEP_PENDING, null, null, null))
            .toList();
        return new PromptLabGateJobs.GateJob("job-1", "FREE", "hash1", status, null, null, 0, 9, steps, null, null, null, null, null);
    }

    /** [2단계] 비동기 게이트 — POST 202 + 작업, GET 조회(404·403), 취소, 즉시 400·429는 그대로. */
    @Test
    void gate_isAsync202_pollAndCancel_404_403() throws Exception {
        when(service.gate(eq("FREE"), any(), eq("boss"))).thenReturn(job(PromptLabGateJobs.QUEUED));
        mvc.perform(post("/api/v1/admin/prompt-lab/gate").principal(boss).contentType(MediaType.APPLICATION_JSON)
                .content("{\"mode\":\"FREE\",\"config\":{\"blocks\":{}}}"))
            .andExpect(status().isAccepted())
            .andExpect(jsonPath("$.jobId").value("job-1"))
            .andExpect(jsonPath("$.status").value("QUEUED"))
            .andExpect(jsonPath("$.stepCount").value(9))
            .andExpect(jsonPath("$.steps[1].key").value("static"))
            .andExpect(jsonPath("$.steps[1].label").value("정적 검증"))
            .andExpect(jsonPath("$.steps[1].state").value("PENDING"));

        when(service.gateJob("job-1", "boss")).thenReturn(job(PromptLabGateJobs.RUNNING));
        mvc.perform(get("/api/v1/admin/prompt-lab/gate/job-1").principal(boss))
            .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("RUNNING"));
        when(service.cancelGate("job-1", "boss")).thenReturn(job(PromptLabGateJobs.CANCELLED));
        mvc.perform(post("/api/v1/admin/prompt-lab/gate/job-1/cancel").principal(boss))
            .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CANCELLED"));

        when(service.gateJob("gone", "boss")).thenThrow(new BusinessException(ErrorCode.NOT_FOUND, "없음"));
        mvc.perform(get("/api/v1/admin/prompt-lab/gate/gone").principal(boss)).andExpect(status().isNotFound());
        when(service.gateJob("theirs", "boss")).thenThrow(new BusinessException(ErrorCode.FORBIDDEN, "남의 것"));
        mvc.perform(get("/api/v1/admin/prompt-lab/gate/theirs").principal(boss)).andExpect(status().isForbidden());

        when(service.gate(eq("THEATER_BATCH"), any(), eq("boss"))).thenThrow(new BusinessException(ErrorCode.BAD_REQUEST, "3단계"));
        mvc.perform(post("/api/v1/admin/prompt-lab/gate").principal(boss).contentType(MediaType.APPLICATION_JSON)
                .content("{\"mode\":\"THEATER_BATCH\",\"config\":{}}"))
            .andExpect(status().isBadRequest());
        when(service.gate(eq("STORY"), any(), eq("boss"))).thenThrow(new RateLimitException("대기열 가득", 30));
        mvc.perform(post("/api/v1/admin/prompt-lab/gate").principal(boss).contentType(MediaType.APPLICATION_JSON)
                .content("{\"mode\":\"STORY\",\"config\":{}}"))
            .andExpect(status().isTooManyRequests()).andExpect(header().string("Retry-After", "30"));
    }

    @Test
    void shadowEndpointsKept() throws Exception {
        when(shadow.snapshot()).thenReturn(java.util.Map.of("enabled", true));
        mvc.perform(get("/api/v1/admin/prompt-lab/shadow").principal(boss)).andExpect(status().isOk())
            .andExpect(jsonPath("$.enabled").value(true));

        // [1단계 수리 · 리뷰 하-7] 쓰기는 서비스(발행자 확인 + 감사)를 거친다 — 섀도 빈을 직접 바꾸지 않는다
        when(service.setShadow(false, "boss")).thenReturn(java.util.Map.of("enabled", false));
        mvc.perform(post("/api/v1/admin/prompt-lab/shadow").param("enabled", "false").principal(boss)).andExpect(status().isOk())
            .andExpect(jsonPath("$.enabled").value(false));
        verify(service).setShadow(false, "boss");
        verify(shadow, never()).setEnabled(anyBoolean());
        when(service.setShadow(true, "boss")).thenThrow(new PromptLabExceptions.NotPublisher("boss"));
        mvc.perform(post("/api/v1/admin/prompt-lab/shadow").param("enabled", "true").principal(boss))
            .andExpect(status().isForbidden());
    }
}
