package com.spring.aichat.service.prompt;

/**
 * 모든 모드(일반·시크릿)의 글쓰기 프롬프트에 똑같이 들어가는 한 문장.
 * 막는 것은 미성년자를 성적으로 그리는 것 하나다. 미성년 인물이 나오는 것, 성적이지 않은 관계는 막지 않는다.
 * 채팅·스토리·극장에서는 실험실이 끄거나 고칠 수 없는 잠금 블록에 둔다.
 */
public final class MinorRule {
    private MinorRule() {}

    public static final String TEXT = "19세 미만이거나 몸이 어린아이인 인물은 어떤 경우에도 성적으로 그리지 않는다. 어린 시절 회상, 가족, 학교 이야기처럼 성적이지 않은 장면은 평소대로 쓴다.";
    /** 제목이 붙은 블록 하나. */
    public static final String BLOCK = "# 어떤 모드에서도 지키는 선\n- " + TEXT + "\n";

    /** 캐릭터 나이가 따로 적혀 있지 않은 프롬프트용 — 누가 해당하는지 모델이 알아야 문장이 제 역할을 한다. */
    public static String block(String name, Integer age) {
        return age == null ? BLOCK : BLOCK + "- " + name + "의 나이: " + age + "세\n";
    }
}
