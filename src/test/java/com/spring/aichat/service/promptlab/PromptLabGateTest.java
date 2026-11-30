package com.spring.aichat.service.promptlab;

import com.spring.aichat.domain.chat.ChatRoom;
import com.spring.aichat.domain.promptlab.PromptLabVersionRepository;
import com.spring.aichat.external.ClaudeChatStreamClient.ClaudeCall;
import com.spring.aichat.service.prompt.fragment.PromptFragment;
import com.spring.aichat.service.promptlab.PromptLabCatalog.BlockDef;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.*;
import java.util.concurrent.atomic.AtomicLong;

import static com.spring.aichat.service.promptlab.ModelChainRequestIdentityTest.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * [프롬프트 실험실 1c] 저장 게이트 — 정적 검증 → 잠금 블록 1회 → 표본 dry-run(렌더 예외 0·잠금 본문 횟수) → 바뀐 칸 핑(10분 캐시) → 토큰.
 * 토큰 검사(없음·만료·불일치)와 1회용 소멸.
 */
class PromptLabGateTest {

    private final PromptLabRuntime runtime = mock(PromptLabRuntime.class);
    private final PromptLabVersionRepository versions = mock(PromptLabVersionRepository.class);
    private final PromptLabPreviewCollector collector = mock(PromptLabPreviewCollector.class);
    private final PromptLabTester tester = mock(PromptLabTester.class);
    private final SlotCodeDefaults codeDefaults = defaults(CLAUDE_PROD, props("http://x"));
    private final AtomicLong now = new AtomicLong(1_000_000);
    private PromptLabGate gate;
    private final ChatRoom room = mock(ChatRoom.class);

    static final String LONG = "가나다라마바사아자차카타파하".repeat(5);

    /** FREE 카탈로그와 같은 순서의 기본 조각 — 모든 블록이 본문을 낸다(잠금 블록 본문은 40자 이상). */
    static List<PromptFragment> freeDefaults() {
        List<PromptFragment> l = new ArrayList<>();
        for (BlockDef b : PromptLabCatalog.mode("FREE").blocks())
            l.add(new PromptFragment(b.id(), b.kind(), b.group(), b.sep(), "[" + b.id() + "] " + LONG + "\n"));
        return l;
    }

    static PromptLabPreviewCollector.Input input(ChatRoom room, List<PromptFragment> defaults, boolean secret) {
        Set<String> axes = secret ? Set.of("secret") : Set.of();
        return new PromptLabPreviewCollector.Input("FREE", room, secret, false, null, defaults, axes, id -> Map.of());
    }

    /** 핑·시험 성공 결과 — 라이브 파서 통과 + 씬 1개. */
    static PromptLabTester.Result okResult(String stage) {
        return new PromptLabTester.Result(stage, stage, "m", "m", true, true, "{\"scenes\":[{\"dialogue\":\"x\"}]}", "stop", 10, 5, 0,
            120, 80, null, null, true, 1);
    }

    static final List<com.spring.aichat.dto.openai.OpenAiMessage> SAMPLE_MESSAGES = List.of(
        com.spring.aichat.dto.openai.OpenAiMessage.system("M1"), com.spring.aichat.dto.openai.OpenAiMessage.user("x"));

    private final ChatRoom secretRoom = mock(ChatRoom.class);

    @BeforeEach
    void setUp() {
        when(runtime.codeDefaults(anyString())).thenAnswer(inv -> codeDefaults.forMode(inv.getArgument(0)));
        when(versions.findTopByModeOrderByVersionNoDesc(anyString())).thenReturn(Optional.empty());
        when(room.getId()).thenReturn(77L);
        when(secretRoom.getId()).thenReturn(88L);
        when(collector.sampleRooms(eq("FREE"), anyInt())).thenReturn(List.of(room));
        when(collector.collect(eq("FREE"), any(ChatRoom.class), anyBoolean(), anyBoolean(), isNull()))
            .thenAnswer(inv -> input(inv.getArgument(1), freeDefaults(), inv.getArgument(2)));
        // 동결 오라클 = 조각 경로(0c 리팩터가 바이트 동일)와 같은 텍스트
        when(collector.oracle(any())).thenAnswer(inv -> PromptLabPreviewCollector.join("FREE",
            ((PromptLabPreviewCollector.Input) inv.getArgument(0)).defaults()));
        // 실제 프롬프트 시험 표본: 일반 칸 = room, 시크릿 칸 = secretRoom
        when(collector.liveTestRoom("FREE", false)).thenReturn(room);
        when(collector.liveTestRoom("FREE", true)).thenReturn(secretRoom);
        when(collector.messages(any(), any(), any(), anyString())).thenReturn(SAMPLE_MESSAGES);
        when(tester.callOpenRouter(anyString(), anyString(), isNull(), any(), any(), anyString(), isNull()))
            .thenReturn(okResult("openrouter"));
        when(tester.callClaude(anyString(), anyString(), isNull(), any(), anyBoolean(), any(), anyString(), isNull()))
            .thenReturn(okResult("claude"));
        gate = new PromptLabGate(runtime, versions, collector, tester, codeDefaults, null, PromptLabDbWorker.direct(), now::get);
    }

