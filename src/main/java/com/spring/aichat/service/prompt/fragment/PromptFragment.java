package com.spring.aichat.service.prompt.fragment;

/**
 * [프롬프트 실험실 0c · docs/67 §3] 조립기가 내는 프롬프트 조각 1개 = 블록 1개의 기본 렌더 결과.
 *
 * @param id    블록 id (예: {@code v1.soul_rules}) — 실험실 오버라이드가 이 id로 붙는다
 * @param kind  {@link #TEXT} = 직접 쓰기(본문이 고정 템플릿 + 단순 변수뿐이라 어드민에서 편집 가능) /
 *              {@link #SLOT} = 자동 채움(방 상태·데이터로 서버가 렌더)
 * @param group 메시지 그룹 키 — 자유: M1(고정 system)·D(상태 system)·O(출력 system) /
 *              스토리: M1·M2·A / 극장: M1·U. 서비스가 그룹별 텍스트로 메시지를 만든다
 * @param sep   앞 구분자 원문 — 같은 그룹의 앞 조각과 사이에 그대로 넣는다(그룹 첫 조각이면 무시)
 * @param text  본문. 비어 있으면(조건 불충족) 구분자째 생략된다
 */
public record PromptFragment(String id, String kind, String group, String sep, String text) {

    public static final String TEXT = "text";
    public static final String SLOT = "slot";

    public boolean present() {
        return text != null && !text.isEmpty();
    }
}
