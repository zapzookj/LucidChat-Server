package com.spring.aichat.service.promptlab;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.spring.aichat.config.ClaudeConsoleProperties;
import com.spring.aichat.config.OpenAiProperties;
import com.spring.aichat.domain.character.Character;
import com.spring.aichat.domain.character.CharacterRepository;
import com.spring.aichat.domain.chat.ChatRoom;
import com.spring.aichat.domain.enums.BranchLevel;
import com.spring.aichat.domain.enums.ChatMode;
import com.spring.aichat.domain.enums.WorldId;
import com.spring.aichat.domain.promptlab.PromptLabVersion;
import com.spring.aichat.domain.promptlab.PromptLabVersionRepository;
import com.spring.aichat.domain.theater.*;
import com.spring.aichat.domain.user.User;
import com.spring.aichat.dto.theater.TheaterResponses.SceneBatch;
import com.spring.aichat.exception.ExternalApiException;
import com.spring.aichat.external.OpenRouterClient;
import com.spring.aichat.security.PromptInjectionGuard;
import com.spring.aichat.service.illustration.BackgroundGenerationService;
import com.spring.aichat.service.payment.BoostModeResolver;
import com.spring.aichat.service.prompt.TheaterPromptAssembler;
import com.spring.aichat.service.prompt.fragment.PromptShadowComparator;
import com.spring.aichat.service.prompt.legacy.LegacyTheaterPromptAssembler;
import com.spring.aichat.service.story.WorldView;
import com.spring.aichat.service.story.WorldViewService;
import com.spring.aichat.service.theater.*;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static com.spring.aichat.service.promptlab.TheaterBatchRequestIdentityTest.expected;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * [프롬프트 실험실 3단계] TheaterBatchGenerator ↔ 실험실 런타임 통합 — 실제 OpenRouterClient가 로컬 서버로 보낸 요청 바이트로 판정한다.
 *
 * <ul>
 *   <li>결정 2: 설정 없음·킬 스위치 → 요청 = 오늘 바이트(오라클 = 동결 LegacyTheaterPromptAssembler + 생성기 이음, 손으로 쓴 본문 형태),
 *       리졸버 모델(캐릭터 모델)·4000·0.9·같은 트리거, 예외 문구 그대로.</li>
 *   <li>결정 3: characterModelOverride 꺼짐이면 칸 모델 무시, 켜짐이면 칸 모델·온도·예산.</li>
 *   <li>결정 4: 실험실 4xx·파싱 실패·검증 실패 → 코드 경로 1회 재시도(바이트 = 코드 요청), 배치 유지, 사유 기록. 효과 없는 설정은 재시도 없음.</li>
 *   <li>결정 5: 캐시 본문에 생성 버전, 실행 기록 LIVE·run_key.</li>
 * </ul>
 */
class TheaterBatchGeneratorLabTest {

    static final String FLASH = "google/gemini-3-flash-preview";
    static final String TRIGGER = TheaterBatchGenerator.BATCH_TRIGGER;
    static final String OK_BATCH = "{\"batch_meta\":{\"speaker_heroine_slug\":\"rosetta\"},\"scenes\":[{\"narration\":\"n\","
        + "\"dialogue\":\"d\",\"speaker\":\"rosetta\",\"emotion\":\"NEUTRAL\"}],\"rolling_summary\":\"RS\"}";
    static final String EMPTY_BATCH = "{\"scenes\":[]}";

    /** 응답을 순서대로 내주는 로컬 서버(마지막 응답 반복). */
    static final class SeqServer implements AutoCloseable {
        final HttpServer server;
        final List<String> bodies = new CopyOnWriteArrayList<>();
        final List<Object[]> responses = new CopyOnWriteArrayList<>();
        final AtomicInteger next = new AtomicInteger();

        SeqServer() throws Exception {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/chat/completions", ex -> {
                bodies.add(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                int i = Math.min(next.getAndIncrement(), responses.size() - 1);
                Object[] r = responses.get(i);
                byte[] out = ((String) r[1]).getBytes(StandardCharsets.UTF_8);
                ex.sendResponseHeaders((Integer) r[0], out.length);
                try (OutputStream os = ex.getResponseBody()) {
                    os.write(out);
                }
            });
            server.start();
        }

