package com.spring.aichat.service.promptlab;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.spring.aichat.domain.character.Character;
import com.spring.aichat.domain.chat.ChatRoom;
import com.spring.aichat.domain.chat.ChatRoomRepository;
import com.spring.aichat.domain.enums.ChatMode;
import com.spring.aichat.domain.heroine.ChatRoomHeroineRepository;
import com.spring.aichat.domain.promptlab.PromptLabRunRepository;
import com.spring.aichat.domain.promptlab.PromptLabVersion;
import com.spring.aichat.domain.promptlab.PromptLabVersionRepository;
import com.spring.aichat.domain.user.User;
import com.spring.aichat.dto.admin.promptlab.PromptLabDtos.*;
import com.spring.aichat.dto.openai.OpenAiMessage;
import com.spring.aichat.exception.BusinessException;
import com.spring.aichat.exception.ErrorCode;
import com.spring.aichat.exception.RateLimitException;
import com.spring.aichat.external.ClaudeChatStreamClient;
import com.spring.aichat.external.ClaudeChatStreamClient.ClaudeCall;
import com.spring.aichat.external.LlmCircuitBreaker;
import com.spring.aichat.external.OpenRouterStreamClient;
import com.spring.aichat.security.ApiRateLimiter;
import com.spring.aichat.security.PromptInjectionGuard;
import com.spring.aichat.service.audit.AuditLogService;
import com.spring.aichat.service.prompt.CharacterPromptAssembler;
import com.spring.aichat.service.prompt.StoryDirectorPromptAssemblerV2;
import com.spring.aichat.service.prompt.fragment.PromptFragment;
import com.spring.aichat.service.promptlab.PromptLabCatalog.BlockDef;
import com.spring.aichat.service.story.ChatStreamServiceV2;
import com.spring.aichat.service.stream.ChatStreamService;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.invocation.Invocation;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ParameterizedPreparedStatementSetter;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.*;
import java.util.concurrent.atomic.AtomicLong;

import static com.spring.aichat.service.promptlab.ModelChainRequestIdentityTest.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * [프롬프트 실험실 1c] 어드민 서비스 — 발행 허용 목록 403, 사유 400 → 409(낡은 base) → 게이트 토큰 400 순서, 저장 성공 시 커밋 후
 * 쿨다운 초기화·토큰 소멸·런타임 교체, 미리보기 부수효과 0 + 가림, 시험 호출(서킷·쿨다운 미접촉, kind=TEST 기록, 키 없음), 레이트리밋.
 */
class PromptLabAdminServiceTest {

    /** 실제 동기화(afterCommit)를 돌리는 가짜 트랜잭션 관리자. */
    static final class FakeTxm extends AbstractPlatformTransactionManager {
        int commits;

        @Override protected Object doGetTransaction() { return new Object(); }
        @Override protected void doBegin(Object t, TransactionDefinition d) { }
        @Override protected void doCommit(DefaultTransactionStatus s) { commits++; }
        @Override protected void doRollback(DefaultTransactionStatus s) { }
    }

    private static final ObjectMapper JSON = new ObjectMapper();
    static final String NICK = "김철수";
    static final String ROOM_NICK = "철수짱";
    /** 여러 줄·따옴표 — JSON 직렬화 뒤에 가리면 이스케이프(\\n·\\")로 정확 일치가 깨진다(리뷰 중-2). */
    static final String PERSONA = "서울에 사는 스물두 살\n\"대학생\" 철수";

    private final PromptLabVersionRepository versionRepo = mock(PromptLabVersionRepository.class);
    private final AuditLogService audit = mock(AuditLogService.class);
    private final SlotCodeDefaults codeDefaults = defaults(CLAUDE_PROD, props("http://x"));
    private final ClaudeChatStreamClient claude = mock(ClaudeChatStreamClient.class);
    private final LlmCircuitBreaker circuit = mock(LlmCircuitBreaker.class);
    private final ApiRateLimiter limiter = mock(ApiRateLimiter.class);
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final ChatRoomRepository roomRepo = mock(ChatRoomRepository.class);
    private final ChatRoomHeroineRepository heroineRepo = mock(ChatRoomHeroineRepository.class);
    private final CharacterPromptAssembler v1 = mock(CharacterPromptAssembler.class);
    private final StoryDirectorPromptAssemblerV2 v2 = mock(StoryDirectorPromptAssemblerV2.class);
    private final ChatStreamService v1Service = mock(ChatStreamService.class);
    private final ChatStreamServiceV2 v2Service = mock(ChatStreamServiceV2.class);
    private final PromptInjectionGuard guard = mock(PromptInjectionGuard.class);
    private final PromptLabTester tester = mock(PromptLabTester.class);
    private final com.spring.aichat.service.prompt.fragment.PromptShadowComparator shadowCmp =
        mock(com.spring.aichat.service.prompt.fragment.PromptShadowComparator.class);
    private final com.spring.aichat.service.prompt.legacy.LegacyCharacterPromptAssembler legacyV1 =
        mock(com.spring.aichat.service.prompt.legacy.LegacyCharacterPromptAssembler.class);
    private final FakeTxm txm = new FakeTxm();
    private final AtomicLong ids = new AtomicLong(100);

    private PromptLabRuntime runtime;
    private PromptLabRunRecorder recorder;
    private PromptLabPreviewCollector collector;
    private PromptLabGate gate;
    private ObjectProvider<ChatStreamService> v1Provider;
    private ChatRoom room;
    private User user;

