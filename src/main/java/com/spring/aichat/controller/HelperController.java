package com.spring.aichat.controller;

import com.spring.aichat.exception.RateLimitException;
import com.spring.aichat.security.ApiRateLimiter;
import com.spring.aichat.service.helper.HelperChatService;
import com.spring.aichat.service.helper.HelperStatsService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.List;
import java.util.Map;

/**
 * 로비 도우미(노아) — docs/69 §3-3·§9-2. <b>전부 인증 필요</b>(게스트에게 열지 않는다는 확정 — SecurityConfig·
 * GuestBrowseRateLimitFilter 무변경, §6-5).
 *
 * <ul>
 *   <li>GET  /api/v1/helper/session — 사용 가능 여부·남은 횟수·현재 세션 마지막 30개 복원</li>
 *   <li>POST /api/v1/helper/messages/stream — SSE (quota·emotion·status·text·block·done·error)</li>
 *   <li>POST /api/v1/helper/session/reset — 새 대화(↺). 기록은 TTL까지 보존</li>
 *   <li>POST /api/v1/helper/events — FE 계측(이름만 센다, best-effort)</li>
 * </ul>
 * 답변 신고(D-17)는 기존 {@code POST /api/v1/support/reports}를 그대로 쓴다(roomId null, logId=도우미 메시지 id, role=HELPER).
 */
@Slf4j
@RestController
@RequestMapping("/api/v1/helper")
@RequiredArgsConstructor
public class HelperController {

    private final HelperChatService helperChatService;
    private final HelperStatsService statsService;
    private final ApiRateLimiter rateLimiter;

    public record MessageRequest(String message, String intent, String context) {}

    public record EventsRequest(List<String> events) {}

    @GetMapping("/session")
    public Map<String, Object> session(Authentication authentication) {
        return helperChatService.getSession(authentication.getName());
    }

    @PostMapping("/session/reset")
    public Map<String, Object> reset(Authentication authentication) {
        return helperChatService.resetSession(authentication.getName());
    }

    /** 요청 스레드는 Redis 레이트리밋만 — JPA·LLM은 워커에서(OSIV 커넥션 점유 회피). */
    @PostMapping(value = "/messages/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter stream(@RequestBody MessageRequest request, Authentication authentication) {
        if (rateLimiter.isRateLimited("helper_send", authentication.getName(), 1, 3)) {
            throw new RateLimitException("요청이 너무 빠릅니다.", 3);
        }
        // 타임아웃은 턴 최악 소요(새 호출 시작 마감 90s + 호출 1회 최악 60s = 150s)보다 길게. 콜백은 서비스의 Sse가 건다.
        SseEmitter emitter = new SseEmitter(HelperChatService.SSE_TIMEOUT_MS);
        helperChatService.stream(authentication.getName(), request.message(), request.intent(), request.context(), emitter);
        return emitter;
    }

    @PostMapping("/events")
    public Map<String, Object> events(@RequestBody EventsRequest request, Authentication authentication) {
        // 계측 부풀리기 방지 — 1분 30회(한 번에 최대 50개라 정상 사용엔 넉넉하다)
        if (rateLimiter.isRateLimited("helper_events", authentication.getName(), 30, 60)) {
            return Map.of("accepted", 0);
        }
        return Map.of("accepted", statsService.recordClientEvents(request == null ? null : request.events()));
    }
}
