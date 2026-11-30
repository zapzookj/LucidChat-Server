package com.spring.aichat.service.prompt.fragment;

import java.util.List;

/**
 * [프롬프트 실험실 0c] 조각 → 그룹 텍스트 합치기. 모든 모드 공통 규칙(docs/67 §3):
 * 그룹 안에서 본문이 있는 조각만, 첫 조각은 본문만, 그 뒤 조각은 "앞 구분자 원문 + 본문"을 이어 붙인다.
 * 기존 조립기 출력과 바이트 동일해야 한다 — 오라클(Legacy*) 대조 골든 테스트가 지킨다.
 */
public final class PromptFragments {

    private PromptFragments() {}

    public static String join(List<PromptFragment> fragments, String group) {
        StringBuilder sb = new StringBuilder();
        boolean first = true;
        for (PromptFragment f : fragments) {
            if (!group.equals(f.group()) || !f.present()) continue;
            if (!first && f.sep() != null) sb.append(f.sep());
            sb.append(f.text());
            first = false;
        }
        return sb.toString();
    }
}
