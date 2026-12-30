package com.spring.aichat.service.promptlab;

import com.spring.aichat.domain.promptlab.PromptLabRun;
import com.spring.aichat.dto.theater.LlmSceneBatchOutput;
import com.spring.aichat.exception.ExternalApiException;
import com.spring.aichat.external.OpenRouterClient;
import com.spring.aichat.service.prompt.TheaterPromptAssembler;
import com.spring.aichat.service.promptlab.PromptLabConfig.EffectiveSlot;
import com.spring.aichat.service.theater.TheaterBatchGenerator;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.Map;
import java.util.function.Consumer;

/**
 * [프롬프트 실험실 3단계 · docs/67 §4] 극장 배치 생성 호출의 실험실 런타임 — {@code TheaterBatchGenerator}가 배치 1건마다 부른다.
 *
 * <ul>
 *   <li><b>스냅샷 1회</b>: 배치 시작에 라이브 스냅샷을 한 번 잡고 그 배치(폴백 포함)를 그 버전으로 끝낸다.</li>
 *   <li><b>설정 없음·킬 스위치</b>(스냅샷 null): 운영 코드 경로 그대로 — 코드 프롬프트(섀도 대조 포함)·리졸버 모델·4000·0.9·같은 트리거,
 *       예외·잘림 재시도까지 종전과 같다({@code TheaterBatchRequestIdentityTest}·{@code TheaterBatchGeneratorLabTest}).</li>
 *   <li><b>실험실 경로</b>: 칸 = 부스트 여부(NORMAL·BOOST — 시크릿 칸 없음, 극장 시크릿은 호출부 false 고정 그대로).
 *       모델 = {@code characterModelOverride}가 켜지고 칸 모델이 있으면 그것, 아니면 리졸버 결과(캐릭터 llm_model_name 우선).
 *       프롬프트 = 블록 설정이 있을 때만 블록 조립({@link TheaterLabPrompt}), 없으면 코드 프롬프트 문자열 그대로.</li>
 *   <li><b>배치 안전</b>(결정 4): 실험실 조립이 예외이거나, 실험실 호출이 실패(HTTP·네트워크)하거나, 응답이 {@link LlmSceneBatchOutput} 파싱·
 *       {@code validateBatch}를 통과하지 못하면 <b>코드 경로로 1회</b> 다시 만든다(코드 프롬프트 + 코드 모델·파라미터). 유저는 실험실 때문에
 *       배치를 잃지 않는다. 실험실 요청이 코드 요청과 같으면(효과 없는 설정) 재시도하지 않는다(종전과 같은 호출 수).
 *       실험실 4xx는 어떤 전역 장치(서킷·쿨다운)에도 세지 않는다 — 이 경로는 원래 서킷을 쓰지 않는다.</li>
 *   <li><b>기록</b>: 배치 1건 = 실행 기록 1행(kind LIVE, run_key = 방·막·챕터·배치). 캐시 HIT 서빙에서는 기록하지 않는다(이 클래스를
 *       부르지 않는다). 조기 경보는 실험실 시도 결과로 판정한다.</li>
 * </ul>
 */
@Slf4j
@Component
public class TheaterBatchLab {

    public static final String MODE = PromptLabCatalog.THEATER_BATCH;
    public static final String FALLBACK_ASSEMBLY = "lab_assembly";
    public static final String FALLBACK_VALIDATE = "lab_validate";

    private final PromptLabRuntime runtime;
    private final SlotCodeDefaults codeDefaults;
    private final PromptLabAssembler assembler;
    private final TheaterPromptAssembler theaterAssembler;
    private final PromptLabRunRecorder recorder;
    private final PromptLabEarlyWatch earlyWatch;

    @Autowired
    public TheaterBatchLab(PromptLabRuntime runtime, SlotCodeDefaults codeDefaults, PromptLabAssembler assembler,
                           TheaterPromptAssembler theaterAssembler, PromptLabRunRecorder recorder, PromptLabEarlyWatch earlyWatch) {
        this.runtime = runtime;
        this.codeDefaults = codeDefaults;
        this.assembler = assembler;
        this.theaterAssembler = theaterAssembler;
        this.recorder = recorder;
        this.earlyWatch = earlyWatch;
    }

