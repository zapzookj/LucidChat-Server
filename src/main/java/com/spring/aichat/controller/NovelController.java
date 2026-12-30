package com.spring.aichat.controller;

import com.spring.aichat.dto.novel.NovelDtos.*;
import com.spring.aichat.exception.RateLimitException;
import com.spring.aichat.security.ApiRateLimiter;
import com.spring.aichat.service.novel.NovelService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.List;

/**
 * [docs/76] 이야기 API. {@code novel.enabled}가 꺼져 있으면 전부 404. 소유권은 서비스가 확인한다(남의 것은 404).
 *
 * <pre>
 * GET  /worlds                 고를 수 있는 세계관과 인물
 * POST /draft/heroes           주인공 후보 3명
 * POST /draft/enrich           스토리 라인에 살 붙이기
 * POST /draft/pitches          이야기 3개 제안
 * GET  /                       내 이야기 목록
 * POST /                       이야기 짜기 시작 → {id}
 * GET  /{id}                   이야기(만드는 중이면 진행 상황)
 * POST /{id}/retry             짜기 실패 뒤 다시
 * DELETE /{id}
 * POST /{id}/next?from=n       n장을 닫고 다음 장 열기(먼저 써야 할 글이 있으면 rewrite=RUNNING, 장은 안 열림)
 * POST /{id}/rewind            {chapter, keepCopy}
 * GET  /{id}/roles             데려갈 수 있는 사람(페르소나·작품에 적힌 사람)
 * POST /{id}/hint              {episodeKey, as, weight, seen} → 거기 있는 까닭 3개 | 등장인물의 속사정
 * POST /{id}/made              열린 장에 내 장면 만들기 {after, say, size, who[], place | spot, name}
 * PUT·DELETE /{id}/made/{key}  들어가기 전까지 고치기·지우기
 * POST /{id}/scenes            {episodeKey, as, weight, reason} | {episodeKey, door}(원작의 '나'로 읽는 이야기)
 * GET  /scenes/{sid}
 * POST /scenes/{sid}/turn      SSE: beat* → done | error. text가 비면 첫 장면
 * POST /scenes/{sid}/finish    장면 끝 정리(result)
 * POST /scenes/{sid}/keep      이야기에 남기기
 * DELETE /scenes/{sid}         없던 일로 하기·기록 지우기
 * </pre>
 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/novels")
public class NovelController {

    private final NovelService service;
    private final ApiRateLimiter limiter;

    @GetMapping("/worlds")
    public List<WorldPick> worlds(Authentication a) { return service.worlds(a.getName()); }

    @PostMapping("/draft/heroes")
    public Heroes heroes(@RequestBody DraftRequest q, Authentication a) {
        limit("novel_hero", a, 4, 30);
        return service.heroes(a.getName(), q);
    }

    @PostMapping("/draft/enrich")
    public Enriched enrich(@RequestBody DraftRequest q, Authentication a) {
        limit("novel_draft", a, 4, 30);
        return service.enrich(a.getName(), q);
    }

    @PostMapping("/draft/pitches")
    public Pitches pitches(@RequestBody DraftRequest q, Authentication a) {
        limit("novel_draft", a, 4, 30);
        return service.pitches(a.getName(), q);
    }

    @GetMapping
    public List<NovelCard> list(Authentication a) { return service.list(a.getName()); }

    @PostMapping
    public Created make(@RequestBody MakeRequest q, Authentication a) {
        limit("novel_make", a, 2, 60);
        return service.make(a.getName(), q);
    }

    @GetMapping("/{id}")
    public NovelView get(@PathVariable Long id, Authentication a) { return service.view(a.getName(), id); }

    @PostMapping("/{id}/retry")
    public NovelView retry(@PathVariable Long id, Authentication a) {
        limit("novel_make", a, 2, 60);
        return service.retryMake(a.getName(), id);
    }

    @DeleteMapping("/{id}")
    public void delete(@PathVariable Long id, Authentication a) { service.delete(a.getName(), id); }

    @PostMapping("/{id}/next")
    public NovelView next(@PathVariable Long id, @RequestParam int from, Authentication a) {
        limit("novel_step", a, 10, 10);
        return service.next(a.getName(), id, from);
    }

    @PostMapping("/{id}/rewind")
    public NovelView rewind(@PathVariable Long id, @RequestBody RewindRequest q, Authentication a) {
        limit("novel_step", a, 10, 10);
        return service.rewind(a.getName(), id, q);
    }

    @GetMapping("/{id}/roles")
    public RolesView roles(@PathVariable Long id, Authentication a) { return service.roles(a.getName(), id); }

    @PostMapping("/{id}/hint")
    public HintView hint(@PathVariable Long id, @RequestBody HintRequest q, Authentication a) {
        limit("novel_hint", a, 8, 30);
        return service.hint(a.getName(), id, q);
    }

    @PostMapping("/{id}/made")
    public NovelView made(@PathVariable Long id, @RequestBody MadeRequest q, Authentication a) {
        limit("novel_step", a, 10, 10);
        return service.make(a.getName(), id, q);
    }

    @PutMapping("/{id}/made/{key}")
    public NovelView remade(@PathVariable Long id, @PathVariable String key, @RequestBody MadeRequest q, Authentication a) {
        limit("novel_step", a, 10, 10);
        return service.remake(a.getName(), id, key, q);
    }

    @DeleteMapping("/{id}/made/{key}")
    public NovelView unmade(@PathVariable Long id, @PathVariable String key, Authentication a) {
        limit("novel_step", a, 10, 10);
        return service.unmake(a.getName(), id, key);
    }

    @PostMapping("/{id}/scenes")
    public SceneView start(@PathVariable Long id, @RequestBody SceneRequest q, Authentication a) {
        limit("novel_step", a, 10, 10);
        return service.start(a.getName(), id, q);
    }

    @GetMapping("/scenes/{sid}")
    public SceneView scene(@PathVariable Long sid, Authentication a) { return service.scene(a.getName(), sid); }

    @PostMapping(value = "/scenes/{sid}/turn", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter turn(@PathVariable Long sid, @RequestBody(required = false) TurnRequest q, Authentication a) {
        limit("novel_turn", a, 3, 5);
        SseEmitter out = new SseEmitter(130_000L);
        service.turn(a.getName(), sid, q == null ? null : q.text(), q == null ? null : q.turn(), out);
        return out;
    }

    @PostMapping("/scenes/{sid}/finish")
    public SceneView finish(@PathVariable Long sid, Authentication a) {
        limit("novel_step", a, 10, 10);
        return service.finish(a.getName(), sid);
    }

    @PostMapping("/scenes/{sid}/keep")
    public NovelView keep(@PathVariable Long sid, Authentication a) { return service.keep(a.getName(), sid); }

    @DeleteMapping("/scenes/{sid}")
    public NovelView drop(@PathVariable Long sid, Authentication a) { return service.drop(a.getName(), sid); }

    private void limit(String bucket, Authentication a, int max, int seconds) {
        if (limiter.isRateLimited(bucket, a.getName(), max, seconds)) throw new RateLimitException("요청이 너무 빠릅니다.", 3);
    }
}