    @SuppressWarnings("unchecked")
    @BeforeEach
    void setUp() {
        when(versionRepo.findTopByModeOrderByVersionNoDesc(anyString())).thenReturn(Optional.empty());
        when(versionRepo.saveAndFlush(any())).thenAnswer(inv -> {
            PromptLabVersion v = inv.getArgument(0);
            ReflectionTestUtils.setField(v, "id", ids.incrementAndGet());
            ReflectionTestUtils.setField(v, "createdAt", java.time.LocalDateTime.now());
            return v;
        });
        when(limiter.isRateLimited(anyString(), anyString(), anyInt(), anyInt())).thenReturn(false);
        when(guard.sanitizePersona(anyString())).thenAnswer(inv -> inv.getArgument(0));
        when(guard.sanitizeNickname(anyString())).thenAnswer(inv -> inv.getArgument(0));
        when(tester.callOpenRouter(anyString(), anyString(), isNull(), any(), any(), anyString(), any()))
            .thenReturn(PromptLabGateTest.okResult("openrouter"));
        runtime = new PromptLabRuntime(versionRepo, true, codeDefaults);
        recorder = new PromptLabRunRecorder(jdbc, mock(PromptLabRunRepository.class), 100, false);

        user = mock(User.class);
        when(user.getNickname()).thenReturn(NICK);
        Character character = mock(Character.class);
        when(character.getName()).thenReturn("하루");
        when(character.getId()).thenReturn(9L);
        room = mock(ChatRoom.class);
        when(room.getId()).thenReturn(55L);
        when(room.getChatMode()).thenReturn(ChatMode.SANDBOX);
        when(room.getUser()).thenReturn(user);
        when(room.getCharacter()).thenReturn(character);
        when(room.getEffectiveNickname(user)).thenReturn(ROOM_NICK);
        when(room.getEffectivePersona(user)).thenReturn(PERSONA);
        when(roomRepo.findById(55L)).thenReturn(Optional.of(room));
        when(v1.fragments(any(), any(), any(), anyString(), anyBoolean())).thenAnswer(inv -> freeFragments(inv.getArgument(4)));
        when(v1.axes(any(), any(), any(), anyString(), anyBoolean()))
            .thenAnswer(inv -> (boolean) inv.getArgument(4) ? Set.of("secret") : Set.of());

        v1Provider = mock(ObjectProvider.class);
        when(v1Provider.getObject()).thenReturn(v1Service);
        ObjectProvider<ChatStreamServiceV2> v2Provider = mock(ObjectProvider.class);
        when(v2Provider.getObject()).thenReturn(v2Service);
        EntityManager em = mock(EntityManager.class, RETURNS_DEEP_STUBS);
        when(em.createQuery(anyString(), eq(ChatRoom.class)).setParameter(anyString(), any()).setMaxResults(anyInt())
            .getResultList()).thenReturn(List.of(room));   // 표본 dry-run 방 1개
        // 동결 오라클 = 같은 조각(0c 리팩터 바이트 동일) — 게이트 오라클 대조가 통과하는 정상 상태
        when(legacyV1.assembleSystemPrompt(any(), any(), any(), anyString(), anyBoolean())).thenAnswer(inv -> {
            var g = PromptLabPreviewCollector.join("FREE", freeFragments(inv.getArgument(4)));
            return new com.spring.aichat.service.prompt.legacy.LegacyCharacterPromptAssembler.SystemPromptPayload(
                g.get("M1"), g.get("D"), g.get("O"));
        });
        // 게이트 실제 프롬프트 시험용 메시지 조립(운영 메시지 조립부 — 읽기 전용)
        when(v1Service.labPreviewMessages(anyLong(), any(), any(), any(), any())).thenAnswer(inv -> {
            CharacterPromptAssembler.SystemPromptPayload p = inv.getArgument(1);
            if (p == null) return List.of();   // 다른 테스트가 같은 메서드를 다시 스텁할 때(인자 null) 호출된다
            return List.of(OpenAiMessage.system(p.staticRules()), OpenAiMessage.system(p.dynamicRules()),
                OpenAiMessage.system(p.outputFormat()));
        });
        collector = new PromptLabPreviewCollector(roomRepo, heroineRepo, v1, v2, v1Provider, v2Provider, guard, em, legacyV1, null);
        gate = new PromptLabGate(runtime, versionRepo, collector, tester, codeDefaults, null, PromptLabDbWorker.direct(),
            System::currentTimeMillis);
    }