    // ━━━━━━━━━━ 타입 ━━━━━━━━━━

    /** 배치 호출 1건의 요청값(OpenRouterClient.completeJson 인자 그대로). */
    public record Call(String model, String system, String user, int maxTokens, double temperature) {}

    /** 생성기가 돌려주는 호출 결과 — 파싱된 출력 + 응답 메타. */
    public record Invocation(LlmSceneBatchOutput output, OpenRouterClient.JsonCompletion completion) {}

    /** 생성기의 LLM 호출(+JSON 파싱). 파싱 실패는 {@link ParseFailed}로 던진다. */
    @FunctionalInterface
    public interface Invoker {
        Invocation invoke(Call call);
    }

    /** 응답 JSON 파싱 실패 — 메시지는 종전 "배치 JSON 파싱 실패: …" 그대로(생성기가 감싸는 문구도 같다). 응답 메타를 싣는다. */
    public static class ParseFailed extends ExternalApiException {
        private final transient OpenRouterClient.JsonCompletion completion;

        public ParseFailed(String message, OpenRouterClient.JsonCompletion completion) {
            super(message);
            this.completion = completion;
        }

        public OpenRouterClient.JsonCompletion completion() {
            return completion;
        }
    }

    /** 최종(코드 경로) 호출 실패 — 생성기가 원래 예외로 종전과 같은 "Theater 배치 생성에 실패했습니다: …"를 만든다. */
    public static final class InvokeFailed extends RuntimeException {
        private final Exception original;

        InvokeFailed(Exception original) {
            super(original.getMessage(), original, false, false);
            this.original = original;
        }

        public Exception original() {
            return original;
        }
    }

    /** 최종(코드 경로) 응답이 validateBatch를 통과하지 못함 — 생성기는 원래 예외를 그대로 던진다(종전: try 밖). */
    public static final class ValidationFailed extends RuntimeException {
        private final RuntimeException original;

        ValidationFailed(RuntimeException original) {
            super(original.getMessage(), original, false, false);
            this.original = original;
        }

        public RuntimeException original() {
            return original;
        }
    }

    /**
     * 배치 1건의 입력.
     *
     * @param codeSystem 운영 코드 경로 system 문자열(섀도 대조·최근 씬 기억 이음까지 끝난 것) — 설정 없음·폴백에 그대로 쓴다
     * @param codeModel  리졸버 결과(캐릭터 llm_model_name 우선)
     */
    public record Request(Long roomId, int act, int chapter, int batchId, boolean boost,
                          TheaterPromptAssembler.AssemblyContext ctx, String recentScenes, String codeSystem, String codeModel) {
        /** 실행 기록 키(극장은 채팅 logId가 없다). */
        public String runKey() {
            return runKey(roomId, act, chapter, batchId);
        }

        public static String runKey(Long roomId, int act, int chapter, int batchId) {
            return "room:" + roomId + "/a" + act + "/c" + chapter + "/b" + batchId;
        }
    }

    /**
     * 결과. {@code labVersion} = 이 배치를 실제로 만든 설정의 버전(0 = 운영 코드 경로 — 설정 없음·킬 스위치·폴백),
     * {@code liveVersion} = 배치 시작 때 잡은 라이브 버전(0 = 없음), {@code fallbackReason} = 실험실 → 코드 경로 재시도 사유(없으면 null),
     * {@code call} = 결과를 낸 요청.
     */
    public record Generated(LlmSceneBatchOutput output, OpenRouterClient.JsonCompletion completion, int labVersion,
                            int liveVersion, String slot, String fallbackReason, Call call) {}

    // ━━━━━━━━━━ 본체 ━━━━━━━━━━

    public static String slotOf(boolean boost) {
        return boost ? PromptLabCatalog.BOOST : PromptLabCatalog.NORMAL;
    }

