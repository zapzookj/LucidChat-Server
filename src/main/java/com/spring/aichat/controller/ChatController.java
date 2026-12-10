package com.spring.aichat.controller;

import com.spring.aichat.domain.chat.ChatLogDocument;
import com.spring.aichat.domain.chat.ChatLogMongoRepository;
import com.spring.aichat.dto.chat.ChatLogResponse;
import com.spring.aichat.dto.chat.ChatRoomInfoResponse;
import com.spring.aichat.dto.chat.RateChatLogRequest;
import com.spring.aichat.dto.chat.SendChatRequest;
import com.spring.aichat.exception.RateLimitException;
import com.spring.aichat.security.ApiRateLimiter;
import com.spring.aichat.service.ChatService;
import com.spring.aichat.service.stream.ChatStreamService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 채팅 컨트롤러
 *
 * [Bug #4 Fix] 레거시 REST sendRestful() 엔드포인트 제거.
 *   모든 채팅 메시지 전송은 SSE 스트리밍(/messages/stream)으로 통합.
 *
 * [Bug #3 Fix] 채팅방 단위 시크릿 모드 / 페르소나 API 추가.
 */
@RestController
@RequiredArgsConstructor
@Slf4j
@RequestMapping("/api/v1/chat")
public class ChatController {

    private final ChatService chatService;
    private final ChatStreamService chatStreamService;
    private final ChatLogMongoRepository chatLogRepository;
    private final ApiRateLimiter rateLimiter;

    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
    //  SSE 스트리밍 메시지 전송 (유일한 채팅 경로)
    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━

    @PreAuthorize("@authGuard.checkRoomOwnership(#roomId, principal.subject)")
    @PostMapping(value = "/rooms/{roomId}/messages/stream",
        produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter sendStream(
        @PathVariable Long roomId,
        @RequestBody @Valid SendChatRequest request,
        Authentication authentication
    ) {
        if (rateLimiter.checkChatSend(authentication.getName())) {
            throw new RateLimitException("요청이 너무 빠릅니다.", 3);
        }

        // [Phase6/Tier4 / H-18] SSE timeout = LLM timeout(120s) + 30s buffer.
        //   동일 timeout 시 LLM이 119초 응답에도 SSE 만료로 클라이언트 timeout 발생.
        SseEmitter emitter = new SseEmitter(150_000L);
        emitter.onTimeout(() -> {
            log.warn("⏱️ [SSE] Emitter timeout: roomId={}", roomId);
            emitter.complete();
        });
        emitter.onError(ex ->
            log.warn("⚠️ [SSE] Emitter error: roomId={} | {}", roomId, ex.getMessage())
        );

        chatStreamService.sendMessageStream(roomId, request.message(), emitter);
        return emitter;
    }

    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
    //  채팅방 관리
    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━

    @GetMapping("/rooms/{roomId}/logs")
    @PreAuthorize("@authGuard.checkRoomOwnership(#roomId, principal.subject)")
    public Page<ChatLogResponse> getLogs(
        @PathVariable Long roomId,
        @RequestParam(defaultValue = "0") int page,
        @RequestParam(defaultValue = "50") int size
    ) {
        PageRequest pageable = PageRequest.of(page, size, Sort.by(Sort.Direction.DESC, "createdAt"));
        Page<ChatLogDocument> logs = chatLogRepository.findByRoomIdAndHiddenFalse(roomId, pageable);
        // [2026-08-04 폴리싱] 방 내 절대 서수(1-based, 오래된 순) 동봉 — DESC 정렬이므로
        // ordinal = total - (page*size + i). 씬 일러 turnIndex 매핑 키(히스토리 클릭→씬 점프).
        long total = logs.getTotalElements();
        long offset = (long) page * size;
        List<ChatLogResponse> content = new ArrayList<>();
        List<ChatLogDocument> docs = logs.getContent();
        for (int i = 0; i < docs.size(); i++) {
            content.add(toDto(docs.get(i), total - offset - i));
        }
        return new org.springframework.data.domain.PageImpl<>(content, pageable, total);
    }

    @PostMapping("/rooms/{roomId}/init")
    @PreAuthorize("@authGuard.checkRoomOwnership(#roomId, principal.subject)")
    public void init(@PathVariable Long roomId, Authentication authentication) {
        if (rateLimiter.checkChatInit(authentication.getName())) {
            throw new RateLimitException("초기화 요청이 너무 빠릅니다.", 5);
        }
        chatService.initializeChatRoom(roomId);
    }

    @PreAuthorize("@authGuard.checkRoomOwnership(#roomId, principal.subject)")
    @GetMapping("/rooms/{roomId}")
    public ChatRoomInfoResponse getRoomInfo(@PathVariable Long roomId) {
        return chatService.getChatRoomInfo(roomId);
    }

    @PreAuthorize("@authGuard.checkRoomOwnership(#roomId, principal.subject)")
    @DeleteMapping("/rooms/{roomId}")
    public void deleteRoom(@PathVariable Long roomId) {
        chatService.deleteChatRoom(roomId);
    }

    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
    //  [Bug #3 Fix] 채팅방 단위 설정 (시크릿 모드 / 페르소나)
    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━

    /**
     * [2026-09-11] 자유 방에 현재 프로필을 다시 적용 (대화 기록은 보존).
     * 스토리 방은 시작 시점 고정이라 400.
     */
    @PostMapping("/rooms/{roomId}/persona/refresh")
    @PreAuthorize("@authGuard.checkRoomOwnership(#roomId, principal.subject)")
    public ChatRoomInfoResponse refreshRoomPersona(@PathVariable Long roomId) {
        chatService.refreshRoomPersona(roomId);
        return chatService.getChatRoomInfo(roomId);
    }

    /**
     * 채팅방 시크릿 모드 토글
     *
     * Body: { "enabled": true }
     *
     * enabled=true: SecretModeService로 패스/해금/구독 검증
     * enabled=false: 즉시 비활성화
     */
    @PatchMapping("/rooms/{roomId}/secret-mode")
    @PreAuthorize("@authGuard.checkRoomOwnership(#roomId, principal.subject)")
    public ResponseEntity<Map<String, Object>> toggleRoomSecretMode(
        @PathVariable Long roomId,
        @RequestBody Map<String, Boolean> body,
        Authentication authentication
    ) {
        boolean enabled = Boolean.TRUE.equals(body.get("enabled"));
        chatService.toggleRoomSecretMode(roomId, enabled, authentication.getName());
        return ResponseEntity.ok(Map.of("secretModeActive", enabled));
    }

    // [블록 B] PATCH /rooms/{id}/persona 제거 — 방 단위 자유텍스트 편집은 '중도 교체 불가'
    // 원칙과 충돌하고 구 스탯 잔존 유령 버그의 원인이었다. 페르소나는 프로필 API로 일원화.

    // ━━━ [Phase 5.1] 유저 평가 (RLHF) ━━━

    @PreAuthorize("@authGuard.checkRoomOwnership(#roomId, principal.subject)")
    @PatchMapping("/rooms/{roomId}/logs/{logId}/rate")
    public Map<String, String> rateChatLog(
        @PathVariable Long roomId, @PathVariable String logId,
        @RequestBody @Valid RateChatLogRequest request
    ) {
        String updatedRating = chatService.rateChatLog(logId, roomId, request.rating(), request.dislikeReason());
        Map<String, String> result = new HashMap<>();
        result.put("rating", updatedRating != null ? updatedRating : "");
        return result;
    }

    // ━━━ [Phase 5.1] 단건 메시지 삭제 ━━━

    @PreAuthorize("@authGuard.checkRoomOwnership(#roomId, principal.subject)")
    @DeleteMapping("/rooms/{roomId}/logs/{logId}")
    public void deleteSingleLog(@PathVariable Long roomId, @PathVariable String logId) {
        chatService.deleteSingleChatLog(logId, roomId);
    }

    // ━━━ [Phase 5.5-IT] 속마음 해금 ━━━

    @PreAuthorize("@authGuard.checkRoomOwnership(#roomId, principal.subject)")
    @PostMapping("/rooms/{roomId}/logs/{logId}/unlock-thought")
    public Map<String, Object> unlockInnerThought(
        @PathVariable Long roomId, @PathVariable String logId,
        Authentication authentication
    ) {
        String innerThought = chatService.unlockInnerThought(logId, roomId, authentication.getName());
        Map<String, Object> result = new HashMap<>();
        result.put("innerThought", innerThought);
        result.put("energyCost", 1);
        return result;
    }

    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━

    private ChatLogResponse toDto(ChatLogDocument doc, long ordinal) {
        String visibleInnerThought = doc.isThoughtUnlocked() ? doc.getInnerThought() : null;
        return new ChatLogResponse(
            doc.getId(), doc.getRole(), doc.getRawContent(), doc.getCleanContent(),
            doc.getEmotionTag(), doc.getCreatedAt(), doc.getRating(), doc.getDislikeReason(),
            doc.hasInnerThought(), visibleInnerThought, doc.isThoughtUnlocked(),
            doc.getScenesJson(), doc.getDialogueOptionsJson(), ordinal, doc.isImported(),
            // [docs/70 M-15] 시크릿 축은 싣지 않는다 — 이 조회는 방의 시크릿 상태를 확인하지 않는다.
            com.spring.aichat.domain.chat.TurnStatDelta.withoutSecret(doc.getStatDeltas()));
    }

    // [2026-09-11] RoomPersonaRequest 제거 — 짝이 되는 PATCH /rooms/{id}/persona가
    //   블록 B에서 빠진 뒤 아무도 안 쓰던 DTO. 페르소나 갱신은 persona/refresh(프로필 재적용)로만.
}