package com.spring.aichat.domain.chat;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * [채팅 무대 · docs/70 M-15] 한 턴에 실제로 바뀐 관계 수치 — ASSISTANT 로그에 함께 저장한다.
 *
 * <p>모델이 "올리라"고 한 값이 아니라 <b>적용 뒤에 실제로 달라진 값</b>(적용 후 − 적용 전)이다.
 * 난이도 배율·상한/하한 자르기·시크릿 축 미적용이 모두 반영된 뒤의 숫자라서,
 * 대화 중 화면에 뜨는 변화 표시(프런트가 적용 전후 수치의 차이로 계산)와 같은 값이 된다.
 *
 * <p>{@code characterId}·{@code characterName}은 스토리(V2)에서만 채운다 — 한 턴에 여러 인물이 바뀔 수 있다.
 * 자유 채팅·구 스토리는 방에 인물이 하나라 둘 다 null이다.
 *
 * <p>{@code changes}에는 0이 아닌 항목만, {@link #KEYS} 순서로 들어간다.
 */
public record TurnStatDelta(Long characterId, String characterName, Map<String, Integer> changes) {

    /** 수치 이름 — 응답 {@code StatsSnapshot}·프런트 표시와 같은 이름·같은 순서. */
    public static final List<String> KEYS = List.of(
        "intimacy", "affection", "dependency", "playfulness", "trust",
        "lust", "corruption", "obsession");

    /** 시크릿 축. 지난 대화 조회 응답에는 싣지 않는다({@link #withoutSecret}). */
    public static final Set<String> SECRET_KEYS = Set.of("lust", "corruption", "obsession");

    /**
     * 적용 전후 수치({@link #KEYS} 순서의 8칸 배열)에서 달라진 것만 뽑는다. 달라진 것이 없으면 null.
     */
    public static TurnStatDelta between(Long characterId, String characterName, int[] before, int[] after) {
        if (before == null || after == null) return null;
        Map<String, Integer> changes = new LinkedHashMap<>();
        int n = Math.min(KEYS.size(), Math.min(before.length, after.length));
        for (int i = 0; i < n; i++) {
            int d = after[i] - before[i];
            if (d != 0) changes.put(KEYS.get(i), d);
        }
        return changes.isEmpty() ? null : new TurnStatDelta(characterId, characterName, changes);
    }

    /**
     * 목록에 한 건을 더한다. 같은 인물({@code characterId})이 이미 있으면 한 줄로 합친다 —
     * 모델이 같은 인물을 번호와 이름으로 두 번 적으면 적용도 두 번 되고, 기록은 그 합이어야 한다.
     * 합쳐서 0이 된 항목은 뺀다. 남는 것이 없으면 그 인물의 줄을 지운다.
     */
    public static void addMerged(List<TurnStatDelta> sink, TurnStatDelta delta) {
        if (sink == null || delta == null) return;
        if (delta.characterId() != null) {
            for (int i = 0; i < sink.size(); i++) {
                TurnStatDelta prev = sink.get(i);
                if (!delta.characterId().equals(prev.characterId())) continue;
                Map<String, Integer> sum = new LinkedHashMap<>();
                for (String key : KEYS) {
                    int v = prev.changes().getOrDefault(key, 0) + delta.changes().getOrDefault(key, 0);
                    if (v != 0) sum.put(key, v);
                }
                if (sum.isEmpty()) sink.remove(i);
                else sink.set(i, new TurnStatDelta(prev.characterId(), prev.characterName(), sum));
                return;
            }
        }
        sink.add(delta);
    }

    /** 시크릿 축을 뺀 사본. 남는 것이 없으면 null. */
    public TurnStatDelta withoutSecret() {
        if (changes == null) return null;
        Map<String, Integer> visible = new LinkedHashMap<>();
        changes.forEach((k, v) -> {
            if (!SECRET_KEYS.contains(k) && v != null && v != 0) visible.put(k, v);
        });
        return visible.isEmpty() ? null : new TurnStatDelta(characterId, characterName, visible);
    }

    /** 목록 전체에서 시크릿 축을 뺀다. 남는 것이 없으면 null. */
    public static List<TurnStatDelta> withoutSecret(List<TurnStatDelta> deltas) {
        if (deltas == null || deltas.isEmpty()) return null;
        List<TurnStatDelta> out = new ArrayList<>();
        for (TurnStatDelta d : deltas) {
            TurnStatDelta v = d == null ? null : d.withoutSecret();
            if (v != null) out.add(v);
        }
        return out.isEmpty() ? null : out;
    }
}