    /** 실제 프롬프트 시험 호출(purpose gate_live) 수. */
    private void verifyLive(String stage, int times) {
        if (PromptLabTester.STAGE_OPENROUTER.equals(stage))
            verify(tester, times(times)).callOpenRouter(anyString(), anyString(), isNull(), any(), any(), eq(PromptLabGate.PURPOSE_LIVE), any());
        else
            verify(tester, times(times)).callClaude(anyString(), anyString(), isNull(), any(), anyBoolean(), any(),
                eq(PromptLabGate.PURPOSE_LIVE), any());
    }

    static PromptLabConfig cfg(String json) {
        return PromptLabJson.parse(json);
    }

    @Test
    void pass_issuesToken_pingsOnlyChangedLabStages_withCache() {
        // 일반 칸 온도 변경 → 기본 상속으로 네 칸 모두 바뀜. OpenRouter 단계는 (flash, 0.7) 2칸·(pro, 0.7) 2칸 = 실제 호출 2회
        PromptLabConfig c = cfg("{\"slots\":{\"NORMAL\":{\"openrouter\":{\"temperature\":0.7}}}}");
        PromptLabGate.GateResult r = gate.run("FREE", c, "admin");
        assertThat(r.passed()).as(r.failures().toString()).isTrue();
        assertThat(r.gateToken()).isNotBlank();
        assertThat(r.changedSlots()).containsExactlyInAnyOrder("NORMAL", "BOOST", "SECRET", "SECRET_BOOST");
        assertThat(r.pings()).hasSize(4);
        assertThat(r.pings()).filteredOn(PromptLabGate.PingResult::cached).hasSize(2);
        verify(tester, times(2)).callOpenRouter(anyString(), anyString(), isNull(), any(), any(), eq("gate_ping"), isNull());
        verify(tester, never()).callClaude(any(), any(), any(), any(), anyBoolean(), any(), any(), any());   // Claude 단계는 코드 기본값 그대로
        assertThat(r.dryRun().sampledRooms()).isEqualTo(1);
        assertThat(r.dryRun().renders()).isEqualTo(2);   // 시크릿 off/on
        assertThat(r.dryRun().renderExceptions()).isZero();
        assertThat(r.dryRun().axesSeen().get("secret")).containsExactly(false, true);
        assertThat(r.locked().ok()).isTrue();
        assertThat(r.locked().combinations()).isEqualTo(64);
        // 오라클 대조: 표본 1방 × 시크릿 2변형 모두 일치
        assertThat(r.dryRun().oracleCompared()).isEqualTo(2);
        assertThat(r.dryRun().oracleMismatches()).isZero();
        // 실제 프롬프트 시험: 실효 체인이 코드와 다른 네 칸 모두 — 일반 칸은 일반 방(77), 시크릿 칸은 시크릿 방(88), 마지막 단계 OpenRouter
        assertThat(r.liveTestSlots()).containsExactly("NORMAL", "BOOST", "SECRET", "SECRET_BOOST");
        assertThat(r.liveTests()).hasSize(4).allMatch(PromptLabGate.LiveTest::ok);
        assertThat(r.liveTests()).extracting(PromptLabGate.LiveTest::roomId).containsExactly(77L, 77L, 88L, 88L);
        verifyLive("openrouter", 4);
        verify(collector, times(2)).messages(any(), any(), isNull(), eq(PromptLabGate.LIVE_TEST_MESSAGE));   // 시크릿 상태별 1회씩 조립
        assertThat(r.warnings()).anyMatch(w -> w.contains("CLAUDE_API_KEY"));                    // 키 없음 → Claude 단계 생략은 경고
        assertThat(r.warnings()).anyMatch(w -> w.contains("섀도 관측 상태 미상"));

        // 10분 안 재실행 → 같은 단계는 캐시(호출 0회 추가)
        gate.run("FREE", c, "admin");
        verify(tester, times(2)).callOpenRouter(anyString(), anyString(), isNull(), any(), any(), eq("gate_ping"), isNull());
        verifyLive("openrouter", 4);
        // 10분 지나면 다시 핑·시험
        now.addAndGet(PromptLabGate.PING_TTL_MS + 1);
        gate.run("FREE", c, "admin");
        verify(tester, times(4)).callOpenRouter(anyString(), anyString(), isNull(), any(), any(), eq("gate_ping"), isNull());
        verifyLive("openrouter", 8);
    }

