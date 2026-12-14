package com.spring.aichat.controller.admin;

import com.spring.aichat.service.llmroute.LlmRouteAdminService;
import com.spring.aichat.service.llmroute.LlmRouteAdminService.PingRequest;
import com.spring.aichat.service.llmroute.LlmRouteAdminService.RevertRequest;
import com.spring.aichat.service.llmroute.LlmRouteAdminService.SaveRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/**
 * [LLM 라우팅 · docs/74 §5] 어드민 API. {@code /api/v1/admin/**}는 SecurityConfig에서 ROLE_ADMIN.
 * 쓰기(PUT live·revert)는 프롬프트 실험실과 같은 발행자 목록({@code app.admin.prompt-publishers} = PROMPT_LAB_PUBLISHERS)만 → 403.
 *
 * <pre>
 * GET  /state                 호출 지점·코드 경로·라이브 순위·프로바이더 키 유무·24시간 집계·발행 권한
 * GET  /versions              변경 이력(최신 50)
 * POST /validate {config}     정적 검증만
 * POST /ping {provider, model, thinking?}   실제 호출 1회(운영 쿨다운·서킷을 건드리지 않는다)
 * PUT  /live {baseVersion, config, reason}  검증 → 새 경로 연결 시험 → 저장(발행자) — 400 검증·연결 / 409 낡은 base
 * POST /revert {versionId, baseVersion, reason}   그 버전 설정을 새 버전으로 다시 저장(발행자, versionId=0 → 전부 비우기)
 * </pre>
 * 오류 본문: {@code {"code","message","issues":[...]}}.
 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/admin/llm-routes")
public class AdminLlmRouteController {

    private final LlmRouteAdminService service;

    @GetMapping("/state")
    public Map<String, Object> state(Authentication auth) {
        return service.state(auth.getName());
    }

    @GetMapping("/versions")
    public Object versions() {
        return service.versions();
    }

    @PostMapping("/validate")
    public Map<String, Object> validate(@RequestBody SaveRequest req) {
        return service.validate(req.config());
    }

    @PostMapping("/ping")
    public Map<String, Object> ping(@RequestBody PingRequest req, Authentication auth) {
        return service.ping(req, auth.getName());
    }

    @PutMapping("/live")
    public ResponseEntity<Map<String, Object>> save(@RequestBody SaveRequest req, Authentication auth) {
        return service.save(req, auth.getName());
    }

    @PostMapping("/revert")
    public ResponseEntity<Map<String, Object>> revert(@RequestBody RevertRequest req, Authentication auth) {
        return service.revert(req, auth.getName());
    }
}