        SeqServer reply(int status, String content) {
            responses.add(new Object[]{status, status == 200 ? envelope(content) : "{\"error\":{\"message\":\"bad\"}}"});
            return this;
        }

        String baseUrl() {
            return "http://127.0.0.1:" + server.getAddress().getPort();
        }

        @Override
        public void close() {
            server.stop(0);
        }
    }

    static String envelope(String content) {
        try {
            return "{\"model\":\"resp-model\",\"choices\":[{\"message\":{\"role\":\"assistant\",\"content\":"
                + new ObjectMapper().writeValueAsString(content) + "},\"finish_reason\":\"stop\"}],"
                + "\"usage\":{\"prompt_tokens\":100,\"completion_tokens\":50}}";
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    // ── 픽스처 ──
    final PromptInjectionGuard guard = new PromptInjectionGuard();
    final ObjectMapper mapper = new ObjectMapper().configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
    final TheaterPromptAssembler theaterAssembler = new TheaterPromptAssembler(guard, mapper);
    final LegacyTheaterPromptAssembler legacy = new LegacyTheaterPromptAssembler(guard, mapper);
    final TheaterDirectorEngine director = mock(TheaterDirectorEngine.class);
    final TheaterBatchCacheService cache = mock(TheaterBatchCacheService.class);
    final WorldViewService worlds = mock(WorldViewService.class);
    final TheaterHeroineAffectionRepository affections = mock(TheaterHeroineAffectionRepository.class);
    final TheaterSceneLogRepository sceneLogs = mock(TheaterSceneLogRepository.class);
    final PromptShadowComparator shadow = mock(PromptShadowComparator.class);
    final PromptLabRunRecorder recorder = mock(PromptLabRunRecorder.class);
    final PromptLabEarlyWatch earlyWatch = mock(PromptLabEarlyWatch.class);
    final PromptLabVersionRepository versions = mock(PromptLabVersionRepository.class);
    final PromptLabAssembler labAssembler = mock(PromptLabAssembler.class);
    WorldView world;
    Character rosetta, sierra;
    ChatRoom room;
    User user;
    TheaterState state;
    List<TheaterHeroineAffection> cast;
    List<TheaterSceneLog> logs;
    SeqServer server;
    PromptLabRuntime runtime;
    SlotCodeDefaults codeDefaults;

    @BeforeEach
    void setUp() throws Exception {
        server = new SeqServer();
        world = mock(WorldView.class);
        when(world.displayName()).thenReturn("판타지 아카데미 \"%s\"");
        when(world.tagline()).thenReturn("마법 🌙");
        when(world.description()).thenReturn("설명 {{char}} $1");
        when(world.moodKeywords()).thenReturn("고요함");
        when(world.isUgc()).thenReturn(false);
        rosetta = new Character("로제타", "rosetta", "", FLASH);
        sierra = new Character("시에라", "sierra", "", FLASH);
        ReflectionTestUtils.setField(rosetta, "id", 101L);
        ReflectionTestUtils.setField(sierra, "id", 102L);
        user = User.local("u1", null, "닉네임", null);
        ReflectionTestUtils.setField(user, "id", 9L);
        room = new ChatRoom(user, rosetta, ChatMode.THEATER);
        ReflectionTestUtils.setField(room, "id", 77L);
        state = TheaterState.create(room, WorldId.FANTASY_ACADEMY, "레오", null, "페르소나 %s", null);
        state.assignChapterTargetScenes(30);
        state.addScenes(10);
        cast = List.of(TheaterHeroineAffection.create(room, rosetta), TheaterHeroineAffection.create(room, sierra));
        logs = List.of(
            TheaterSceneLog.builder().chapterNumber(1).sceneSeqInChapter(9).narration("밤이 깊었다 \"q\"").dialogue("가자").speakerName("로제타").build(),
            TheaterSceneLog.builder().chapterNumber(1).sceneSeqInChapter(8).narration("비가 그쳤다").speakerName("레오").build());

        when(worlds.resolve(any())).thenReturn(world);
        when(affections.findByRoom_Id(77L)).thenReturn(cast);
        when(director.decideNextSpeakerHeroine(any(ChatRoom.class), any(TheaterState.class), any())).thenReturn(rosetta);
        when(director.generateChapterPlanHint(any(), any())).thenReturn("HINT %s {{batch_size}}\n");
        when(director.decideBranchAfterBatch(any(), anyInt(), anyInt())).thenReturn(BranchLevel.MINOR);
        when(director.isLastChapterOfAct(any())).thenReturn(false);
        when(cache.getRollingSummary(77L)).thenReturn(Optional.of("SUM 100%"));
        when(cache.consumeActiveDirectorCommand(77L)).thenReturn(Optional.empty());
        when(sceneLogs.findTop30ByRoomIdAndGlobalSceneSeqLessThanOrderByGlobalSceneSeqDesc(77L, 10L)).thenReturn(logs);
        when(shadow.compareTheater(any(), any())).thenAnswer(inv -> inv.getArgument(1));

        OpenAiProperties props = new OpenAiProperties("test-key", server.baseUrl(), FLASH, "google/pro", null, "https://ref.test", "title");
        codeDefaults = new SlotCodeDefaults(new ClaudeConsoleProperties("", null, null, null, null, null, null, null),
            new BoostModeResolver(props));
        runtime = new PromptLabRuntime(versions, true, codeDefaults);
    }

    @AfterEach
    void tearDown() {
        server.close();
    }

    TheaterBatchGenerator generator(PromptLabRuntime rt) {
        OpenAiProperties props = new OpenAiProperties("test-key", server.baseUrl(), FLASH, "google/pro", null, "https://ref.test", "title");
        TheaterBatchLab lab = new TheaterBatchLab(rt, codeDefaults, labAssembler, theaterAssembler, recorder, earlyWatch);
        return new TheaterBatchGenerator(new com.spring.aichat.external.HeavyJsonClient(new OpenRouterClient(mapper, props, null), null, mapper), theaterAssembler, shadow, cache, director,
            worlds, mock(CharacterRepository.class), affections, sceneLogs, mock(TheaterDirectorNoteRepository.class),
            mock(TheaterAutoNoteService.class), mock(BackgroundGenerationService.class), props, mapper,
            new TheaterModelResolver(props), lab);
    }

    /** 오늘 운영 system — 동결 오라클 S·D·O + 생성기 이음(D 뒤 "\n\n" + 최근 씬, 그룹 사이 "\n\n"). */
    String todaysSystem() {
        var p = legacy.assembleBatchPrompt(new LegacyTheaterPromptAssembler.AssemblyContext(room, state, world, rosetta, cast,
            "SUM 100%", "HINT %s {{batch_size}}\n", null, 8, false, "MINOR", null));
        String recent = TheaterBatchGenerator.renderRecentScenes(logs);
        assertNotNull(recent);
        return p.staticRules() + "\n\n" + p.dynamicRules() + "\n\n" + recent + "\n\n" + p.outputFormat();
    }

    void live(int versionNo, String json) {
        runtime.publish(PromptLabCatalog.THEATER_BATCH, PromptLabVersion.of(PromptLabCatalog.THEATER_BATCH, versionNo, "SAVE",
            json, null, "boss", "theater test"));
        assertNotNull(runtime.snapshot(PromptLabCatalog.THEATER_BATCH), "라이브 설정이 검증을 통과해 적용돼야 한다: " + json);
    }

    PromptLabRunRecorder.RunRow recorded() {
        ArgumentCaptor<PromptLabRunRecorder.RunRow> row = ArgumentCaptor.forClass(PromptLabRunRecorder.RunRow.class);
        verify(recorder).enqueue(row.capture());
        return row.getValue();
    }

    // ━━━━━━━━━━ 결정 2 — 설정 없음·킬 스위치 = 오늘 바이트 ━━━━━━━━━━

    @Test
    void noLiveConfig_requestIsTodaysBytes_cacheVersion0_recordedLive() throws Exception {
        server.reply(200, OK_BATCH);
        SceneBatch b = generator(runtime).generateNextBatch(new TheaterBatchGenerator.GenerateParams(room, state, null, null, false, false));
        assertThat(server.bodies).containsExactly(expected(FLASH, todaysSystem(), TRIGGER, 4000, 0.9));
        assertThat(b.scenes()).hasSize(1);
        verify(cache).putBatch(eq(77L), eq(0), any(SceneBatch.class), eq(0), isNull());
        verify(cache, never()).putBatch(anyLong(), anyInt(), any(SceneBatch.class));
        PromptLabRunRecorder.RunRow r = recorded();
        assertThat(r.mode()).isEqualTo("THEATER_BATCH");
        assertThat(r.kind()).isEqualTo("LIVE");
        assertThat(r.slot()).isEqualTo("NORMAL");
        assertThat(r.versionNo()).isZero();
        assertThat(r.success()).isTrue();
        assertThat(r.fallbackUsed()).isFalse();
        assertThat(r.requestModel()).isEqualTo(FLASH);
        assertThat(r.responseModel()).isEqualTo("resp-model");
        assertThat(r.inputTokens()).isEqualTo(100);
        assertThat(r.runKey()).isEqualTo("room:77/a1/c1/b0");
        assertThat(r.requestBody()).isNull();
        verifyNoInteractions(earlyWatch, labAssembler);
    }

    @Test
    void killSwitch_ignoresLiveRow_requestIsTodaysBytes() throws Exception {
        PromptLabRuntime off = new PromptLabRuntime(versions, false, codeDefaults);
        off.publish(PromptLabCatalog.THEATER_BATCH, PromptLabVersion.of(PromptLabCatalog.THEATER_BATCH, 4, "SAVE",
            "{\"slots\":{\"NORMAL\":{\"characterModelOverride\":true,\"openrouter\":{\"model\":\"openai/gpt-x\",\"temperature\":0.3}}},"
                + "\"blocks\":{\"th.trigger\":{\"text\":\"다른 트리거\"}}}", null, "boss", "kill switch"));
        server.reply(200, OK_BATCH);
        generator(off).generateNextBatch(new TheaterBatchGenerator.GenerateParams(room, state, null, null, false, false));
        assertThat(server.bodies).containsExactly(expected(FLASH, todaysSystem(), TRIGGER, 4000, 0.9));
        assertThat(recorded().versionNo()).isZero();
    }

    @Test
    void noLiveConfig_failuresKeepTodaysExceptions() {
        server.reply(500, "");
        ExternalApiException e = assertThrows(ExternalApiException.class, () -> generator(runtime)
            .generateNextBatch(new TheaterBatchGenerator.GenerateParams(room, state, null, null, false, false)));
        assertThat(e.getMessage()).isEqualTo("Theater 배치 생성에 실패했습니다: LLM 호출 실패 (HTTP 500)");
        assertThat(server.bodies).hasSize(1);   // HTTP 오류 재시도 없음(종전 그대로)
        assertThat(recorded().errorKind()).isEqualTo("5xx");

        server.bodies.clear();
        server.responses.clear();
        server.next.set(0);
        clearInvocations(recorder);
        server.reply(200, EMPTY_BATCH);
        ExternalApiException v = assertThrows(ExternalApiException.class, () -> generator(runtime)
            .generateNextBatch(new TheaterBatchGenerator.GenerateParams(room, state, null, null, false, false)));
        assertThat(v.getMessage()).isEqualTo("배치에 씬이 없습니다.");   // validateBatch 예외는 감싸지 않는다(종전: try 밖)
        assertThat(recorded().errorKind()).isEqualTo("parse");

        server.bodies.clear();
        server.responses.clear();
        server.next.set(0);
        server.reply(200, "not json at all");
        ExternalApiException p = assertThrows(ExternalApiException.class, () -> generator(runtime)
            .generateNextBatch(new TheaterBatchGenerator.GenerateParams(room, state, null, null, false, false)));
        assertThat(p.getMessage()).startsWith("Theater 배치 생성에 실패했습니다: 배치 JSON 파싱 실패: ");
        verify(cache, never()).putBatch(anyLong(), anyInt(), any(SceneBatch.class), anyInt(), any());
    }

    // ━━━━━━━━━━ 결정 3 — 모델 우선순위 ━━━━━━━━━━

    @Test
    void overrideOff_slotModelIgnored_paramsApplied() throws Exception {
        live(2, "{\"slots\":{\"NORMAL\":{\"openrouter\":{\"model\":\"openai/gpt-x\",\"temperature\":0.5,\"maxTokens\":6000}}}}");
        server.reply(200, OK_BATCH);
        generator(runtime).generateNextBatch(new TheaterBatchGenerator.GenerateParams(room, state, null, null, false, false));
        assertThat(server.bodies).containsExactly(expected(FLASH, todaysSystem(), TRIGGER, 6000, 0.5));
        verify(cache).putBatch(eq(77L), eq(0), any(SceneBatch.class), eq(2), isNull());
        PromptLabRunRecorder.RunRow r = recorded();
        assertThat(r.versionNo()).isEqualTo(2);
        assertThat(r.requestModel()).isEqualTo(FLASH);
        verify(earlyWatch).observe("THEATER_BATCH", 2, "NORMAL", true, false);
    }

    @Test
    void overrideOn_slotModelWins_forNormalUser() throws Exception {
        live(3, "{\"slots\":{\"NORMAL\":{\"characterModelOverride\":true,\"openrouter\":{\"model\":\"openai/gpt-x\",\"temperature\":0.7}}}}");
        server.reply(200, OK_BATCH);
        generator(runtime).generateNextBatch(new TheaterBatchGenerator.GenerateParams(room, state, null, null, false, false));
        assertThat(server.bodies).containsExactly(expected("openai/gpt-x", todaysSystem(), TRIGGER, 4000, 0.7));
        PromptLabRunRecorder.RunRow r = recorded();
        assertThat(r.slot()).isEqualTo("NORMAL");
        assertThat(r.requestModel()).isEqualTo("openai/gpt-x");
    }

    /**
     * [리드 결정 중-1] BOOST는 NORMAL의 우선 해제·모델을 상속하지 않는다 — 부스트 유저(BOOST 무설정)는 리졸버 모델(캐릭터 모델이 없으면 pro)로,
     * 요청 바이트가 코드 경로와 같고 실험실 호출·재시도 0회(호출 1회).
     */
    @Test
    void boostUser_doesNotInheritNormalLabModel_requestIsCodePath() throws Exception {
        live(3, "{\"slots\":{\"NORMAL\":{\"characterModelOverride\":true,\"openrouter\":{\"model\":\"openai/gpt-x\"}}}}");
        ReflectionTestUtils.setField(user, "boostMode", Boolean.TRUE);
        ReflectionTestUtils.setField(rosetta, "llmModelName", null);   // 캐릭터 모델 없음 → 리졸버 2단계(부스트 → pro)
        server.reply(500, "");                                         // 실패해도 재시도 없음 = 실험실 시도가 없었다
        assertThrows(ExternalApiException.class, () -> generator(runtime)
            .generateNextBatch(new TheaterBatchGenerator.GenerateParams(room, state, null, null, false, false)));
        assertThat(server.bodies).containsExactly(expected("google/pro", todaysSystem(), TRIGGER, 4000, 0.9));

        server.bodies.clear();
        server.responses.clear();
        server.next.set(0);
        clearInvocations(recorder, cache);
        server.reply(200, OK_BATCH);
        generator(runtime).generateNextBatch(new TheaterBatchGenerator.GenerateParams(room, state, null, null, false, false));
        assertThat(server.bodies).containsExactly(expected("google/pro", todaysSystem(), TRIGGER, 4000, 0.9));
        PromptLabRunRecorder.RunRow r = recorded();
        assertThat(r.slot()).isEqualTo("BOOST");
        assertThat(r.requestModel()).isEqualTo("google/pro");
        assertThat(r.fallbackUsed()).isFalse();
        verify(cache).putBatch(eq(77L), eq(0), any(SceneBatch.class), eq(3), isNull());
        verifyNoInteractions(labAssembler);
    }

    @Test
    void blockEdits_changeSystemAndTrigger_onlyThroughLabPath() throws Exception {
        live(5, "{\"blocks\":{\"th.trigger\":{\"text\":\"{{char}}의 다음 배치를 만들어라.\"},\"th.pacing\":{\"enabled\":false}}}");
        server.reply(200, OK_BATCH);
        generator(runtime).generateNextBatch(new TheaterBatchGenerator.GenerateParams(room, state, null, null, false, false));
        assertThat(server.bodies).hasSize(1);
        var body = mapper.readTree(server.bodies.get(0));
        String system = body.path("messages").get(0).path("content").asText();
        assertThat(body.path("messages").get(1).path("content").asText()).isEqualTo("로제타의 다음 배치를 만들어라.");
        assertThat(system).doesNotContain("# ⏱ Narrative Pacing").contains("# 📚 Recent Scenes").contains("# 📤 Output Format");
        assertThat(body.path("model").asText()).isEqualTo(FLASH);
        assertThat(body.path("max_tokens").asInt()).isEqualTo(4000);
    }

    // ━━━━━━━━━━ 결정 4 — 배치 안전(코드 경로 1회 재시도) ━━━━━━━━━━

    @Test
    void lab4xx_retriesOnceWithCodePath_batchKept_reasonRecorded() throws Exception {
        live(6, "{\"slots\":{\"NORMAL\":{\"characterModelOverride\":true,\"openrouter\":{\"model\":\"openai/typo\"}}}}");
        server.reply(400, "").reply(200, OK_BATCH);
        SceneBatch b = generator(runtime).generateNextBatch(new TheaterBatchGenerator.GenerateParams(room, state, null, null, false, false));
        assertThat(b.scenes()).hasSize(1);
        assertThat(server.bodies).containsExactly(expected("openai/typo", todaysSystem(), TRIGGER, 4000, 0.9),
            expected(FLASH, todaysSystem(), TRIGGER, 4000, 0.9));
        verify(cache).putBatch(eq(77L), eq(0), any(SceneBatch.class), eq(0), eq("v6:lab_4xx"));
        PromptLabRunRecorder.RunRow r = recorded();
        assertThat(r.versionNo()).isEqualTo(6);
        assertThat(r.fallbackUsed()).isTrue();
        assertThat(r.fallbackReason()).isEqualTo("lab_4xx");
        assertThat(r.success()).isTrue();
        assertThat(r.requestModel()).isEqualTo(FLASH);
        verify(earlyWatch).observe("THEATER_BATCH", 6, "NORMAL", false, false);
    }

    @Test
    void labParseOrValidateFailure_retriesWithCodePath() throws Exception {
        live(7, "{\"blocks\":{\"th.trigger\":{\"text\":\"다르게 만들어라\"}}}");
        server.reply(200, "garbage, not json").reply(200, OK_BATCH);
        generator(runtime).generateNextBatch(new TheaterBatchGenerator.GenerateParams(room, state, null, null, false, false));
        assertThat(server.bodies).hasSize(2);
        assertThat(server.bodies.get(1)).isEqualTo(expected(FLASH, todaysSystem(), TRIGGER, 4000, 0.9));
        assertThat(recorded().fallbackReason()).isEqualTo("lab_parse");
        verify(earlyWatch).observe("THEATER_BATCH", 7, "NORMAL", false, true);

        server.bodies.clear();
        server.responses.clear();
        server.next.set(0);
        clearInvocations(recorder, earlyWatch, cache);
        server.reply(200, EMPTY_BATCH).reply(200, OK_BATCH);
        generator(runtime).generateNextBatch(new TheaterBatchGenerator.GenerateParams(room, state, null, null, false, false));
        assertThat(server.bodies).hasSize(2);
        assertThat(server.bodies.get(1)).isEqualTo(expected(FLASH, todaysSystem(), TRIGGER, 4000, 0.9));
        assertThat(recorded().fallbackReason()).isEqualTo(TheaterBatchLab.FALLBACK_VALIDATE);
        verify(cache).putBatch(eq(77L), eq(0), any(SceneBatch.class), eq(0), eq("v7:" + TheaterBatchLab.FALLBACK_VALIDATE));
    }

    @Test
    void labThenCodeBothFail_userGetsTodaysError() {
        live(8, "{\"slots\":{\"NORMAL\":{\"openrouter\":{\"temperature\":0.3}}}}");
        server.reply(500, "");
        ExternalApiException e = assertThrows(ExternalApiException.class, () -> generator(runtime)
            .generateNextBatch(new TheaterBatchGenerator.GenerateParams(room, state, null, null, false, false)));
        assertThat(e.getMessage()).isEqualTo("Theater 배치 생성에 실패했습니다: LLM 호출 실패 (HTTP 500)");
        assertThat(server.bodies).hasSize(2);   // 실험실 1회 + 코드 경로 1회
        PromptLabRunRecorder.RunRow r = recorded();
        assertThat(r.success()).isFalse();
        assertThat(r.fallbackReason()).isEqualTo("lab_5xx");
    }

    @Test
    void ineffectiveConfig_noRetry_sameCallCountAsToday() {
        // 우선 해제만 켜고 모델이 없음 → 요청이 코드 경로와 같다 → 실패해도 재시도하지 않는다(종전 호출 수)
        live(9, "{\"slots\":{\"NORMAL\":{\"characterModelOverride\":true}}}");
        server.reply(500, "");
        assertThrows(ExternalApiException.class, () -> generator(runtime)
            .generateNextBatch(new TheaterBatchGenerator.GenerateParams(room, state, null, null, false, false)));
        assertThat(server.bodies).hasSize(1);
        assertThat(recorded().versionNo()).isEqualTo(9);
    }

    @Test
    void labAssemblyFailure_fallsBackToCodePath() throws Exception {
        live(10, "{\"blocks\":{\"th.trigger\":{\"text\":\"x\"}}}");
        TheaterPromptAssembler broken = spy(theaterAssembler);
        doThrow(new IllegalStateException("boom")).when(broken).templateVariables(any());
        OpenAiProperties props = new OpenAiProperties("test-key", server.baseUrl(), FLASH, "google/pro", null, "https://ref.test", "title");
        TheaterBatchLab lab = new TheaterBatchLab(runtime, codeDefaults, labAssembler, broken, recorder, earlyWatch);
        TheaterBatchGenerator gen = new TheaterBatchGenerator(new com.spring.aichat.external.HeavyJsonClient(new OpenRouterClient(mapper, props, null), null, mapper), theaterAssembler, shadow, cache,
            director, worlds, mock(CharacterRepository.class), affections, sceneLogs, mock(TheaterDirectorNoteRepository.class),
            mock(TheaterAutoNoteService.class), mock(BackgroundGenerationService.class), props, mapper, new TheaterModelResolver(props), lab);
        server.reply(200, OK_BATCH);
        gen.generateNextBatch(new TheaterBatchGenerator.GenerateParams(room, state, null, null, false, false));
        assertThat(server.bodies).containsExactly(expected(FLASH, todaysSystem(), TRIGGER, 4000, 0.9));
        assertThat(recorded().fallbackReason()).isEqualTo(TheaterBatchLab.FALLBACK_ASSEMBLY);
        verify(labAssembler).theaterFailure(any(), eq(77L), any());
    }

    // ━━━━━━━━━━ 결정 6 — 미리보기 입력은 peek만, 화자 시드 고정 ━━━━━━━━━━

    @Test
    void collectLabInput_peeksOnly_seededSpeaker_noWrites() {
        when(cache.peekBranchContext(77L, "active")).thenReturn(Optional.of("유저가 '손' 선택함"));
        when(cache.peekHeroineHint(77L)).thenReturn(Optional.empty());
        when(cache.peekActiveDirectorCommand(77L)).thenReturn(Optional.of(new TheaterBatchCacheService.ActiveDirectorCommand("비", 5L)));
        when(director.decideNextSpeakerHeroine(any(ChatRoom.class), any(TheaterState.class), any(), any(Random.class))).thenReturn(sierra);
        TheaterBatchGenerator gen = generator(runtime);
        TheaterBatchGenerator.LabInput in = gen.collectLabInput(room, state, null);
        assertThat(in.speaker()).isSameAs(sierra);
        assertThat(in.justBranched()).isTrue();
        assertThat(in.ctx().activeDirectorCommand()).isEqualTo("비");
        assertThat(in.ctx().branchContext()).isEqualTo("유저가 '손' 선택함");
        assertThat(in.ctx().effectiveSecretMode()).isFalse();
        assertThat(in.recentScenes()).isEqualTo(TheaterBatchGenerator.renderRecentScenes(logs));
        verify(cache, never()).consumeBranchContext(anyLong(), anyString());
        verify(cache, never()).consumeActiveDirectorCommand(anyLong());
        verify(cache, never()).consumeHeroineHint(anyLong());
        verify(cache, never()).putBatch(anyLong(), anyInt(), any(), anyInt(), any());
        verify(cache, never()).putRollingSummary(anyLong(), anyString());
        verify(director, never()).decideNextSpeakerHeroine(any(ChatRoom.class), any(TheaterState.class), any());   // 실제 진행 난수원 미사용
        verifyNoInteractions(recorder);
        assertThat(server.bodies).isEmpty();

        // 화자 지정 — 이 방 히로인만
        assertThat(gen.collectLabInput(room, state, 101L).speaker()).isSameAs(rosetta);
        assertThrows(IllegalArgumentException.class, () -> gen.collectLabInput(room, state, 999L));
    }
}