    @Test
    void claudeStageChange_pingsClaudeOnNonSecretSlotsOnly() {
        when(tester.claudeEnabled()).thenReturn(true);
        PromptLabConfig c = cfg("{\"slots\":{\"NORMAL\":{\"claude\":{\"effort\":\"medium\"}}}}");
        PromptLabGate.GateResult r = gate.run("FREE", c, "admin");
        assertThat(r.passed()).as(r.failures().toString()).isTrue();
        verify(tester, times(1)).callClaude(eq("FREE"), eq("NORMAL"), isNull(),
            eq(new ClaudeCall("claude-sonnet-5-5", "adaptive", "medium", 6144)), eq(false), any(), eq("gate_ping"), isNull());
        verify(tester, never()).callOpenRouter(any(), any(), any(), any(), any(), eq("gate_ping"), any());
        // 실제 프롬프트 시험: 바뀐 칸은 NORMAL 하나 — Claude 단계(표본 방 메시지) + 마지막 단계 OpenRouter
        assertThat(r.liveTestSlots()).containsExactly("NORMAL");
        verify(tester).callClaude(eq("FREE"), eq("NORMAL"), isNull(), eq(new ClaudeCall("claude-sonnet-5-5", "adaptive", "medium", 6144)),
            eq(false), eq(SAMPLE_MESSAGES), eq(PromptLabGate.PURPOSE_LIVE), any());
        verify(tester).callOpenRouter(eq("FREE"), eq("NORMAL"), isNull(), eq(codeDefaults.forMode("FREE").get("NORMAL").openrouter()),
            eq(SAMPLE_MESSAGES), eq(PromptLabGate.PURPOSE_LIVE), any());
        verify(collector, never()).liveTestRoom("FREE", true);   // 시크릿 칸은 대상이 아니다
    }

    @Test
    void failingPing_failsGate_noToken() {
        when(tester.callOpenRouter(anyString(), anyString(), isNull(), any(), any(), anyString(), isNull()))
            .thenReturn(new PromptLabTester.Result("openrouter", "openrouter", "google/typo", null, false, false, "", null,
                null, null, null, 300, -1, "4xx", "HTTP 400: model not found"));
        PromptLabGate.GateResult r = gate.run("FREE", cfg("{\"slots\":{\"BOOST\":{\"openrouter\":{\"model\":\"google/typo\"}}}}"), "admin");
        assertThat(r.passed()).isFalse();
        assertThat(r.gateToken()).isNull();
        assertThat(r.failures()).anyMatch(f -> f.contains("핑"));
        assertThat(r.pings()).allMatch(p -> !p.ok());
        // 실패는 캐시하지 않는다 — 다시 돌리면 다시 호출
        gate.run("FREE", cfg("{\"slots\":{\"BOOST\":{\"openrouter\":{\"model\":\"google/typo\"}}}}"), "admin");
        verify(tester, times(4)).callOpenRouter(anyString(), anyString(), isNull(), any(), any(), anyString(), isNull());
    }

    @Test
    void dryRunRenderException_failsGate_beforeAnyPing() {
        // 기본 조각 목록이 카탈로그와 어긋나면 적용기가 던진다 = 설정 적용 단계 예외
        List<PromptFragment> broken = new ArrayList<>(freeDefaults());
        broken.remove(broken.size() - 1);
        when(collector.collect(eq("FREE"), eq(room), anyBoolean(), anyBoolean(), isNull()))
            .thenAnswer(inv -> input(room, broken, inv.getArgument(2)));
        PromptLabGate.GateResult r = gate.run("FREE", cfg("{\"slots\":{\"NORMAL\":{\"openrouter\":{\"temperature\":0.7}}}}"), "admin");
        assertThat(r.passed()).isFalse();
        assertThat(r.dryRun().renderExceptions()).isEqualTo(2);
        assertThat(r.dryRun().failures()).allMatch(f -> "lab".equals(f.phase()) && f.roomId() == 77L);
        assertThat(r.gateToken()).isNull();
        verifyNoInteractions(tester);
    }

    @Test
    void codePathErrors_areNotRenderExceptions_butUnmeasuredDryRunFails() {
        // 코드 경로 자체의 조립 예외는 설정 탓이 아니다 — 그러나 하나도 조립하지 못했으면 dry-run은 "미측정"이라 통과로 세지 않는다
        when(collector.collect(eq("FREE"), eq(room), anyBoolean(), anyBoolean(), isNull()))
            .thenThrow(new IllegalStateException("room without character"));
        PromptLabGate.GateResult r = gate.run("FREE", cfg("{\"blocks\":{\"v1.soul_rules\":{\"enabled\":false}}}"), "admin");
        assertThat(r.dryRun().codeErrors()).isEqualTo(2);
        assertThat(r.dryRun().renderExceptions()).isZero();
        assertThat(r.passed()).isFalse();
        assertThat(r.failures()).anyMatch(f -> f.contains("미측정"));

        // 절반 이하 코드 오류(시크릿 변형만 실패)는 측정된 것으로 본다
        when(collector.collect(eq("FREE"), eq(room), eq(false), anyBoolean(), isNull())).thenAnswer(inv -> input(room, freeDefaults(), false));
        assertThat(gate.run("FREE", cfg("{\"blocks\":{\"v1.soul_rules\":{\"enabled\":false}}}"), "admin").passed()).isTrue();

        // 표본 방이 없으면 미측정 = 실패
        when(collector.sampleRooms(eq("FREE"), anyInt())).thenReturn(List.of());
        PromptLabGate.GateResult none = gate.run("FREE", cfg("{\"blocks\":{\"v1.soul_rules\":{\"enabled\":false}}}"), "admin");
        assertThat(none.passed()).isFalse();
        assertThat(none.gateToken()).isNull();
    }