    /** 운영 코드 경로 요청(설정 없음·폴백) — 종전 invokeLlm의 completeJson 인자 그대로. */
    public static Call codeCall(String codeModel, String codeSystem) {
        return new Call(codeModel, codeSystem, TheaterBatchGenerator.BATCH_TRIGGER, TheaterBatchGenerator.BATCH_MAX_TOKENS,
            TheaterBatchGenerator.BATCH_TEMPERATURE);
    }

    /**
     * 배치 1건. 최종 호출 실패는 {@link InvokeFailed}, 최종 응답 검증 실패는 {@link ValidationFailed}로 던진다
     * (생성기가 원래 예외로 풀어 종전과 같은 예외를 낸다).
     *
     * @param validator 생성기의 validateBatch(씬 없음이면 예외)
     */
    public Generated generate(Request req, Invoker invoker, Consumer<LlmSceneBatchOutput> validator) {
        long start = System.currentTimeMillis();
        String slot = slotOf(req.boost());
        Call code = codeCall(req.codeModel(), req.codeSystem());
        PromptLabRuntime.LiveSnapshot live = runtime == null ? null : runtime.snapshot(MODE);
        if (live == null || live.config() == null) return runCode(req, slot, 0, code, invoker, validator, null, start);

        int v = live.versionNo();
        Call lab;
        try {
            lab = labCall(live.config(), req, slot);
        } catch (Exception | LinkageError | StackOverflowError e) {   // 실험실 조립 실패 — 이 배치는 코드 경로
            if (assembler != null) assembler.theaterFailure(live, req.roomId(), e);
            observe(v, slot, false, false);
            return runCode(req, slot, v, code, invoker, validator, FALLBACK_ASSEMBLY, start);
        }
        if (lab.equals(code)) {
            // 효과 없는 설정(요청이 코드 경로와 바이트·파라미터 동일) — 재시도 없이 종전과 같은 호출 1회. 버전 v로 기록한다.
            return runCode(req, slot, v, code, invoker, validator, null, start);
        }

        Invocation inv;
        try {
            inv = invoker.invoke(lab);
        } catch (Exception e) {
            String reason = "lab_" + errorKind(e);
            log.warn("🧪 [PROMPT-LAB] {} v{} 칸 {} 배치 호출 실패({}, model={}) — 이 배치는 운영 코드 경로로 1회 재시도 | {} | {}",
                MODE, v, slot, reason, lab.model(), req.runKey(), e.getMessage());
            observe(v, slot, false, e instanceof ParseFailed);
            return runCode(req, slot, v, code, invoker, validator, reason, start);
        }
        try {
            validator.accept(inv.output());
        } catch (RuntimeException e) {
            log.warn("🧪 [PROMPT-LAB] {} v{} 칸 {} 배치 응답 검증 실패(model={}) — 운영 코드 경로로 1회 재시도 | {} | {}",
                MODE, v, slot, lab.model(), req.runKey(), e.getMessage());
            observe(v, slot, false, true);
            return runCode(req, slot, v, code, invoker, validator, FALLBACK_VALIDATE, start);
        }
        record(req, slot, v, lab, inv.completion(), true, null, null, start);
        observe(v, slot, true, false);
        log.info("🧪 [PROMPT-LAB] {} v{} 칸 {} 배치 생성 — 실험실 요청(model={}, max_tokens={}, temperature={}) | {}",
            MODE, v, slot, lab.model(), lab.maxTokens(), lab.temperature(), req.runKey());
        return new Generated(inv.output(), inv.completion(), v, v, slot, null, lab);
    }

