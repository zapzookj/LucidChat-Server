package com.spring.aichat.controller.admin;

import com.spring.aichat.dto.admin.promptlab.PromptLabDtos.*;
import com.spring.aichat.service.prompt.fragment.PromptShadowComparator;
import com.spring.aichat.service.promptlab.PromptLabAdminService;
import com.spring.aichat.service.promptlab.PromptLabGateJobs;
import com.spring.aichat.service.promptlab.PromptLabRuntime;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/**
 * [프롬프트 실험실 · docs/67 · stage1 spec §6] 어드민 API. {@code /api/v1/admin/**}는 SecurityConfig에서 ROLE_ADMIN으로 막혀 있다.
 * 쓰기(PUT live·revert·clear·reload)는 추가로 env 허용 목록 {@code app.admin.prompt-publishers}(PROMPT_LAB_PUBLISHERS)만 → 403.
 * 낙관적 잠금·게이트 토큰은 본문에 싣는다(CORS 허용 헤더 고정). 오류 본문은 {@link AdminPromptLabExceptionHandler}.
 *
 * <pre>
 * GET  /defaults?mode=                 블록 목록·잠금·기본 템플릿·조건 축·변수·칸 기본 실효값과 출처·기반 해시
 * GET  /live?mode=                     라이브 버전·설정·저장자·사유·시각·강등·코드 기본 변경 블록·감시 경보·발행 권한
 * GET  /versions?mode=&page=&size=     버전 이력(최신순)        GET /versions/{id}  버전 상세(설정·기반 해시)
 * POST /validate  {mode, config}       정적 검증(오류·경고, 라이브 대비 차이)
 * POST /gate      {mode, config}       202 + GateJob(비동기 — 정적 검증·잠금 블록 1회·표본 방 dry-run·핑·실제 시험 → PASSED면 result.gateToken 10분)
 * GET  /gate/{jobId}                   GateJob 진행·결과(404 없음·만료 15분, 403 다른 관리자)
 * POST /gate/{jobId}/cancel            취소(best-effort — 다음 단계·호출 전에 멈춤)
 * PUT  /live      {mode, baseVersion, config, reason, gateToken}   저장(발행자) — 409 낡은 base · 400 게이트·사유·검증
 * POST /revert    {mode, versionId, baseVersion, reason}           되돌리기(발행자)
 * POST /clear     {mode, baseVersion, reason}                      해제 = 운영 코드 경로(발행자)
 * POST /reload    {mode}                                           DB에서 다시 읽기(발행자, 일시 DB 오류로 강등하지 않음)
 * POST /preview   {mode, roomId, slot, config?, opening?, speakerId?}   읽기 전용 조립 미리보기(닉네임·페르소나 가림, 감사)
 * POST /test      {mode, roomId, slot, config?, message, stage?, opening?, speakerId?}  1턴 실제 호출(폴백 없음, 분당 5회, 감사)
 * GET  /metrics?mode=&versionNo=       칸별 지표 + 직전 버전 같은 요일·시간대 기준선 + 상태
 * GET  /status                         런타임·서킷·Claude 쿨다운·실행 기록 큐 상태
 * GET  /shadow · POST /shadow?enabled= 0d 섀도 대조(쓰기는 발행자 전용 + 감사)
 * </pre>
 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/admin/prompt-lab")
public class AdminPromptLabController {

    private final PromptShadowComparator shadow;
    private final PromptLabAdminService service;

    @GetMapping("/shadow")
    public Map<String, Object> shadow() {
        return shadow.snapshot();
    }

    /** [1단계 수리 · 리뷰 하-7] 오라클 대체 안전망을 바꾸는 운영 쓰기 — 발행자 전용 + 감사(PROMPT_LAB_SHADOW_TOGGLE). */
    @PostMapping("/shadow")
    public Map<String, Object> setShadow(@RequestParam boolean enabled, Authentication auth) {
        return service.setShadow(enabled, auth.getName());
    }

    @GetMapping("/defaults")
    public DefaultsResponse defaults(@RequestParam String mode) {
        return service.defaults(mode);
    }

    @GetMapping("/live")
    public LiveResponse live(@RequestParam String mode, Authentication auth) {
        return service.live(mode, auth.getName());
    }

    @GetMapping("/versions")
    public Page<VersionSummary> versions(@RequestParam String mode, @RequestParam(defaultValue = "0") int page,
                                         @RequestParam(defaultValue = "20") int size) {
        return service.versions(mode, page, size);
    }

    @GetMapping("/versions/{id}")
    public VersionDetail version(@PathVariable long id) {
        return service.version(id);
    }

    @PostMapping("/validate")
    public ValidateResponse validate(@RequestBody ConfigRequest req) {
        return service.validate(req.mode(), req.config());
    }

    /** [2단계] 비동기 — 202 + 작업. 화면은 GET /gate/{jobId}를 폴링한다. LLM 없이 끝나는 검사 실패는 바로 400, 대기열 가득 429. */
    @PostMapping("/gate")
    public ResponseEntity<PromptLabGateJobs.GateJob> gate(@RequestBody ConfigRequest req, Authentication auth) {
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(service.gate(req.mode(), req.config(), auth.getName()));
    }

    @GetMapping("/gate/{jobId}")
    public PromptLabGateJobs.GateJob gateJob(@PathVariable String jobId, Authentication auth) {
        return service.gateJob(jobId, auth.getName());
    }

    @PostMapping("/gate/{jobId}/cancel")
    public PromptLabGateJobs.GateJob cancelGate(@PathVariable String jobId, Authentication auth) {
        return service.cancelGate(jobId, auth.getName());
    }

    @PutMapping("/live")
    public PublishResponse publish(@RequestBody PublishRequest req, Authentication auth) {
        return service.publish(req, auth.getName());
    }

    @PostMapping("/revert")
    public PublishResponse revert(@RequestBody RevertRequest req, Authentication auth) {
        return service.revert(req, auth.getName());
    }

    @PostMapping("/clear")
    public PublishResponse clear(@RequestBody ClearRequest req, Authentication auth) {
        return service.clear(req, auth.getName());
    }

    @PostMapping("/reload")
    public PromptLabRuntime.ModeStatus reload(@RequestBody ReloadRequest req, Authentication auth) {
        return service.reload(req.mode(), auth.getName());
    }

    @PostMapping("/preview")
    public PreviewResponse preview(@RequestBody PreviewRequest req, Authentication auth) {
        return service.preview(req, auth.getName());
    }

    @PostMapping("/test")
    public TestResponse test(@RequestBody TestRequest req, Authentication auth) {
        return service.test(req, auth.getName());
    }

    @GetMapping("/metrics")
    public MetricsResponse metrics(@RequestParam String mode, @RequestParam(required = false) Integer versionNo) {
        return service.metrics(mode, versionNo);
    }

    @GetMapping("/status")
    public StatusResponse status() {
        return service.status();
    }
}