    @Test
    void duplicatedLockedContent_failsDryRunAndSymbolicCheck() {
        // 실제 렌더: 추가 블록이 잠금 블록(v1.output_format) 본문을 그대로 복사 → 출력 형식이 두 번
        String dup = "[v1.output_format] " + LONG + "\n";
        PromptLabConfig c = PromptLabJson.parse("{\"added\":[{\"id\":\"x.dup\",\"group\":\"D\",\"text\":"
            + PromptLabJson.write(dup) + "}]}");
        PromptLabGate.GateResult r = gate.run("FREE", c, "admin");
        assertThat(r.passed()).isFalse();
        assertThat(r.dryRun().lockedMismatches()).isEqualTo(2);
        assertThat(r.dryRun().failures()).anyMatch(f -> "locked".equals(f.phase()) && f.error().contains("v1.output_format"));

        // 기호 검사: 잠금 직접 쓰기 블록(v1.tts)의 기본 템플릿을 추가 블록에 복사
        String tts = PromptLabCatalog.mode("FREE").templates().get("v1.tts");
        PromptLabGate.LockedCheck lc = PromptLabGate.lockedCheck(PromptLabCatalog.mode("FREE"), PromptLabJson.parse(
            "{\"added\":[{\"id\":\"x.tts\",\"group\":\"O\",\"text\":" + PromptLabJson.write(tts) + "}]}"));
        assertThat(lc.ok()).isFalse();
        assertThat(lc.problems()).anyMatch(p -> p.contains("v1.tts"));
    }

    @Test
    void staticValidationError_stopsBeforeDryRun() {
        PromptLabGate.GateResult r = gate.run("FREE", cfg("{\"blocks\":{\"v1.output_format\":{\"enabled\":false}}}"), "admin");
        assertThat(r.passed()).isFalse();
        assertThat(r.validation().ok()).isFalse();
        assertThat(r.dryRun()).isNull();
        verifyNoInteractions(collector, tester);
    }

    @Test
    void token_missing_expired_mismatch_consumed() {
        PromptLabConfig c = cfg("{\"blocks\":{\"v1.soul_rules\":{\"enabled\":false}}}");
        String token = gate.run("FREE", c, "admin").gateToken();
        gate.verify("FREE", token, cfg("{\"blocks\":{\"v1.soul_rules\":{\"enabled\":false}}}"), 0);   // 같은 내용 = 통과
        assertEquals(PromptLabExceptions.GateRequired.MISMATCH, assertThrows(PromptLabExceptions.GateRequired.class,
            () -> gate.verify("FREE", token, c, 1)).reason());   // 게이트 이후 라이브가 바뀜(기준 버전 다름)

        assertEquals(PromptLabExceptions.GateRequired.MISSING,
            assertThrows(PromptLabExceptions.GateRequired.class, () -> gate.verify("FREE", " ", c, 0)).reason());
        assertEquals(PromptLabExceptions.GateRequired.MISMATCH, assertThrows(PromptLabExceptions.GateRequired.class,
            () -> gate.verify("FREE", token, cfg("{\"blocks\":{\"v1.soul_rules\":{\"enabled\":true}}}"), 0)).reason());
        assertEquals(PromptLabExceptions.GateRequired.MISMATCH,
            assertThrows(PromptLabExceptions.GateRequired.class, () -> gate.verify("STORY", token, c, 0)).reason());
        assertEquals(PromptLabExceptions.GateRequired.EXPIRED,
            assertThrows(PromptLabExceptions.GateRequired.class, () -> gate.verify("FREE", "nope", c, 0)).reason());

        now.addAndGet(PromptLabGate.TOKEN_TTL_MS + 1);
        assertEquals(PromptLabExceptions.GateRequired.EXPIRED,
            assertThrows(PromptLabExceptions.GateRequired.class, () -> gate.verify("FREE", token, c, 0)).reason());

        String fresh = gate.run("FREE", c, "admin").gateToken();
        gate.consume(fresh);
        assertThrows(PromptLabExceptions.GateRequired.class, () -> gate.verify("FREE", fresh, c, 0));   // 1회용
    }

    // ━━━━━━━━━━ [3단계] 극장 배치 게이트 ━━━━━━━━━━

    private TheaterLabFixture theaterGate() {
        TheaterLabFixture fx = new TheaterLabFixture();
        gate.withTheaterInputs(fx.inputs);
        when(tester.callTheater(anyString(), isNull(), anyString(), anyString(), anyString(), anyInt(), anyDouble(), anyString(), any(),
            anyString())).thenReturn(okResult("openrouter"));
        return fx;
    }

