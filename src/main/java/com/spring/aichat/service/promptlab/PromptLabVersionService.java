package com.spring.aichat.service.promptlab;

import com.spring.aichat.domain.promptlab.PromptLabVersion;
import com.spring.aichat.domain.promptlab.PromptLabVersionRepository;
import com.spring.aichat.exception.BusinessException;
import com.spring.aichat.exception.ErrorCode;
import com.spring.aichat.service.audit.AuditLogService;
import com.spring.aichat.service.promptlab.PromptLabConfig.AddedBlock;
import com.spring.aichat.service.promptlab.PromptLabConfig.EffectiveSlot;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;

/**
 * [프롬프트 실험실 1a · stage1 spec §4·§6 · docs/67 §3] 버전 저장·되돌리기·해제의 내부 서비스 — 1c는 HTTP·게이트·권한만 얹는다.
 *
 * <p>한 트랜잭션 = 버전 행 + 감사 로그(detailJson: 바뀐 블록 id·추가 블록·바뀐 칸(상속으로 함께 바뀌는 칸 포함)·이전/새 버전).
 * 메모리 교체는 {@link PromptLabRuntime#publish}가 afterCommit에서 한다(롤백이면 교체 없음).
 *
 * <ul>
 *   <li>baseVersion ≠ 현재 라이브(0 = 버전 없음) → {@link PromptLabExceptions.Conflict}(409). 동시 저장 경합은 UNIQUE(mode, version_no)가 잡아 같은 409.</li>
 *   <li>설정은 {@link PromptLabValidator}로 다시 검증(오류 → 400). 게이트 토큰·핑·dry-run은 1c.</li>
 *   <li>사유 5자 미만 → 400. 되돌리기 = 옛 오버라이드를 새 버전(REVERT)으로 다시 저장 / CLEAR 버전으로 되돌리면 CLEAR.</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PromptLabVersionService {

    public static final String AUDIT_TARGET_TYPE = "PROMPT_LAB";
    public static final String ACTION_SAVE = "PROMPT_LAB_SAVE";
    public static final String ACTION_REVERT = "PROMPT_LAB_REVERT";
    public static final String ACTION_CLEAR = "PROMPT_LAB_CLEAR";
    static final int MIN_REASON = 5;
    static final int MAX_REASON = 1000;

    private final PromptLabVersionRepository repository;
    private final PromptLabRuntime runtime;
    private final AuditLogService auditLogService;

    /** 라이브 대비 계산된 차이. {@code changedSlots}는 상속 결과까지 비교한 "실효값이 바뀐 칸"(코드 기본값 미상 기준). */
    public record Diff(List<String> changedBlocks, List<String> addedBlocksAdded, List<String> addedBlocksRemoved,
                       List<String> addedBlocksChanged, List<String> changedSlots, boolean cachePolicyChanged) {}

    public record Result(PromptLabVersion version, int previousVersionNo, Diff diff, PromptLabValidator.Result validation) {}

    /** DB 기준 현재 라이브 번호(0 = 버전 없음, 운영 코드 경로). */
    @Transactional(readOnly = true)
    public int liveVersionNo(String mode) {
        requireMode(mode);
        return repository.findTopByModeOrderByVersionNoDesc(mode).map(PromptLabVersion::getVersionNo).orElse(0);
    }

    @Transactional
    public Result save(String mode, int baseVersion, PromptLabConfig config, String reason, String username) {
        requireMode(mode);
        if (config == null) throw new BusinessException(ErrorCode.BAD_REQUEST, "설정이 비었다 — 운영 코드 경로로 돌아가려면 해제(clear)를 쓴다");
        return write(mode, baseVersion, PromptLabVersion.KIND_SAVE, config, reason, username, null);
    }

    @Transactional
    public Result revert(String mode, long versionId, int baseVersion, String reason, String username) {
        requireMode(mode);
        PromptLabVersion target = repository.findById(versionId)
            .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND, "버전 없음: " + versionId));
        if (!mode.equals(target.getMode()))
            throw new BusinessException(ErrorCode.BAD_REQUEST, "다른 모드의 버전이다: " + target.getMode());
        if (target.isClear() || target.getConfigJson() == null) {
            return write(mode, baseVersion, PromptLabVersion.KIND_CLEAR, null, reason, username, target);
        }
        PromptLabConfig cfg;
        try {
            cfg = PromptLabJson.parse(target.getConfigJson());
        } catch (IllegalArgumentException e) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "되돌릴 버전의 설정을 해석할 수 없다: " + e.getMessage());
        }
        return write(mode, baseVersion, PromptLabVersion.KIND_REVERT, cfg, reason, username, target);
    }

    @Transactional
    public Result clear(String mode, int baseVersion, String reason, String username) {
        requireMode(mode);
        return write(mode, baseVersion, PromptLabVersion.KIND_CLEAR, null, reason, username, null);
    }

    // ━━━━━━━━━━ 내부 ━━━━━━━━━━

    private Result write(String mode, int baseVersion, String kind, PromptLabConfig config, String reason,
                         String username, PromptLabVersion revertedFrom) {
        String why = requireReason(reason);
        if (username == null || username.isBlank()) throw new BusinessException(ErrorCode.BAD_REQUEST, "저장자 없음");

        PromptLabValidator.Result validation = new PromptLabValidator.Result(List.of(), List.of());
        if (config != null) {
            // [1b] 런타임 로드·교체와 같은 기준(칸 코드 기본값)으로 검증한다 — 저장은 됐는데 교체에서 강등되는 엇갈림 방지
            validation = PromptLabValidator.validate(mode, config, runtime.codeDefaults(mode), runtime.secretPolicy());
            if (!validation.ok()) throw new PromptLabExceptions.Invalid(validation);
        }

        PromptLabVersion current = repository.findTopByModeOrderByVersionNoDesc(mode).orElse(null);
        int currentNo = current == null ? 0 : current.getVersionNo();
        if (baseVersion != currentNo) throw new PromptLabExceptions.Conflict(mode, baseVersion, currentNo);

        PromptLabConfig previous = liveConfig(current);
        if (PromptLabVersion.KIND_CLEAR.equals(kind) && (current == null || current.isClear()))
            throw new BusinessException(ErrorCode.BAD_REQUEST, mode + "는 이미 운영 코드 경로다");
        if (revertedFrom != null && current != null && Objects.equals(revertedFrom.getId(), current.getId()))
            throw new BusinessException(ErrorCode.BAD_REQUEST, "그 버전이 이미 라이브다: v" + currentNo);

        int nextNo = currentNo + 1;
        PromptLabVersion row = PromptLabVersion.of(mode, nextNo, kind,
            config == null ? null : PromptLabJson.write(config),
            config == null ? null : PromptLabJson.write(PromptLabCatalog.baseHashes(mode)),
            username, why);
        try {
            row = repository.saveAndFlush(row);
        } catch (DataIntegrityViolationException e) {
            // 동시 저장 — 다른 요청이 같은 번호를 먼저 커밋했다(UNIQUE(mode, version_no))
            throw new PromptLabExceptions.Conflict(mode, baseVersion, nextNo);
        }

        // 칸 차이: [1b] 칸 코드 기본값으로 정확히 계산(없으면 null = 상속 칸을 넉넉히 "바뀜"으로 — 쿨다운 초기화·감사에 과대 보고는 무해).
        Diff diff = diff(mode, previous, config == null ? PromptLabConfig.empty() : config, runtime.codeDefaults(mode));
        String action = switch (kind) {
            case PromptLabVersion.KIND_SAVE -> ACTION_SAVE;
            case PromptLabVersion.KIND_REVERT -> ACTION_REVERT;
            default -> revertedFrom != null ? ACTION_REVERT : ACTION_CLEAR;
        };
        auditLogService.record(null, username, action, AUDIT_TARGET_TYPE, mode,
            summary(mode, kind, currentNo, nextNo, diff, revertedFrom),
            PromptLabJson.write(detail(mode, kind, currentNo, nextNo, diff, validation, revertedFrom)));

        runtime.publish(mode, row);
        log.info("🧪 [PROMPT-LAB] {} v{} → v{} {} by {} | 블록 {} · 추가 +{}/-{}/~{} · 칸 {}",
            mode, currentNo, nextNo, kind, username, diff.changedBlocks(), diff.addedBlocksAdded().size(),
            diff.addedBlocksRemoved().size(), diff.addedBlocksChanged().size(), diff.changedSlots());
        return new Result(row, currentNo, diff, validation);
    }

    private static PromptLabConfig liveConfig(PromptLabVersion current) {
        if (current == null || current.isClear() || current.getConfigJson() == null) return PromptLabConfig.empty();
        try {
            return PromptLabJson.parse(current.getConfigJson());
        } catch (IllegalArgumentException e) {
            return PromptLabConfig.empty();   // 손상된 라이브 — 차이는 "전부 바뀜"으로 기록된다
        }
    }

    static Diff diff(String mode, PromptLabConfig before, PromptLabConfig after, Map<String, EffectiveSlot> codeDefaults) {
        Set<String> blockIds = new TreeSet<>(before.blocks().keySet());
        blockIds.addAll(after.blocks().keySet());
        List<String> changedBlocks = blockIds.stream()
            .filter(id -> !Objects.equals(before.blocks().get(id), after.blocks().get(id))).toList();

        Map<String, AddedBlock> b = new LinkedHashMap<>(), a = new LinkedHashMap<>();
        before.added().forEach(x -> b.put(x.id(), x));
        after.added().forEach(x -> a.put(x.id(), x));
        List<String> added = a.keySet().stream().filter(id -> !b.containsKey(id)).toList();
        List<String> removed = b.keySet().stream().filter(id -> !a.containsKey(id)).toList();
        List<String> changed = a.keySet().stream().filter(id -> b.containsKey(id) && !b.get(id).equals(a.get(id))).toList();

        List<String> changedSlots = new ArrayList<>();
        try {
            Map<String, EffectiveSlot> eb = SlotResolver.resolve(mode, before.slots(), codeDefaults);
            Map<String, EffectiveSlot> ea = SlotResolver.resolve(mode, after.slots(), codeDefaults);
            for (String s : ea.keySet()) {
                boolean touched = !Objects.equals(before.slots().get(s), after.slots().get(s));
                if (touched || !Objects.equals(eb.get(s), ea.get(s))) changedSlots.add(s);
            }
        } catch (IllegalArgumentException e) {
            Set<String> keys = new TreeSet<>(before.slots().keySet());
            keys.addAll(after.slots().keySet());
            for (String s : keys) if (!Objects.equals(before.slots().get(s), after.slots().get(s))) changedSlots.add(s);
        }
        boolean cache = !Objects.equals(before.cachePolicy(), after.cachePolicy());
        return new Diff(changedBlocks, added, removed, changed, changedSlots, cache);
    }

    private static String summary(String mode, String kind, int from, int to, Diff d, PromptLabVersion revertedFrom) {
        String base = mode + " v" + from + " → v" + to + " " + kind;
        if (revertedFrom != null) base += " (v" + revertedFrom.getVersionNo() + "로 되돌림)";
        return base + " | 블록 " + d.changedBlocks().size() + " · 추가 블록 " +
            (d.addedBlocksAdded().size() + d.addedBlocksRemoved().size() + d.addedBlocksChanged().size())
            + " · 칸 " + d.changedSlots();
    }

    private static Map<String, Object> detail(String mode, String kind, int from, int to, Diff d,
                                              PromptLabValidator.Result validation, PromptLabVersion revertedFrom) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("mode", mode);
        m.put("kind", kind);
        m.put("fromVersion", from);
        m.put("toVersion", to);
        if (revertedFrom != null) {
            m.put("revertedFromVersion", revertedFrom.getVersionNo());
            m.put("revertedFromId", revertedFrom.getId());
        }
        m.put("changedBlocks", d.changedBlocks());
        Map<String, Object> added = new LinkedHashMap<>();
        added.put("added", d.addedBlocksAdded());
        added.put("removed", d.addedBlocksRemoved());
        added.put("changed", d.addedBlocksChanged());
        m.put("addedBlocks", added);
        m.put("changedSlots", d.changedSlots());
        m.put("cachePolicyChanged", d.cachePolicyChanged());
        m.put("warnings", validation.warnings().stream().map(i -> i.code() + "@" + i.target()).toList());
        return m;
    }

    private static void requireMode(String mode) {
        if (PromptLabCatalog.mode(mode) == null)
            throw new BusinessException(ErrorCode.BAD_REQUEST, "모르는 모드: " + mode + " (허용: " + PromptLabCatalog.modes() + ")");
    }

    private static String requireReason(String reason) {
        String r = reason == null ? "" : reason.trim();
        if (r.codePointCount(0, r.length()) < MIN_REASON)
            throw new BusinessException(ErrorCode.BAD_REQUEST, "사유는 " + MIN_REASON + "자 이상");
        if (r.length() > MAX_REASON) throw new BusinessException(ErrorCode.BAD_REQUEST, "사유는 " + MAX_REASON + "자까지");
        return r;
    }
}