    /** 운영 코드 경로 1회 — 실패면 종전 예외로 풀리는 래퍼를 던진다. */
    private Generated runCode(Request req, String slot, int versionNo, Call code, Invoker invoker,
                              Consumer<LlmSceneBatchOutput> validator, String fallbackReason, long start) {
        boolean watch = versionNo > 0 && fallbackReason == null;   // 실험실 시도가 없었던 라이브 버전 배치(효과 없는 설정)
        Invocation inv;
        try {
            inv = invoker.invoke(code);
        } catch (Exception e) {
            OpenRouterClient.JsonCompletion c = e instanceof ParseFailed p ? p.completion() : null;
            record(req, slot, versionNo, code, c, false, errorKind(e), fallbackReason, start);
            if (watch) observe(versionNo, slot, false, e instanceof ParseFailed);
            throw new InvokeFailed(e);
        }
        try {
            validator.accept(inv.output());
        } catch (RuntimeException e) {
            record(req, slot, versionNo, code, inv.completion(), false, PromptLabRunRecorder.ERROR_PARSE, fallbackReason, start);
            if (watch) observe(versionNo, slot, false, true);
            throw new ValidationFailed(e);
        }
        record(req, slot, versionNo, code, inv.completion(), true, null, fallbackReason, start);
        if (watch) observe(versionNo, slot, true, false);
        return new Generated(inv.output(), inv.completion(), fallbackReason == null ? versionNo : 0, versionNo, slot,
            fallbackReason, code);
    }

    /**
     * 실험실 요청 — 칸 실효값(모델 우선순위·temperature·maxTokens) + (블록 설정이 있으면) 블록 조립 프롬프트. 예외를 그대로 던진다.
     */
    Call labCall(PromptLabConfig cfg, Request req, String slot) {
        Map<String, EffectiveSlot> cd = codeDefaults.forMode(MODE);
        EffectiveSlot eff = cfg.slots().isEmpty() ? cd.get(slot) : SlotResolver.resolve(MODE, cfg.slots(), cd).get(slot);
        SlotCodeDefaults.TheaterParams p = SlotCodeDefaults.theaterParams(eff, req.codeModel());
        if (!SlotCodeDefaults.changesPrompt(cfg))
            return new Call(p.model(), req.codeSystem(), TheaterBatchGenerator.BATCH_TRIGGER, p.maxTokens(), p.temperature());
        TheaterLabPrompt.Messages m = TheaterLabPrompt.render(theaterAssembler, req.ctx(), req.recentScenes(), cfg);
        return new Call(p.model(), m.system(), m.user(), p.maxTokens(), p.temperature());
    }

    /** 실패 종류 — 4xx·5xx(HTTP 상태), parse(응답 JSON 파싱), network(입출력), error(그 밖). */
    public static String errorKind(Throwable e) {
        if (e instanceof OpenRouterClient.JsonHttpStatusException h) {
            int s = h.statusCode() / 100;
            return s == 4 ? "4xx" : s == 5 ? "5xx" : "http";
        }
        if (e instanceof ParseFailed) return PromptLabRunRecorder.ERROR_PARSE;
        String m = e == null ? null : e.getMessage();
        if (m != null && m.startsWith("LLM 요청 실패")) return "network";
        return "error";
    }

    private void observe(int versionNo, String slot, boolean success, boolean parseFailure) {
        if (earlyWatch == null || versionNo <= 0) return;
        try {
            earlyWatch.observe(MODE, versionNo, slot, success, parseFailure);
        } catch (Throwable t) {
            log.debug("🧪 [PROMPT-LAB] 극장 조기 경보 집계 생략: {}", t.toString());
        }
    }

    /** 실행 기록 1행(비동기 유한 큐). 예외를 던지지 않는다. */
    private void record(Request req, String slot, int versionNo, Call call, OpenRouterClient.JsonCompletion c,
                        boolean success, String errorKind, String fallbackReason, long start) {
        if (recorder == null) return;
        try {
            String stop = c == null ? null : c.lengthRetried() ? "length_retried:" + c.finishReason() : c.finishReason();
            recorder.enqueue(new PromptLabRunRecorder.RunRow(LocalDateTime.now(), MODE, slot, versionNo, PromptLabRun.KIND_LIVE,
                c == null ? "openrouter" : c.provider(), c != null && "google".equals(c.provider()) ? c.responseModel() : call.model(), c == null ? null : c.responseModel(), fallbackReason != null, fallbackReason,
                c == null ? null : c.inputTokens(), c == null ? null : c.outputTokens(), c == null ? null : c.cachedTokens(),
                System.currentTimeMillis() - start, stop, success, errorKind, null, req.runKey()));
        } catch (Throwable t) {
            log.debug("🧪 [PROMPT-LAB] 극장 실행 기록 생략: {}", t.toString());
        }
    }
}