    @Test
    void theaterBatch_allSteps_syntheticSamples_passAndIssueToken() {
        theaterGate();
        PromptLabConfig c = cfg("{\"blocks\":{\"th.trigger\":{\"text\":\"{{char}} 시점으로 다음 배치를 만들어라.\"}},"
            + "\"slots\":{\"NORMAL\":{\"openrouter\":{\"temperature\":0.7}}}}");
        List<String[]> steps = new ArrayList<>();
        PromptLabGate.GateResult r = gate.run("THEATER_BATCH", c, "admin", new PromptLabGate.Progress() {
            @Override public void end(String step, String state, String detail) { steps.add(new String[]{step, state, detail}); }
        });
        assertThat(r.passed()).as(r.failures().toString()).isTrue();
        assertThat(r.gateToken()).isNotBlank();
        assertThat(steps).extracting(s -> s[0]).containsExactlyElementsOf(PromptLabGate.STEPS.keySet());
        assertThat(steps).extracting(s -> s[1]).doesNotContain(PromptLabGate.STATE_FAIL, PromptLabGate.STATE_SKIPPED);
        // collect: 실제 극장 방 0 → 내장 표본 5개(유효 표본으로 센다)
        assertThat(r.dryRun().sampledRooms()).isEqualTo(5);
        assertThat(r.dryRun().roomIds()).isEmpty();
        assertThat(r.dryRun().sampleIds()).hasSize(5);
        // dry-run + 오라클 바이트 대조(빈 설정 렌더 = 동결 Legacy + 생성기 이음)
        assertThat(r.dryRun().oracleCompared()).isEqualTo(5);
        assertThat(r.dryRun().oracleMismatches()).isZero();
        assertThat(r.dryRun().renderExceptions()).isZero();
        assertThat(r.dryRun().lockedMismatches()).isZero();
        assertThat(r.locked().ok()).isTrue();
        // 핑: 칸 모델이 이기지 않으므로(우선 해제 꺼짐) 0회 — 실제 시험이 온도를 잰다
        assertThat(r.pings()).isEmpty();
        // 실제 시험: 바뀐 칸(NORMAL·BOOST — 온도가 BOOST로 번짐) + 프롬프트 변경 → NORMAL·BOOST 각 1회, 실제 조립 메시지·캐릭터 모델·칸 온도
        assertThat(r.liveTestSlots()).containsExactly("NORMAL", "BOOST");
        verify(tester).callTheater(eq("NORMAL"), isNull(), eq(TheaterLabFixture.FLASH),
            argThat(s -> s.contains("# 📤 Output Format") && s.contains("# 📚 Recent Scenes")),
            eq("로제타 시점으로 다음 배치를 만들어라."), eq(4000), eq(0.7), eq(PromptLabGate.PURPOSE_LIVE), any(),
            eq("gate:sample:" + TheaterLabInputs.RICH_SAMPLE));
        verify(tester).callTheater(eq("BOOST"), isNull(), eq(TheaterLabFixture.FLASH), anyString(), anyString(), eq(4000), eq(0.7),
            eq(PromptLabGate.PURPOSE_LIVE), any(), anyString());
        verify(tester, never()).callOpenRouter(any(), any(), any(), any(), any(), any(), any());
        verify(tester, never()).callClaude(any(), any(), any(), any(), anyBoolean(), any(), any(), any());
        verifyNoInteractions(collector);
        // 토큰은 극장 배치 모드·설정에 묶인다
        gate.verify("THEATER_BATCH", r.gateToken(), c, 0);
        assertThrows(PromptLabExceptions.GateRequired.class, () -> gate.verify("FREE", r.gateToken(), c, 0));
    }

    @Test
    void theaterBatch_overrideModel_isPinged_andUsedInLiveTest() {
        theaterGate();
        PromptLabConfig c = cfg("{\"slots\":{\"BOOST\":{\"characterModelOverride\":true,\"openrouter\":{\"model\":\"openai/gpt-x\","
            + "\"maxTokens\":8000}}}}");
        PromptLabGate.GateResult r = gate.run("THEATER_BATCH", c, "admin");
        assertThat(r.passed()).as(r.failures().toString()).isTrue();
        assertThat(r.pings()).extracting(PromptLabGate.PingResult::slot).containsExactly("BOOST");
        verify(tester).callTheater(eq("BOOST"), isNull(), eq("openai/gpt-x"), anyString(), eq("ping"), eq(8000), eq(0.9),
            eq("gate_ping"), isNull(), eq("gate:ping"));
        assertThat(r.liveTestSlots()).containsExactly("BOOST");   // 프롬프트 변경 없음 → 바뀐 칸만
        verify(tester).callTheater(eq("BOOST"), isNull(), eq("openai/gpt-x"), anyString(), eq("Generate the next batch now."),
            eq(8000), eq(0.9), eq(PromptLabGate.PURPOSE_LIVE), any(), anyString());
    }

