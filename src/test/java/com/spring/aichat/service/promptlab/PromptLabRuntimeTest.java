package com.spring.aichat.service.promptlab;

import com.spring.aichat.domain.promptlab.PromptLabVersion;
import com.spring.aichat.domain.promptlab.PromptLabVersionRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.LocalDateTime;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

/** [프롬프트 실험실 1a] 런타임 — 기동 로드·강등(손상 JSON·검증 실패·DB 오류)·CLEAR·afterCommit 교체·롤백·역순 교체 무시·킬 스위치. */
class PromptLabRuntimeTest {

    private final PromptLabVersionRepository repo = mock(PromptLabVersionRepository.class);

    @AfterEach
    void clearTx() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) TransactionSynchronizationManager.clearSynchronization();
    }

    static PromptLabVersion version(String mode, int no, String kind, String json) {
        PromptLabVersion v = PromptLabVersion.of(mode, no, kind, json, null, "admin", "사유입니다");
        ReflectionTestUtils.setField(v, "id", 100L + no);
        ReflectionTestUtils.setField(v, "createdAt", LocalDateTime.of(2026, 11, 30, 14, 2));
        return v;
    }

    private static final String VALID = "{\"blocks\":{\"v1.soul_rules\":{\"enabled\":false}},\"cachePolicy\":{\"M1\":\"always\"}}";

    @Test
    void loadsLiveVersionsAtStartup() {
        when(repo.findTopByModeOrderByVersionNoDesc(anyString())).thenReturn(Optional.empty());
        when(repo.findTopByModeOrderByVersionNoDesc("FREE")).thenReturn(Optional.of(version("FREE", 3, "SAVE", VALID)));
        PromptLabRuntime rt = new PromptLabRuntime(repo, true);
        rt.afterSingletonsInstantiated();

        var snap = rt.snapshot("FREE");
        assertNotNull(snap);
        assertEquals(3, snap.versionNo());
        assertEquals("always", snap.config().m1CachePolicy());
        assertTrue(rt.status("FREE").applied());
        assertNull(rt.snapshot("STORY"));
        assertFalse(rt.status("STORY").degraded());
        assertNull(rt.snapshot("NOPE"));
        assertNull(rt.snapshot(null));
    }

    @Test
    void degradesOnCorruptJsonInvalidConfigOrDbFailure() {
        when(repo.findTopByModeOrderByVersionNoDesc("FREE")).thenReturn(Optional.of(version("FREE", 4, "SAVE", "{not json")));
        when(repo.findTopByModeOrderByVersionNoDesc("STORY"))   // 잠금 블록 끄기 — 이후 배포로 잠긴 경우와 같다
            .thenReturn(Optional.of(version("STORY", 2, "SAVE", "{\"blocks\":{\"v2.role\":{\"enabled\":false}}}")));
        when(repo.findTopByModeOrderByVersionNoDesc("THEATER_BATCH")).thenThrow(new RuntimeException("db down"));
        PromptLabRuntime rt = new PromptLabRuntime(repo, true);
        assertDoesNotThrow(rt::afterSingletonsInstantiated);

        for (String mode : new String[] {"FREE", "STORY", "THEATER_BATCH"}) {
            assertNull(rt.snapshot(mode), mode + " → 코드 경로");
            assertTrue(rt.status(mode).degraded(), mode);
            assertFalse(rt.status(mode).applied(), mode);
            assertNotNull(rt.status(mode).degradedReason(), mode);
        }
        assertEquals(4, rt.status("FREE").liveVersionNo());
        assertTrue(rt.status("FREE").degradedReason().contains("해석"));
        assertTrue(rt.status("STORY").degradedReason().contains("LOCKED_BLOCK"));

        // 강등된 모드도 새 정상 버전이 오면 회복
        rt.publish("FREE", version("FREE", 5, "SAVE", VALID));
        assertNotNull(rt.snapshot("FREE"));
        assertFalse(rt.status("FREE").degraded());
    }

    @Test
    void clearVersionMeansCodePath() {
        when(repo.findTopByModeOrderByVersionNoDesc(anyString())).thenReturn(Optional.empty());
        when(repo.findTopByModeOrderByVersionNoDesc("FREE")).thenReturn(Optional.of(version("FREE", 6, "CLEAR", null)));
        PromptLabRuntime rt = new PromptLabRuntime(repo, true);
        rt.afterSingletonsInstantiated();
        assertNull(rt.snapshot("FREE"));
        assertFalse(rt.status("FREE").degraded());
        assertEquals(6, rt.status("FREE").liveVersionNo());
        assertEquals("CLEAR", rt.status("FREE").liveKind());
    }

    @Test
    void publishSwapsOnlyAfterCommit() {
        when(repo.findTopByModeOrderByVersionNoDesc(anyString())).thenReturn(Optional.empty());
        PromptLabRuntime rt = new PromptLabRuntime(repo, true);
        rt.afterSingletonsInstantiated();

        TransactionSynchronizationManager.initSynchronization();
        rt.publish("FREE", version("FREE", 1, "SAVE", VALID));
        assertNull(rt.snapshot("FREE"), "커밋 전에는 보이지 않는다");
        var syncs = TransactionSynchronizationManager.getSynchronizations();
        assertEquals(1, syncs.size());
        syncs.forEach(s -> s.beforeCommit(false));
        assertNull(rt.snapshot("FREE"));
        syncs.forEach(TransactionSynchronization::afterCommit);
        assertNotNull(rt.snapshot("FREE"), "커밋 뒤 교체");
        assertEquals(1, rt.snapshot("FREE").versionNo());
        TransactionSynchronizationManager.clearSynchronization();

        // 롤백 — afterCommit 없이 완료되면 교체 없음
        TransactionSynchronizationManager.initSynchronization();
        rt.publish("FREE", version("FREE", 2, "SAVE", "{}"));
        TransactionSynchronizationManager.getSynchronizations()
            .forEach(s -> s.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK));
        TransactionSynchronizationManager.clearSynchronization();
        assertEquals(1, rt.snapshot("FREE").versionNo());

        // 트랜잭션 밖이면 즉시, 번호가 줄어드는 교체는 무시
        rt.publish("FREE", version("FREE", 3, "SAVE", "{}"));
        assertEquals(3, rt.snapshot("FREE").versionNo());
        rt.publish("FREE", version("FREE", 2, "SAVE", VALID));
        assertEquals(3, rt.snapshot("FREE").versionNo());
        rt.publish("FREE", version("FREE", 4, "CLEAR", null));
        assertNull(rt.snapshot("FREE"));
    }

    @Test
    void killSwitchBypassesEverything() {
        PromptLabRuntime rt = new PromptLabRuntime(repo, false);
        rt.afterSingletonsInstantiated();
        rt.reload("FREE");
        rt.publish("FREE", version("FREE", 1, "SAVE", VALID));
        TransactionSynchronizationManager.initSynchronization();
        rt.publish("STORY", version("STORY", 1, "SAVE", "{}"));
        assertTrue(TransactionSynchronizationManager.getSynchronizations().isEmpty());
        TransactionSynchronizationManager.clearSynchronization();
        for (String mode : PromptLabCatalog.modes()) assertNull(rt.snapshot(mode));
        assertFalse(rt.status("FREE").runtimeEnabled());
        verifyNoInteractions(repo);
    }
}
