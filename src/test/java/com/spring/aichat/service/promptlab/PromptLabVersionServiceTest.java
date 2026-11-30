package com.spring.aichat.service.promptlab;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.spring.aichat.domain.promptlab.PromptLabVersion;
import com.spring.aichat.domain.promptlab.PromptLabVersionRepository;
import com.spring.aichat.exception.BusinessException;
import com.spring.aichat.exception.ErrorCode;
import com.spring.aichat.service.audit.AuditLogService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** [프롬프트 실험실 1a] 버전 서비스 — 409(낡은 baseVersion·동시 저장), 400(검증·사유), 감사 detailJson, 되돌리기·해제, afterCommit 반영. */
class PromptLabVersionServiceTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private final PromptLabVersionRepository repo = mock(PromptLabVersionRepository.class);
    private final AuditLogService audit = mock(AuditLogService.class);
    private PromptLabRuntime runtime;
    private PromptLabVersionService service;
    private final AtomicLong ids = new AtomicLong(500);

    private static final String V2_CONFIG = "{\"blocks\":{\"v1.soul_rules\":{\"enabled\":false}},"
        + "\"slots\":{\"NORMAL\":{\"openrouter\":{\"temperature\":0.7}}}}";

    @BeforeEach
    void setUp() {
        when(repo.findTopByModeOrderByVersionNoDesc(anyString())).thenReturn(Optional.empty());
        when(repo.saveAndFlush(any())).thenAnswer(inv -> {
            PromptLabVersion v = inv.getArgument(0);
            ReflectionTestUtils.setField(v, "id", ids.incrementAndGet());
            return v;
        });
        runtime = spy(new PromptLabRuntime(repo, true));
        service = new PromptLabVersionService(repo, runtime, audit);
    }

    @AfterEach
    void clearTx() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) TransactionSynchronizationManager.clearSynchronization();
    }

    private void live(PromptLabVersion v) {
        when(repo.findTopByModeOrderByVersionNoDesc("FREE")).thenReturn(Optional.of(v));
    }

    private static PromptLabConfig cfg(String json) {
        return PromptLabJson.parse(json);
    }

    @Test
    void staleBaseVersionIs409WithCurrentLive() {
        live(PromptLabRuntimeTest.version("FREE", 2, "SAVE", V2_CONFIG));
        var ex = assertThrows(PromptLabExceptions.Conflict.class,
            () -> service.save("FREE", 1, PromptLabConfig.empty(), "다시 저장합니다", "admin"));
        assertEquals(ErrorCode.PROMPT_LAB_VERSION_CONFLICT, ex.getErrorCode());
        assertEquals(2, ex.currentLiveVersion());
        verify(repo, never()).saveAndFlush(any());
        verifyNoInteractions(audit);
        verify(runtime, never()).publish(anyString(), any());

        assertThrows(PromptLabExceptions.Conflict.class,
            () -> service.clear("FREE", 0, "해제합니다요", "admin"));
    }

    @Test
    void concurrentInsertIs409() {
        doThrow(new DataIntegrityViolationException("uk_prompt_lab_versions_mode_no")).when(repo).saveAndFlush(any());
        var ex = assertThrows(PromptLabExceptions.Conflict.class,
            () -> service.save("FREE", 0, PromptLabConfig.empty(), "첫 저장입니다", "admin"));
        assertEquals(1, ex.currentLiveVersion());
        verifyNoInteractions(audit);
    }

    @Test
    void invalidConfigReasonModeAndUserAre400() {
        var invalid = assertThrows(PromptLabExceptions.Invalid.class, () -> service.save("FREE", 0,
            cfg("{\"blocks\":{\"v1.tts\":{\"enabled\":false}}}"), "잠금 블록 끄기", "admin"));
        assertEquals(ErrorCode.PROMPT_LAB_INVALID_CONFIG, invalid.getErrorCode());   // [1c] 전용 코드(400 + 이슈 목록)
        assertFalse(invalid.result().ok());
        for (String reason : new String[] {null, "", "    ", "넷글자임"}) {
            var ex = assertThrows(BusinessException.class, () -> service.save("FREE", 0, PromptLabConfig.empty(), reason, "admin"));
            assertEquals(ErrorCode.BAD_REQUEST, ex.getErrorCode());
        }
        assertEquals(ErrorCode.BAD_REQUEST, assertThrows(BusinessException.class,
            () -> service.save("NOPE", 0, PromptLabConfig.empty(), "모드가 틀림", "admin")).getErrorCode());
        assertEquals(ErrorCode.BAD_REQUEST, assertThrows(BusinessException.class,
            () -> service.save("FREE", 0, PromptLabConfig.empty(), "저장자 없음", " ")).getErrorCode());
        assertEquals(ErrorCode.BAD_REQUEST, assertThrows(BusinessException.class,
            () -> service.clear("FREE", 0, "이미 코드 경로", "admin")).getErrorCode());
        verify(repo, never()).saveAndFlush(any());
    }

    @Test
    void saveWritesRowAuditAndPublishesAfterCommit() throws Exception {
        live(PromptLabRuntimeTest.version("FREE", 2, "SAVE", V2_CONFIG));
        PromptLabConfig next = cfg("{\"blocks\":{\"v1.soul_rules\":{\"order\":-1}},"
            + "\"added\":[{\"id\":\"x.1\",\"group\":\"D\",\"text\":\"추가 {{char}}\"}],"
            + "\"slots\":{\"NORMAL\":{\"openrouter\":{\"temperature\":0.6}}},\"cachePolicy\":{\"M1\":\"never\"}}");

        TransactionSynchronizationManager.initSynchronization();
        var result = service.save("FREE", 2, next, "  온도 0.6 실험  ", "zapzook");

        PromptLabVersion row = result.version();
        assertEquals(3, row.getVersionNo());
        assertEquals("SAVE", row.getKind());
        assertEquals("zapzook", row.getSavedBy());
        assertEquals("온도 0.6 실험", row.getReason());
        assertEquals(next, PromptLabJson.parse(row.getConfigJson()));
        assertTrue(row.getBaseHashesJson().contains("\"v1.soul_rules\""));
        assertEquals(2, result.previousVersionNo());

        ArgumentCaptor<String> detail = ArgumentCaptor.forClass(String.class);
        verify(audit).record(isNull(), eq("zapzook"), eq("PROMPT_LAB_SAVE"), eq("PROMPT_LAB"), eq("FREE"),
            contains("v2 → v3"), detail.capture());
        JsonNode d = JSON.readTree(detail.getValue());
        assertEquals(2, d.get("fromVersion").asInt());
        assertEquals(3, d.get("toVersion").asInt());
        assertEquals("[\"v1.soul_rules\"]", d.get("changedBlocks").toString());
        assertEquals("[\"x.1\"]", d.get("addedBlocks").get("added").toString());
        // 일반 칸 온도 변경 → 상속으로 시크릿·부스트·시크릿+부스트도 함께 바뀜
        assertEquals("[\"NORMAL\",\"BOOST\",\"SECRET\",\"SECRET_BOOST\"]", d.get("changedSlots").toString());
        assertTrue(d.get("cachePolicyChanged").asBoolean());
        assertTrue(d.get("warnings").toString().contains("SEP_DROPPED_AS_FIRST"));

        // 커밋 전에는 런타임에 안 보이고, afterCommit에서 v3로 교체
        assertNull(runtime.snapshot("FREE"));
        TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);
        assertEquals(3, runtime.snapshot("FREE").versionNo());
        assertEquals("never", runtime.snapshot("FREE").config().m1CachePolicy());
    }

    @Test
    void revertAndClear() throws Exception {
        PromptLabVersion v1 = PromptLabRuntimeTest.version("FREE", 1, "SAVE", V2_CONFIG);
        PromptLabVersion v3 = PromptLabRuntimeTest.version("FREE", 3, "SAVE", "{}");
        live(v3);
        when(repo.findById(v1.getId())).thenReturn(Optional.of(v1));

        // 다른 모드 버전으로 되돌리기 거부 / 이미 라이브인 버전 거부
        PromptLabVersion story = PromptLabRuntimeTest.version("STORY", 9, "SAVE", "{}");
        when(repo.findById(story.getId())).thenReturn(Optional.of(story));
        assertEquals(ErrorCode.BAD_REQUEST, assertThrows(BusinessException.class,
            () -> service.revert("FREE", story.getId(), 3, "모드가 다름", "admin")).getErrorCode());
        when(repo.findById(v3.getId())).thenReturn(Optional.of(v3));
        assertEquals(ErrorCode.BAD_REQUEST, assertThrows(BusinessException.class,
            () -> service.revert("FREE", v3.getId(), 3, "이미 라이브", "admin")).getErrorCode());

        var reverted = service.revert("FREE", v1.getId(), 3, "v1로 되돌림", "admin");
        assertEquals(4, reverted.version().getVersionNo());
        assertEquals("REVERT", reverted.version().getKind());
        assertEquals(cfg(V2_CONFIG), PromptLabJson.parse(reverted.version().getConfigJson()));
        ArgumentCaptor<String> detail = ArgumentCaptor.forClass(String.class);
        verify(audit).record(isNull(), eq("admin"), eq("PROMPT_LAB_REVERT"), eq("PROMPT_LAB"), eq("FREE"), anyString(), detail.capture());
        assertEquals(1, JSON.readTree(detail.getValue()).get("revertedFromVersion").asInt());
        assertEquals(4, runtime.snapshot("FREE").versionNo(), "트랜잭션 밖 호출이면 즉시 반영");

        // 해제 → CLEAR 행(config NULL), 감사 PROMPT_LAB_CLEAR, 런타임 코드 경로
        live(reverted.version());
        clearInvocations(audit);
        var cleared = service.clear("FREE", 4, "운영 코드로 복귀", "admin");
        assertEquals(5, cleared.version().getVersionNo());
        assertEquals("CLEAR", cleared.version().getKind());
        assertNull(cleared.version().getConfigJson());
        verify(audit).record(isNull(), eq("admin"), eq("PROMPT_LAB_CLEAR"), eq("PROMPT_LAB"), eq("FREE"), anyString(), anyString());
        assertNull(runtime.snapshot("FREE"));
    }

    @Test
    void revertToClearVersionClears() {
        PromptLabVersion v1 = PromptLabRuntimeTest.version("FREE", 1, "CLEAR", null);
        live(PromptLabRuntimeTest.version("FREE", 2, "SAVE", V2_CONFIG));
        when(repo.findById(v1.getId())).thenReturn(Optional.of(v1));
        var r = service.revert("FREE", v1.getId(), 2, "v1(해제)로 되돌림", "admin");
        assertEquals("CLEAR", r.version().getKind());
        verify(audit).record(isNull(), eq("admin"), eq("PROMPT_LAB_REVERT"), eq("PROMPT_LAB"), eq("FREE"), anyString(), anyString());
    }
}