    @Test
    void theaterBatch_normalModelDoesNotReachBoost_pingAndLiveOnlyNormal() {
        // [리드 결정 중-1] NORMAL 칸 모델은 BOOST로 상속되지 않는다 — 핑·실제 시험 대상은 NORMAL뿐, 게이트 경고에 안내
        theaterGate();
        PromptLabGate.GateResult r = gate.run("THEATER_BATCH",
            cfg("{\"slots\":{\"NORMAL\":{\"characterModelOverride\":true,\"openrouter\":{\"model\":\"openai/gpt-x\"}}}}"), "admin");
        assertThat(r.passed()).as(r.failures().toString()).isTrue();
        assertThat(r.pings()).extracting(PromptLabGate.PingResult::slot).containsExactly("NORMAL");
        assertThat(r.liveTestSlots()).containsExactly("NORMAL");
        verify(tester, never()).callTheater(eq("BOOST"), any(), any(), any(), any(), anyInt(), anyDouble(), any(), any(), any());
        assertThat(r.validation().warnings()).extracting(PromptLabValidator.Issue::code)
            .containsExactly(PromptLabValidator.THEATER_BOOST_KEEPS_CODE_MODEL);
    }

    @Test
    void theaterBatch_liveTestMustParseAsBatch() {
        theaterGate();
        when(tester.callTheater(anyString(), isNull(), anyString(), anyString(), anyString(), anyInt(), anyDouble(),
            eq(PromptLabGate.PURPOSE_LIVE), any(), anyString()))
            .thenReturn(new PromptLabTester.Result("openrouter", "openrouter", "m", "m", true, false, "안녕", "stop", 1, 1, 0, 5, -1,
                null, null, false, 0));
        PromptLabGate.GateResult r = gate.run("THEATER_BATCH", cfg("{\"blocks\":{\"th.pacing\":{\"enabled\":false}}}"), "admin");
        assertThat(r.passed()).isFalse();
        assertThat(r.gateToken()).isNull();
        assertThat(r.liveTests()).extracting(PromptLabGate.LiveTest::ok).containsOnly(false);
        assertThat(r.failures()).anyMatch(f -> f.contains("실제 프롬프트 시험 실패"));
    }

    @Test
    void theaterBatch_staticAndUnmeasuredFailures() {
        theaterGate();
        PromptLabGate.GateResult claude = gate.run("THEATER_BATCH",
            cfg("{\"slots\":{\"NORMAL\":{\"claude\":{\"model\":\"claude-sonnet-5-5\"}}}}"), "admin");
        assertThat(claude.passed()).isFalse();
        assertThat(claude.validation().errors()).extracting(PromptLabValidator.Issue::code).contains("CLAUDE_NOT_SUPPORTED");

        // 입력 수집기가 없으면 dry-run 미측정 = 실패(통과로 세지 않는다)
        gate.withTheaterInputs(null);
        PromptLabGate.GateResult none = gate.run("THEATER_BATCH", cfg("{\"blocks\":{\"th.pacing\":{\"enabled\":false}}}"), "admin");
        assertThat(none.passed()).isFalse();
        assertThat(none.failures()).anyMatch(f -> f.contains("미측정"));
    }
    // ━━━━━━━━━━ [1단계 수리] 실제 프롬프트 시험 · 오라클 대조 · 섀도 경고 · 정규 해시 ━━━━━━━━━━

    @Test
    void liveTest_promptOnlyChange_testsNormalSlot_withActualAssembledMessages() {
        PromptLabConfig c = cfg("{\"blocks\":{\"v1.soul_rules\":{\"enabled\":false}}}");
        PromptLabGate.GateResult r = gate.run("FREE", c, "admin");
        assertThat(r.passed()).as(r.failures().toString()).isTrue();
        assertThat(r.liveTestSlots()).containsExactly("NORMAL");
        assertThat(r.pings()).isEmpty();                                 // 칸은 그대로 — 값싼 핑은 0회
        verifyLive("openrouter", 1);
        // 시험 메시지 = 이 설정으로 실제 조립한 그룹(꺼진 블록 없음) + 고정 유저 문장
        @SuppressWarnings("unchecked")
        org.mockito.ArgumentCaptor<Map<String, String>> groups = org.mockito.ArgumentCaptor.forClass(Map.class);
        verify(collector).messages(any(), groups.capture(), isNull(), eq(PromptLabGate.LIVE_TEST_MESSAGE));
        assertThat(String.join("", groups.getValue().values())).doesNotContain("[v1.soul_rules]").contains("[v1.output_format]");
        verify(collector, never()).liveTestRoom("FREE", true);
    }