    @AfterEach
    void clearTx() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) TransactionSynchronizationManager.clearSynchronization();
    }

    /** FREE 카탈로그 순서의 조각 — 유저 상태 블록에 닉네임·페르소나가 들어간다. */
    static List<PromptFragment> freeFragments(boolean secret) {
        List<PromptFragment> l = new ArrayList<>();
        for (BlockDef b : PromptLabCatalog.mode("FREE").blocks()) {
            String text = switch (b.id()) {
                case "v1.user_state" -> "## USER\n닉네임: " + ROOM_NICK + " (계정 " + NICK + ")\n프로필: " + PERSONA + "\n";
                case "v1.secret_mode", "v1.stat_system_secret" -> secret ? "[" + b.id() + "] secret\n" : "";
                default -> "[" + b.id() + "] " + PromptLabGateTest.LONG + "\n";
            };
            l.add(new PromptFragment(b.id(), b.kind(), b.group(), b.sep(), text));
        }
        return l;
    }

    private PromptLabAdminService service(String publishers, PromptLabTester t) {
        PromptLabVersionService versionService = new PromptLabVersionService(versionRepo, runtime, audit);
        return new PromptLabAdminService(versionService, versionRepo, runtime, codeDefaults, gate, collector, t,
            mock(PromptLabMetricsService.class), recorder, claude, circuit, mock(ChatModelChain.class),
            mock(PromptLabAssembler.class), audit, limiter, txm, publishers, PromptLabDbWorker.direct(), shadowCmp,
            new PromptLabGateJobs(Runnable::run, gate::consume, System::currentTimeMillis));   // 같은 스레드 실행 — 제출이 끝나면 작업도 끝
    }

    /** 비동기 게이트를 같은 스레드에서 끝까지 돌린 결과(작업이 PASSED·FAILED여야 한다). */
    private static PromptLabGate.GateResult gateResult(PromptLabGateJobs.GateJob job) {
        assertThat(job.status()).as(String.valueOf(job.error())).isIn(PromptLabGateJobs.PASSED, PromptLabGateJobs.FAILED);
        return job.result();
    }

    private static JsonNode node(String json) throws Exception {
        return JSON.readTree(json);
    }

    private void liveIs(int no, String kind, String cfg) {
        PromptLabVersion v = PromptLabRuntimeTest.version("FREE", no, kind, cfg);
        ReflectionTestUtils.setField(v, "id", 900L + no);
        when(versionRepo.findTopByModeOrderByVersionNoDesc("FREE")).thenReturn(Optional.of(v));
    }

    // ━━━━━━━━━━ 권한·순서 ━━━━━━━━━━

    @Test
    void writes_requirePublisherAllowlist() throws Exception {
        PromptLabAdminService s = service(" boss , ops2 ", tester);
        assertTrue(s.isPublisher("boss"));
        assertTrue(s.isPublisher("ops2"));
        JsonNode cfg = node("{}");
        for (Runnable call : List.<Runnable>of(
            () -> s.publish(new PublishRequest("FREE", 0, cfg, "사유 다섯자", "t"), "intruder"),
            () -> s.revert(new RevertRequest("FREE", 1L, 0, "사유 다섯자"), "intruder"),
            () -> s.clear(new ClearRequest("FREE", 0, "사유 다섯자"), "intruder"),
            () -> s.reload("FREE", "intruder"),
            () -> s.gate("FREE", cfg, "intruder"))) {
            var ex = assertThrows(PromptLabExceptions.NotPublisher.class, call::run);
            assertEquals(ErrorCode.PROMPT_LAB_NOT_PUBLISHER, ex.getErrorCode());
        }
        // 빈 목록 = 아무도 못 쓴다
        PromptLabAdminService nobody = service("", tester);
        assertThrows(PromptLabExceptions.NotPublisher.class,
            () -> nobody.publish(new PublishRequest("FREE", 0, cfg, "사유 다섯자", "t"), "boss"));
        verify(versionRepo, never()).saveAndFlush(any());
        verifyNoInteractions(audit);
    }

    @Test
    void order_reason400_then_stale409_then_gate400() throws Exception {
        PromptLabAdminService s = service("boss", tester);
        liveIs(3, "SAVE", "{\"blocks\":{\"v1.soul_rules\":{\"enabled\":false}}}");
        JsonNode cfg = node("{\"blocks\":{\"v1.emotion_guide\":{\"enabled\":false}}}");

        var reason = assertThrows(BusinessException.class,
            () -> s.publish(new PublishRequest("FREE", 1, cfg, " 짧 음 ", null), "boss"));
        assertEquals(ErrorCode.BAD_REQUEST, reason.getErrorCode());
        assertFalse(reason instanceof PromptLabExceptions.Conflict);

        var stale = assertThrows(PromptLabExceptions.Conflict.class,
            () -> s.publish(new PublishRequest("FREE", 2, cfg, "충분히 긴 사유", null), "boss"));
        assertEquals(3, stale.currentLiveVersion());
        assertEquals(2, stale.baseVersion());

        var missing = assertThrows(PromptLabExceptions.GateRequired.class,
            () -> s.publish(new PublishRequest("FREE", 3, cfg, "충분히 긴 사유", null), "boss"));
        assertEquals(PromptLabExceptions.GateRequired.MISSING, missing.reason());
        var expired = assertThrows(PromptLabExceptions.GateRequired.class,
            () -> s.publish(new PublishRequest("FREE", 3, cfg, "충분히 긴 사유", "unknown-token"), "boss"));
        assertEquals(PromptLabExceptions.GateRequired.EXPIRED, expired.reason());
        verify(versionRepo, never()).saveAndFlush(any());

        // 설정 해석 실패 = 400(이슈 목록)
        var bad = assertThrows(PromptLabExceptions.Invalid.class,
            () -> s.publish(new PublishRequest("FREE", 3, node("{\"blockz\":{}}"), "충분히 긴 사유", "t"), "boss"));
        assertEquals("CONFIG_PARSE", bad.result().errors().get(0).code());
        assertEquals(ErrorCode.PROMPT_LAB_INVALID_CONFIG, bad.getErrorCode());
    }

    @Test
    void publish_success_commitsThenResetsCooldownsConsumesTokenAndSwapsRuntime() throws Exception {
        PromptLabAdminService s = service("boss", tester);
        // 일반 칸 Claude effort만 — 실제 프롬프트 시험 대상 = NORMAL(일반 표본 방). 시크릿 칸까지 번지는 경우는 PromptLabGateTest
        JsonNode cfg = node("{\"slots\":{\"NORMAL\":{\"claude\":{\"effort\":\"medium\"}}}}");
        when(tester.callClaude(anyString(), anyString(), isNull(), any(), anyBoolean(), any(), anyString(), isNull()))
            .thenReturn(PromptLabGateTest.okResult("claude"));
        PromptLabGateJobs.GateJob job = s.gate("FREE", cfg, "boss");
        PromptLabGate.GateResult g = gateResult(job);
        assertTrue(g.passed(), g.failures().toString());
        assertEquals(PromptLabGateJobs.PASSED, job.status());
        assertThat(g.liveTests()).isNotEmpty().allMatch(PromptLabGate.LiveTest::ok);
        assertThat(g.dryRun().oracleCompared()).isEqualTo(2);
        // 감사 2행: 시작(작업 id) + 표본 방(작업 id·dry-run 방·실제 시험 방 — 외부 LLM 호출 전에)
        ArgumentCaptor<String> detail = ArgumentCaptor.forClass(String.class);
        verify(audit, times(2)).record(isNull(), eq("boss"), eq(PromptLabAdminService.ACTION_GATE), eq("PROMPT_LAB"), eq("FREE"),
            anyString(), detail.capture());
        assertThat(detail.getAllValues().get(0)).contains("\"jobId\":\"" + job.jobId() + "\"").contains("\"phase\":\"start\"");
        assertThat(detail.getAllValues().get(1)).contains("\"jobId\":\"" + job.jobId() + "\"").contains("\"phase\":\"samples\"")
            .contains("\"dryRunRoomIds\":[55]").contains("\"liveTestRoomIds\":[55]");
        assertThat(g.dryRun().roomIds()).containsExactly(55L);
        // 표본 방 감사가 표본 대화를 실은 외부 LLM 호출(gate_live)보다 먼저다(리뷰 하-6)
        org.mockito.InOrder order = inOrder(audit, tester);
        order.verify(audit).record(isNull(), eq("boss"), eq(PromptLabAdminService.ACTION_GATE), eq("PROMPT_LAB"), eq("FREE"),
            anyString(), contains("\"phase\":\"samples\""));
        order.verify(tester).callOpenRouter(anyString(), anyString(), isNull(), any(), any(), eq(PromptLabGate.PURPOSE_LIVE), any());

        PublishResponse r = s.publish(new PublishRequest("FREE", 0, cfg, "온도 실험 시작", g.gateToken()), "boss");
        assertEquals(1, r.versionNo());
        assertEquals(0, r.previousVersionNo());
        assertTrue(txm.commits >= 1);
        // 커밋 후: 런타임 교체, 바뀐 칸의 새 Claude 키(effort=medium) 초기화 — 코드 기본 키(effort=low)는 Anthropic 상태라 건드리지 않는다
        assertNotNull(runtime.snapshot("FREE"));
        assertEquals(1, runtime.snapshot("FREE").versionNo());
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Collection<ClaudeChatStreamClient.CooldownKey>> keys = ArgumentCaptor.forClass(Collection.class);
        verify(claude).resetCooldowns(keys.capture());
        assertThat(keys.getValue()).extracting(Object::toString).containsExactly(
            "claude-sonnet-5-5#thinking=adaptive,effort=medium");
        assertThat(r.cooldownsReset()).hasSize(1);
        // 감사: 저장(버전 서비스) — detailJson 첫 실사용
        verify(audit).record(isNull(), eq("boss"), eq(PromptLabVersionService.ACTION_SAVE), eq("PROMPT_LAB"), eq("FREE"),
            anyString(), argThat(d -> d.contains("\"toVersion\":1") && d.contains("changedSlots")));
        // 토큰은 1회용
        liveIs(1, "SAVE", PromptLabJson.write(PromptLabJson.fromTree(cfg)));
        var again = assertThrows(PromptLabExceptions.GateRequired.class,
            () -> s.publish(new PublishRequest("FREE", 1, cfg, "온도 실험 다시", g.gateToken()), "boss"));
        assertEquals(PromptLabExceptions.GateRequired.EXPIRED, again.reason());
    }

    @Test
    void mismatchedConfigAfterGate_is400_andNothingSaved() throws Exception {
        PromptLabAdminService s = service("boss", tester);
        PromptLabGate.GateResult g = gateResult(s.gate("FREE", node("{\"blocks\":{\"v1.soul_rules\":{\"enabled\":false}}}"), "boss"));
        assertTrue(g.passed());
        var ex = assertThrows(PromptLabExceptions.GateRequired.class, () -> s.publish(new PublishRequest("FREE", 0,
            node("{\"blocks\":{\"v1.emotion_guide\":{\"enabled\":false}}}"), "다른 설정 저장", g.gateToken()), "boss"));
        assertEquals(PromptLabExceptions.GateRequired.MISMATCH, ex.reason());
        verify(versionRepo, never()).saveAndFlush(any());
        verify(claude, never()).resetCooldowns(any());
    }

    @Test
    void clear_resetsOldLabKeyButNotCodeKey_afterCommit() {
        PromptLabAdminService s = service("boss", tester);
        liveIs(4, "SAVE", "{\"slots\":{\"NORMAL\":{\"claude\":{\"effort\":\"high\"}}}}");
        PublishResponse r = s.clear(new ClearRequest("FREE", 4, "코드 경로로 복귀"), "boss");
        assertEquals("CLEAR", r.kind());
        assertEquals(5, r.versionNo());
        verify(claude).resetCooldowns(argThat(c -> c.stream().map(Object::toString).toList().equals(List.of(
            "claude-sonnet-5-5#thinking=adaptive,effort=high"))));
    }

    @Test
    void reload_doesNotDegradeHealthySnapshotOnTransientDbError() {
        PromptLabAdminService s = service("boss", tester);
        liveIs(2, "SAVE", "{\"blocks\":{\"v1.soul_rules\":{\"enabled\":false}}}");
        runtime.loadAll();
        assertEquals(2, runtime.snapshot("FREE").versionNo());
        when(versionRepo.findTopByModeOrderByVersionNoDesc("FREE")).thenThrow(new RuntimeException("db blip"));
        PromptLabRuntime.ModeStatus st = s.reload("FREE", "boss");
        assertFalse(st.degraded());
        assertNotNull(runtime.snapshot("FREE"));
        assertEquals(2, runtime.snapshot("FREE").versionNo());
    }

    // ━━━━━━━━━━ 미리보기 ━━━━━━━━━━

    @Test
    void preview_isReadOnly_masksNicknameAndPersona_andMatchesCodePathWithoutConfig() {
        PromptLabAdminService s = service("boss", tester);
        PreviewResponse p = s.preview(new PreviewRequest("FREE", 55L, "NORMAL", null, null, null, null), "viewer");

        assertTrue(p.codePathIdentical());
        assertNull(p.firstDiff());
        String all = p.groups().stream().map(GroupText::text).reduce("", String::concat);
        assertThat(all).contains(PromptLabPreviewCollector.MASK_NICKNAME).contains(PromptLabPreviewCollector.MASK_PERSONA)
            .doesNotContain(NICK).doesNotContain(ROOM_NICK).doesNotContain(PERSONA);
        assertThat(p.groups()).extracting(GroupText::group).containsExactly("M1", "D", "O");
        assertThat(p.blocks()).filteredOn(b -> b.id().equals("v1.secret_mode")).extracting(BlockState::state).containsExactly("out_code");
        assertThat(p.chain().claude()).containsEntry("model", "claude-sonnet-5-5");
        assertThat(p.chain().labStages()).isEmpty();

        // 감사: 방 열람(열람 전에 기록)
        verify(audit).record(isNull(), eq("viewer"), eq(PromptLabAdminService.ACTION_ROOM_VIEW), eq("CHAT_ROOM"), eq("55"),
            anyString(), argThat(d -> d.contains("\"kind\":\"preview\"")));
        // 부수효과 0: 쓰기·턴 함수·메시지 조립·LLM·기록 없음, 방 엔티티는 읽기만
        verify(roomRepo).findById(55L);
        verifyNoMoreInteractions(roomRepo);
        verify(v1).fragments(any(), any(), any(), anyString(), anyBoolean());
        verify(v1).axes(any(), any(), any(), anyString(), anyBoolean());
        verifyNoMoreInteractions(v1);
        verify(v1Service).labEffectiveSecret(room);          // 시크릿 실효 판정(운영 턴과 같은 판정, 읽기)만
        verifyNoMoreInteractions(v1Service);
        verifyNoInteractions(v2, v2Service, circuit, tester, jdbc, legacyV1);
        verify(claude, never()).tryStream(any(), anyBoolean(), any(), any(), any());
        verify(claude, never()).testStream(any(), any(), anyLong());
        verify(claude, never()).resetCooldowns(any());
        verify(v1Provider, times(1)).getObject();
        verify(versionRepo, never()).saveAndFlush(any());
        for (Invocation inv : mockingDetails(room).getInvocations()) {
            String name = inv.getMethod().getName();
            assertTrue(name.startsWith("get") || name.startsWith("is") || name.startsWith("has"), "방 엔티티 변경 호출: " + name);
        }
        assertEquals(0, recorder.stats().enqueued());
    }

    @Test
    void preview_withDraft_showsDiffAndBlockStates() throws Exception {
        PromptLabAdminService s = service("boss", tester);
        when(v1Service.labEffectiveSecret(room)).thenReturn(true);   // 시크릿 칸은 시크릿 실효 방에서만
        PreviewResponse p = s.preview(new PreviewRequest("FREE", 55L, "SECRET", node(
            "{\"blocks\":{\"v1.soul_rules\":{\"enabled\":false},\"v1.emotion_guide\":{\"conditions\":[\"!secret\"]}}}"),
            null, null, null), "viewer");
        assertNull(p.codePathIdentical());   // 초안이 있으면 동일성 판정 대신 그룹별 차이
        assertThat(p.groups()).filteredOn(GroupText::differsFromCode).extracting(GroupText::group).containsExactly("M1");
        Map<String, String> states = new HashMap<>();
        p.blocks().forEach(b -> states.put(b.id(), b.state()));
        assertEquals("off", states.get("v1.soul_rules"));
        assertEquals("out_condition", states.get("v1.emotion_guide"));
        assertEquals("in", states.get("v1.secret_mode"));
        assertNull(p.chain().claude());      // 시크릿 칸 = Claude 없음
        assertTrue(p.roomSecretActive());
    }

    @Test
    void preview_rejectsTheaterRoomsAndModeMismatch() {
        PromptLabAdminService s = service("boss", tester);
        when(room.getChatMode()).thenReturn(ChatMode.THEATER);
        assertThrows(BusinessException.class, () -> s.preview(new PreviewRequest("FREE", 55L, "NORMAL", null, null, null, null), "v"));
        when(room.getChatMode()).thenReturn(ChatMode.STORY);
        assertThrows(BusinessException.class, () -> s.preview(new PreviewRequest("FREE", 55L, "NORMAL", null, null, null, null), "v"));
        assertThrows(BusinessException.class, () -> s.preview(new PreviewRequest("FREE", 55L, "WHAT", null, null, null, null), "v"));
    }

    // ━━━━━━━━━━ 시험 호출 ━━━━━━━━━━

    @Test
    void test_isRateLimitedPerAdmin_beforeAnyWork() {
        PromptLabAdminService s = service("boss", tester);
        when(limiter.isRateLimited("prompt-lab-test", "viewer", 5, 60)).thenReturn(true);
        assertThrows(RateLimitException.class,
            () -> s.test(new TestRequest("FREE", 55L, "NORMAL", null, "안녕", null, null, null), "viewer"));
        verifyNoInteractions(audit, roomRepo, tester);
    }

    @Test
    void test_openRouter_noFallbackNoCircuitNoCooldown_recordsTestRunWithoutKey() throws Exception {
        try (LocalSseServer server = new LocalSseServer()) {
            server.responseBody = "data: {\"model\":\"google/gemini-x-001\",\"choices\":[{\"delta\":{\"content\":\"{\\\"scenes\\\":[]}\"}}]}\n\n"
                + "data: {\"choices\":[{\"delta\":{},\"finish_reason\":\"stop\"}],\"usage\":{\"prompt_tokens\":120,"
                + "\"completion_tokens\":9,\"prompt_tokens_details\":{\"cached_tokens\":64}}}\n\ndata: [DONE]\n\n";
            OpenRouterStreamClient or = new OpenRouterStreamClient(props(server.baseUrl()), new ObjectMapper());
            PromptLabTester realTester = new PromptLabTester(claude, or, recorder);
            when(v1Service.labPreviewMessages(eq(55L), any(), any(), any(), any())).thenAnswer(inv -> {
                CharacterPromptAssembler.SystemPromptPayload p = inv.getArgument(1);
                return List.of(OpenAiMessage.system(p.staticRules()), OpenAiMessage.user("이전 대화 " + NICK),
                    OpenAiMessage.system(p.dynamicRules()), OpenAiMessage.system(p.outputFormat()));
            });
            PromptLabAdminService s = service("boss", realTester);
            TestResponse r = s.test(new TestRequest("FREE", 55L, "NORMAL",
                node("{\"slots\":{\"NORMAL\":{\"claude\":null,\"openrouter\":{\"temperature\":0.5}}}}"), "오늘 뭐 해?", null, null, null),
                "viewer");

            assertTrue(r.ok());
            assertTrue(r.parsed());
            assertEquals("openrouter", r.stage());
            assertEquals("google/gemini-x-001", r.responseModel());
            assertEquals(120, r.inputTokens());
            assertEquals(9, r.outputTokens());
            assertEquals(64, r.cachedTokens());
            assertEquals("stop", r.stopReason());
            assertEquals(5, r.messageCount());

            // 보낸 요청: 칸 값 + AI Studio 고정(서킷 미사용, 데드라인 없음) + 유저 메시지가 D·O 앞
            assertThat(server.bodies).hasSize(1);
            JsonNode sent = JSON.readTree(server.bodies.get(0));
            assertEquals(0.5, sent.get("temperature").asDouble());
            assertEquals("google-ai-studio", sent.get("provider").get("order").get(0).asText());
            assertEquals("오늘 뭐 해?", sent.get("messages").get(2).get("content").asText());
            verifyNoInteractions(circuit);
            verify(claude, never()).tryStream(any(), anyBoolean(), any(), any(), any());
            verify(claude, never()).testStream(any(), any(), anyLong());
            verify(claude, never()).resetCooldowns(any());

            // 실행 기록: kind=TEST, 본문 = 가림 + 키 없음
            recorder.flush();
            @SuppressWarnings("unchecked")
            ArgumentCaptor<Collection<PromptLabRunRecorder.RunRow>> rows = ArgumentCaptor.forClass(Collection.class);
            verify(jdbc).batchUpdate(eq(PromptLabRunRecorder.INSERT_SQL), rows.capture(), anyInt(),
                any(ParameterizedPreparedStatementSetter.class));
            PromptLabRunRecorder.RunRow row = rows.getValue().iterator().next();
            assertEquals("TEST", row.kind());
            assertEquals("NORMAL", row.slot());
            assertNull(row.versionNo());
            assertEquals(64, row.cachedTokens());
            assertThat(row.requestBody()).contains("admin_test").contains("\"temperature\":0.5")
                .doesNotContain("test-key").doesNotContain("Bearer").doesNotContain(NICK).doesNotContain(ROOM_NICK)
                .doesNotContain("대학생").contains(PromptLabPreviewCollector.MASK_PERSONA);
            verify(audit).record(isNull(), eq("viewer"), eq(PromptLabAdminService.ACTION_TEST), eq("CHAT_ROOM"), eq("55"),
                anyString(), anyString());
        }
    }

    @Test
    void test_claudeStage_usesTestPathOnly_andSecretSlotNeverCallsClaude() throws Exception {
        PromptLabTester realTester = new PromptLabTester(claude, mock(OpenRouterStreamClient.class), recorder);
        when(claude.enabled()).thenReturn(true);
        when(claude.testStream(any(), any(), anyLong())).thenReturn(new ClaudeChatStreamClient.TestResult(true,
            "{\"scenes\":[{\"dialogue\":\"" + ROOM_NICK + " 안녕\"}]}", "end_turn", "claude-sonnet-5-5", 800, 50, 600, 900, 300, null, null));
        when(claude.describeRequest(any(), any())).thenReturn(new LinkedHashMap<>(Map.of("model", "claude-sonnet-5-5")));
        when(v1Service.labPreviewMessages(eq(55L), any(), any(), any(), any())).thenReturn(List.of(OpenAiMessage.system("s"),
            OpenAiMessage.system("d"), OpenAiMessage.system("o")));
        PromptLabAdminService s = service("boss", realTester);

        TestResponse r = s.test(new TestRequest("FREE", 55L, "NORMAL", null, "안녕", null, null, null), "viewer");
        assertEquals("claude", r.stage());
        assertTrue(r.ok());
        assertTrue(r.parsed());
        assertThat(r.responseHead()).contains(PromptLabPreviewCollector.MASK_NICKNAME).doesNotContain(ROOM_NICK);
        verify(claude).testStream(eq(new ClaudeCall("claude-sonnet-5-5", "adaptive", "low", 6144)), any(), anyLong());
        verify(claude, never()).tryStream(any(), anyBoolean(), any(), any(), any());
        verify(claude, never()).resetCooldowns(any());
        verifyNoInteractions(circuit);

        when(v1Service.labEffectiveSecret(room)).thenReturn(true);
        TestResponse secret = s.test(new TestRequest("FREE", 55L, "SECRET", null, "안녕", "claude", null, null), "viewer");
        assertFalse(secret.ok());
        assertEquals("secret_slot", secret.errorKind());
        verify(claude, times(1)).testStream(any(), any(), anyLong());
    }
    // ━━━━━━━━━━ [1단계 수리] 시크릿 실효 상태 · 극장 배치 · 섀도 토글 ━━━━━━━━━━

    @Test
    void previewAndTest_slotSecretnessMustMatchRoomsEffectiveSecretState() throws Exception {
        PromptLabAdminService s = service("boss", tester);
        // 시크릿 실효 방 + 일반 칸 = 400(시크릿 방 대화를 Claude·일반 칸 모델로 보내지 않는다 — 리뷰 중-3)
        when(v1Service.labEffectiveSecret(room)).thenReturn(true);
        var ex = assertThrows(BusinessException.class,
            () -> s.test(new TestRequest("FREE", 55L, "NORMAL", null, "안녕", null, null, null), "viewer"));
        assertEquals(ErrorCode.BAD_REQUEST, ex.getErrorCode());
        assertThat(ex.getMessage()).contains("SECRET·SECRET_BOOST");
        assertThrows(BusinessException.class,
            () -> s.test(new TestRequest("FREE", 55L, "BOOST", null, "안녕", "openrouter", null, null), "viewer"));
        assertThrows(BusinessException.class,
            () -> s.preview(new PreviewRequest("FREE", 55L, "NORMAL", null, null, null, null), "viewer"));
        verifyNoInteractions(tester);
        verify(claude, never()).testStream(any(), any(), anyLong());
        // 시크릿 플래그만 켜지고 접근권이 없는 방(실효 off) + 시크릿 칸 = 400
        when(room.isSecretModeActive()).thenReturn(true);
        when(v1Service.labEffectiveSecret(room)).thenReturn(false);
        var ex2 = assertThrows(BusinessException.class,
            () -> s.preview(new PreviewRequest("FREE", 55L, "SECRET", null, null, null, null), "viewer"));
        assertThat(ex2.getMessage()).contains("NORMAL·BOOST");
        // 맞는 칸은 통과
        assertFalse(s.preview(new PreviewRequest("FREE", 55L, "NORMAL", null, null, null, null), "viewer").roomSecretActive());
    }

    // ━━━━━━━━━━ [3단계] 극장 배치 defaults·미리보기·시험 ━━━━━━━━━━

    private PromptLabAdminService theaterService(TheaterLabFixture fx) {
        PromptLabVersionService versionService = new PromptLabVersionService(versionRepo, runtime, audit);
        return new PromptLabAdminService(versionService, versionRepo, runtime, codeDefaults, gate, collector, tester,
            mock(PromptLabMetricsService.class), recorder, claude, circuit, mock(ChatModelChain.class),
            mock(PromptLabAssembler.class), audit, limiter, txm, "boss", PromptLabDbWorker.direct(), shadowCmp,
            new PromptLabGateJobs(Runnable::run, gate::consume, System::currentTimeMillis), fx.inputs);
    }

    @Test
    void theaterDefaults_slotsSamplesOverrideAndApplyNote() {
        PromptLabAdminService s = theaterService(new TheaterLabFixture());
        DefaultsResponse d = s.defaults("THEATER_BATCH");
        assertThat(d.slots()).extracting(SlotInfo::slot).containsExactly("NORMAL", "BOOST");
        assertThat(d.slots().get(1).defaultParent()).isEqualTo("NORMAL");
        assertThat(d.secretSlots()).isEmpty();
        assertThat(d.claudeAllowed()).isFalse();
        assertThat(d.characterModelOverrideDefault()).isFalse();
        assertThat(d.samples()).extracting(SampleInfo::id).containsExactly("s_act1_first_1h", "s_act1_mid_3h_minor_cmd",
            "s_act2_2h_major_choice", "s_act4_3h_climax_cmd", "s_act4_2h_none");
        assertThat(d.applyNote()).contains("다음 배치 생성부터").contains("6시간");
        assertThat(d.groups()).containsExactly("S", "D", "O", "U");
        assertThat(d.blocks()).extracting(BlockInfo::id).contains("th.recent_scenes", "th.trigger");
        assertThat(d.blocks().stream().filter(b -> b.id().equals("th.trigger")).findFirst().orElseThrow().template())
            .isEqualTo("Generate the next batch now.");
        assertThat(d.slots().get(0).claude()).isNull();
        assertThat(d.slots().get(0).openrouter()).containsEntry("temperature", 0.9).containsEntry("maxTokens", 4000)
            .containsEntry("characterModelOverride", false).containsEntry("model", null);
        DefaultsResponse free = s.defaults("FREE");
        assertThat(free.characterModelOverrideDefault()).isNull();
        assertThat(free.samples()).isEmpty();
        assertThat(free.applyNote()).isNull();
    }

    @Test
    void theaterPreview_sample_identicalToCodePath_auditedAsSample_noLlm() throws Exception {
        PromptLabAdminService s = theaterService(new TheaterLabFixture());
        PreviewResponse p = s.preview(new PreviewRequest("THEATER_BATCH", null, "NORMAL", null, null, null, null,
            "s_act1_mid_3h_minor_cmd"), "viewer");
        assertThat(p.codePathIdentical()).isTrue();
        assertThat(p.firstDiff()).isNull();
        assertThat(p.groups()).extracting(GroupText::group).containsExactly("S", "D", "O", "U");
        assertThat(p.groups().get(3).text()).isEqualTo("Generate the next batch now.");
        assertThat(p.sampleId()).isEqualTo("s_act1_mid_3h_minor_cmd");
        assertThat(p.roomSecretActive()).isFalse();
        TheaterInfo t = p.theater();
        assertThat(t.heroineCount()).isEqualTo(3);
        assertThat(t.branchLevel()).isEqualTo("MINOR");
        assertThat(t.directorCommandActive()).isTrue();
        assertThat(t.recentScenesPresent()).isTrue();
        assertThat(t.codeModel()).isEqualTo(TheaterLabFixture.FLASH);
        assertThat(t.requestModel()).isEqualTo(TheaterLabFixture.FLASH);
        assertThat(t.maxTokens()).isEqualTo(4000);
        assertThat(t.temperature()).isEqualTo(0.9);
        assertThat(p.chain().claude()).isNull();
        assertThat(p.chain().labStages()).isEmpty();
        assertThat(p.notes()).anyMatch(n -> n.contains("다음 배치 생성부터"));
        verify(audit).record(isNull(), eq("viewer"), eq(PromptLabAdminService.ACTION_ROOM_VIEW), eq("PROMPT_LAB_SAMPLE"),
            eq("s_act1_mid_3h_minor_cmd"), anyString(), anyString());
        verifyNoInteractions(tester);

        // 설정 적용: 칸 모델이 이기면 요청 모델이 바뀌고, 트리거 편집은 U에만
        PreviewResponse q = s.preview(new PreviewRequest("THEATER_BATCH", null, "BOOST", node(
            "{\"slots\":{\"NORMAL\":{\"characterModelOverride\":true,\"openrouter\":{\"model\":\"openai/gpt-x\"}}},"
                + "\"blocks\":{\"th.trigger\":{\"text\":\"배치를 만들어라 — {{char}}\"}}}"), null, null, null, "s_act4_2h_none"), "viewer");
        assertThat(q.codePathIdentical()).isNull();   // 설정이 있으면 대조값 없음
        // [리드 결정 중-1] BOOST는 NORMAL의 우선 해제·모델을 상속하지 않는다 — 캐릭터 모델 그대로 + 안내 한 줄
        assertThat(q.theater().requestModel()).isEqualTo(TheaterLabFixture.FLASH);
        assertThat(q.theater().characterModelOverride()).isFalse();
        assertThat(q.chain().labStages()).isEmpty();
        assertThat(q.notes()).contains(PromptLabValidator.BOOST_KEEPS_NOTE);
        assertThat(q.warnings()).extracting(PromptLabValidator.Issue::code).contains(PromptLabValidator.THEATER_BOOST_KEEPS_CODE_MODEL);
        PreviewResponse n = s.preview(new PreviewRequest("THEATER_BATCH", null, "NORMAL", node(
            "{\"slots\":{\"NORMAL\":{\"characterModelOverride\":true,\"openrouter\":{\"model\":\"openai/gpt-x\"}}}}"), null, null, null,
            "s_act4_2h_none"), "viewer");
        assertThat(n.theater().requestModel()).isEqualTo("openai/gpt-x");
        assertThat(n.chain().labStages()).containsExactly("openrouter");
        assertThat(q.groups().get(3).text()).startsWith("배치를 만들어라 — ");
        assertThat(q.groups().get(3).differsFromCode()).isTrue();
        assertThat(q.groups().get(0).differsFromCode()).isFalse();
    }

    @Test
    void theaterPreviewAndTest_requestErrors() throws Exception {
        PromptLabAdminService s = theaterService(new TheaterLabFixture());
        for (PreviewRequest bad : List.of(
            new PreviewRequest("THEATER_BATCH", null, "NORMAL", null, null, null, null, null),       // 대상 없음
            new PreviewRequest("THEATER_BATCH", 5L, "NORMAL", null, null, null, null, "s_act4_2h_none"), // 둘 다
            new PreviewRequest("THEATER_BATCH", null, "NORMAL", null, null, null, null, "nope"),       // 모르는 표본
            new PreviewRequest("THEATER_BATCH", null, "SECRET", null, null, null, null, "s_act4_2h_none"), // 극장엔 시크릿 칸 없음
            new PreviewRequest("FREE", 55L, "NORMAL", null, null, null, null, "s_act4_2h_none"))) {   // sampleId는 극장 전용
            var ex = assertThrows(BusinessException.class, () -> s.preview(bad, "viewer"), bad.toString());
            assertEquals(ErrorCode.BAD_REQUEST, ex.getErrorCode());
        }
        // 정적 검증 오류는 400 + 이슈(극장 칸은 model·temperature·maxTokens만)
        assertThrows(PromptLabExceptions.Invalid.class, () -> s.preview(new PreviewRequest("THEATER_BATCH", null, "NORMAL",
            node("{\"slots\":{\"NORMAL\":{\"openrouter\":{\"frequencyPenalty\":0.2}}}}"), null, null, null, "s_act4_2h_none"), "viewer"));
        var stage = assertThrows(BusinessException.class, () -> s.test(new TestRequest("THEATER_BATCH", null, "NORMAL", null, null,
            "claude", null, null, "s_act4_2h_none"), "viewer"));
        assertThat(stage.getMessage()).contains("openrouter");
        verifyNoInteractions(tester);
    }

    @Test
    void theaterTest_sample_callsBatchPathWithLabParams_reportsLiveParse() throws Exception {
        PromptLabAdminService s = theaterService(new TheaterLabFixture());
        when(tester.callTheater(anyString(), isNull(), anyString(), anyString(), anyString(), anyInt(), anyDouble(), anyString(), any(),
            anyString())).thenReturn(PromptLabGateTest.okResult("openrouter"));
        TestResponse r = s.test(new TestRequest("THEATER_BATCH", null, "NORMAL",
            node("{\"slots\":{\"NORMAL\":{\"openrouter\":{\"maxTokens\":6000,\"temperature\":0.4}}}}"), "무시될 메시지", null, null, null,
            "s_act2_2h_major_choice"), "viewer");
        assertThat(r.ok()).isTrue();
        assertThat(r.liveParsed()).isTrue();
        assertThat(r.sceneCount()).isEqualTo(1);
        assertThat(r.messageCount()).isEqualTo(2);
        assertThat(r.sampleId()).isEqualTo("s_act2_2h_major_choice");
        assertThat(r.theater().branchContextActive()).isTrue();
        assertThat(r.notes()).anyMatch(n -> n.contains("message는 쓰지 않았다"));
        verify(tester).callTheater(eq("NORMAL"), isNull(), eq(TheaterLabFixture.FLASH), argThat(sys -> sys.contains("# 🎲 User's Branch Choice")),
            eq("Generate the next batch now."), eq(6000), eq(0.4), eq("admin_test"), any(), eq("test:sample:s_act2_2h_major_choice"));
        verify(audit).record(isNull(), eq("viewer"), eq(PromptLabAdminService.ACTION_TEST), eq("PROMPT_LAB_SAMPLE"),
            eq("s_act2_2h_major_choice"), anyString(), anyString());
    }

    @Test
    void theaterBatch_gatePublishRevert_noLonger400_stage3() throws Exception {
        // [3단계] 극장 배치도 연결됐다 — 게이트는 작업으로 접수되고, 저장은 일반 규칙(게이트 토큰)으로만 막힌다
        PromptLabAdminService s = service("boss", tester);
        JsonNode cfg = node("{\"slots\":{\"NORMAL\":{\"openrouter\":{\"temperature\":0.9}}}}");
        var ex = assertThrows(PromptLabExceptions.GateRequired.class,
            () -> s.publish(new PublishRequest("THEATER_BATCH", 0, cfg, "극장 배치 저장", "t"), "boss"));
        assertThat(ex.getMessage()).doesNotContain("3단계");
        verify(versionRepo, never()).saveAndFlush(any());
        assertTrue(s.validate("THEATER_BATCH", cfg).ok());
        assertThat(s.validate("THEATER_BATCH", node("{\"slots\":{\"NORMAL\":{\"openrouter\":{\"routing\":\"openrouter_auto\"}}}}")).ok())
            .isFalse();
    }

    @Test
    void shadowToggle_requiresPublisher_andIsAudited() {
        PromptLabAdminService s = service("boss", tester);
        when(shadowCmp.snapshot()).thenReturn(Map.of("enabled", true));
        when(shadowCmp.setEnabled(false)).thenReturn(Map.of("enabled", false));
        assertThrows(PromptLabExceptions.NotPublisher.class, () -> s.setShadow(false, "viewer"));
        verify(shadowCmp, never()).setEnabled(anyBoolean());
        verifyNoInteractions(audit);

        assertEquals(false, s.setShadow(false, "boss").get("enabled"));
        verify(shadowCmp).setEnabled(false);
        verify(audit).record(isNull(), eq("boss"), eq(PromptLabAdminService.ACTION_SHADOW_TOGGLE), eq("PROMPT_LAB"), eq("shadow"),
            anyString(), argThat(d -> d.contains("\"from\":true") && d.contains("\"to\":false")));
    }

    @Test
    void liveAndStatus_surfaceShadowSinceBoot() {
        PromptLabAdminService s = service("boss", tester);
        when(shadowCmp.sinceBoot("FREE")).thenReturn(Map.of("compared", 42L, "mismatched", 0L));
        when(shadowCmp.sinceBoot("STORY")).thenReturn(Map.of("compared", 7L, "mismatched", 1L));
        when(shadowCmp.snapshot()).thenReturn(Map.of("enabled", true));
        LiveResponse live = s.live("FREE", "boss");
        assertThat(live.shadow()).containsEntry("compared", 42L).containsEntry("minComparedForGate", PromptLabGate.SHADOW_MIN_COMPARED);
        when(claude.cooldownStatuses()).thenReturn(List.of());
        StatusResponse st = s.status();
        assertThat(st.shadow()).containsKeys("FREE", "STORY", "enabled");
    }

    /** [수리 리뷰 하-8] 시크릿 실효 판정이 예외(캐릭터 없는 방 등)면 500이 아니라 400. */
    @Test
    void effectiveSecretFailure_is400() {
        PromptLabAdminService s = service("boss", tester);
        when(v1Service.labEffectiveSecret(room)).thenThrow(new NullPointerException("character"));
        var ex = assertThrows(BusinessException.class,
            () -> s.preview(new PreviewRequest("FREE", 55L, "NORMAL", null, null, null, null), "viewer"));
        assertEquals(ErrorCode.BAD_REQUEST, ex.getErrorCode());
    }

    /** [2단계 통합] GET defaults가 시크릿 칸 허용 접두어를 싣는다(화면 즉시 검사 — 판정은 서버). */
    @Test
    void defaults_exposeSecretModelPrefixes() {
        PromptLabAdminService s = service("boss", tester);
        assertEquals(List.of("google/"), s.defaults("FREE").secretModelPrefixes());
        assertEquals(runtime.secretPolicy().prefixes(), s.defaults("STORY").secretModelPrefixes());
    }
}