    @Test
    void liveTest_responseThatDoesNotParse_failsGate_andIsNotCached() {
        // HTTP 200이지만 라이브 파서를 못 통과(자연어 응답) — 예전 핑은 이 경우를 못 봤다(리뷰 상-1)
        when(tester.callOpenRouter(anyString(), anyString(), isNull(), any(), any(), eq(PromptLabGate.PURPOSE_LIVE), any()))
            .thenReturn(new PromptLabTester.Result("openrouter", "openrouter", "m", "m", true, false, "그냥 문장", "stop",
                10, 5, 0, 100, 50, null, null, false, 0));
        PromptLabConfig c = cfg("{\"blocks\":{\"v1.soul_rules\":{\"enabled\":false}}}");
        PromptLabGate.GateResult r = gate.run("FREE", c, "admin");
        assertThat(r.passed()).isFalse();
        assertThat(r.gateToken()).isNull();
        assertThat(r.liveTests()).singleElement().satisfies(t -> {
            assertThat(t.ok()).isFalse();
            assertThat(t.errorKind()).isEqualTo("parse");
        });
        assertThat(r.failures()).anyMatch(f -> f.contains("실제 프롬프트 시험"));
        // 파싱은 되지만 씬 0개도 실패
        when(tester.callOpenRouter(anyString(), anyString(), isNull(), any(), any(), eq(PromptLabGate.PURPOSE_LIVE), any()))
            .thenReturn(new PromptLabTester.Result("openrouter", "openrouter", "m", "m", true, true, "{\"scenes\":[]}", "stop",
                10, 5, 0, 100, 50, null, null, true, 0));
        PromptLabGate.GateResult empty = gate.run("FREE", c, "admin");
        assertThat(empty.passed()).isFalse();
        assertThat(empty.liveTests().get(0).errorKind()).isEqualTo("no_scenes");
        // 잘림(finish length → ok=false)도 실패
        when(tester.callOpenRouter(anyString(), anyString(), isNull(), any(), any(), eq(PromptLabGate.PURPOSE_LIVE), any()))
            .thenReturn(new PromptLabTester.Result("openrouter", "openrouter", "m", "m", false, false, "{\"scen", "length",
                10, 5, 0, 100, 50, "stop:length", null, false, 0));
        assertThat(gate.run("FREE", c, "admin").passed()).isFalse();
        verifyLive("openrouter", 3);   // 실패는 캐시하지 않는다
    }

    @Test
    void liveTest_noSecretRoom_failsSecretSlots_withClearReason() {
        when(collector.liveTestRoom("FREE", true)).thenReturn(null);
        PromptLabConfig c = cfg("{\"slots\":{\"SECRET\":{\"openrouter\":{\"temperature\":0.6}}}}");
        PromptLabGate.GateResult r = gate.run("FREE", c, "admin");
        assertThat(r.passed()).isFalse();
        assertThat(r.liveTestSlots()).containsExactly("SECRET");
        assertThat(r.liveTests()).singleElement().satisfies(t -> {
            assertThat(t.ok()).isFalse();
            assertThat(t.stage()).isEqualTo("-");
            assertThat(t.error()).contains("표본 방 없음").contains("시크릿 칸");
        });
        verifyLive("openrouter", 0);
    }

    @Test
    void liveTest_cacheIsKeyedByCanonicalConfigHashAndSlot() {
        PromptLabConfig a = cfg("{\"blocks\":{\"v1.soul_rules\":{\"enabled\":false},\"v1.emotion_guide\":{\"order\":3.5}}}");
        PromptLabConfig reordered = cfg("{\"blocks\":{\"v1.emotion_guide\":{\"order\":3.5},\"v1.soul_rules\":{\"enabled\":false}}}");
        assertThat(PromptLabJson.write(a)).isNotEqualTo(PromptLabJson.write(reordered));   // 저장 본문은 입력 순서
        assertThat(PromptLabGate.configHash("FREE", a)).isEqualTo(PromptLabGate.configHash("FREE", reordered));   // 해시는 정규형(리뷰 하-12)
        String token = gate.run("FREE", a, "admin").gateToken();
        gate.verify("FREE", token, reordered, 0);   // 키 순서만 다른 설정 = 같은 게이트
        gate.run("FREE", reordered, "admin");
        verifyLive("openrouter", 1);               // 같은 해시·칸 → 캐시
        gate.run("FREE", cfg("{\"blocks\":{\"v1.soul_rules\":{\"enabled\":false}}}"), "admin");
        verifyLive("openrouter", 2);               // 설정이 다르면 다시 시험
    }

    @Test
    void oracleMismatch_failsGate_unstableOnlyWarns_oracleErrorsAreUnmeasured() {
        PromptLabConfig c = cfg("{\"blocks\":{\"v1.soul_rules\":{\"enabled\":false}}}");
        // 1) 다시 렌더해도 다르다 = 조각 경로 결함 → 실패(빈 설정 렌더 기준이라 설정과 무관)
        doAnswer(inv -> {
            LinkedHashMap<String, String> m = PromptLabPreviewCollector.join("FREE",
                ((PromptLabPreviewCollector.Input) inv.getArgument(0)).defaults());
            m.put("D", m.get("D") + "(옛 코드 한 줄)");
            return m;
        }).when(collector).oracle(any());
        PromptLabGate.GateResult bad = gate.run("FREE", c, "admin");
        assertThat(bad.passed()).isFalse();
        assertThat(bad.dryRun().oracleMismatches()).isEqualTo(2);
        assertThat(bad.dryRun().failures()).anyMatch(f -> "oracle".equals(f.phase()) && f.error().contains("D@"));
        assertThat(bad.failures()).anyMatch(f -> f.contains("동결 오라클"));
        verifyNoInteractions(tester);   // 실제 호출 전에 끝난다

        // 2) 처음만 다르고 다시 렌더하니 같다 = 불안정 → 경고만(통과)
        java.util.concurrent.atomic.AtomicInteger n = new java.util.concurrent.atomic.AtomicInteger();
        doAnswer(inv -> {
            LinkedHashMap<String, String> m = PromptLabPreviewCollector.join("FREE",
                ((PromptLabPreviewCollector.Input) inv.getArgument(0)).defaults());
            if (n.getAndIncrement() == 0) m.put("D", "시각이 바뀐 한 번");
            return m;
        }).when(collector).oracle(any());
        PromptLabGate.GateResult unstable = gate.run("FREE", c, "admin");
        assertThat(unstable.passed()).as(unstable.failures().toString()).isTrue();
        assertThat(unstable.dryRun().oracleUnstable()).isEqualTo(1);
        assertThat(unstable.warnings()).anyMatch(w -> w.contains("오라클 대조 불안정"));

        // 3) 오라클이 렌더하지 못하면 대조 0건 = 미측정 → 실패
        doThrow(new IllegalStateException("동결 오라클 없음")).when(collector).oracle(any());
        PromptLabGate.GateResult none = gate.run("FREE", c, "admin");
        assertThat(none.passed()).isFalse();
        assertThat(none.dryRun().oracleErrors()).isEqualTo(2);
        assertThat(none.failures()).anyMatch(f -> f.contains("오라클 대조 미측정"));
    }

    @Test
    void shadowObservation_warnsButDoesNotFail() {
        com.spring.aichat.service.prompt.fragment.PromptShadowComparator shadow =
            mock(com.spring.aichat.service.prompt.fragment.PromptShadowComparator.class);
        when(shadow.sinceBoot("FREE")).thenReturn(Map.of("compared", 120L, "mismatched", 3L, "unstable", 1L));
        PromptLabGate g = new PromptLabGate(runtime, versions, collector, tester, codeDefaults, null, PromptLabDbWorker.direct(),
            now::get, shadow);
        PromptLabGate.GateResult r = g.run("FREE", cfg("{\"blocks\":{\"v1.soul_rules\":{\"enabled\":false}}}"), "admin");
        assertThat(r.passed()).as(r.failures().toString()).isTrue();
        assertThat(r.warnings()).anyMatch(w -> w.contains("불일치 3건")).anyMatch(w -> w.contains("대조 120턴 < 500"));
        when(shadow.sinceBoot("FREE")).thenReturn(Map.of("compared", 800L, "mismatched", 0L, "unstable", 0L));
        assertThat(g.run("FREE", cfg("{\"blocks\":{\"v1.soul_rules\":{\"enabled\":false}}}"), "admin").warnings())
            .noneMatch(w -> w.contains("섀도"));
    }

    /** [수리 리뷰 중-1] 시크릿 전용 블록·시크릿 조건을 바꾸면 SECRET 칸도 시크릿 표본 방에서 실제 시험. 시험 밖 칸은 미측정 경고. */
    @Test
    void secretOnlyPromptChange_alsoTestsSecretSlot_andUntestedSlotsAreWarned() {
        PromptLabGate.GateResult r = gate.run("FREE", cfg("{\"blocks\":{\"v1.secret_mode\":{\"order\":12.5}}}"), "admin");
        assertThat(r.liveTestSlots()).containsExactly("NORMAL", "SECRET");
        assertThat(r.liveTests()).extracting(PromptLabGate.LiveTest::roomId).containsExactly(77L, 88L);
        assertThat(r.warnings()).anyMatch(w -> w.startsWith("미측정") && w.contains("BOOST") && w.contains("SECRET_BOOST"));
        // 추가 블록의 시크릿 조건도 같다
        assertThat(gate.run("FREE", PromptLabJson.parse("{\"added\":[{\"id\":\"x.s\",\"group\":\"D\",\"text\":\"추가\",\"conditions\":[\"secret\"]}]}"),
            "admin").liveTestSlots()).containsExactly("NORMAL", "SECRET");
        // 시크릿 표본 방이 없으면 실패(조용히 통과하지 않는다)
        when(collector.liveTestRoom("FREE", true)).thenReturn(null);
        assertThat(gate.run("FREE", cfg("{\"blocks\":{\"v1.secret_mode\":{\"order\":12.5}}}"), "admin").passed()).isFalse();
    }
}
