package com.spring.aichat.service.helper;

/** 감정 키 5종 = 영상 루프 제작 단위 (docs/69 §7-1). FE HelperLoop가 같은 키로 루프를 바꾼다. */
public final class HelperEmotion {
    private HelperEmotion() {}

    public static final String IDLE = "IDLE";
    public static final String THINKING = "THINKING";
    public static final String JOY = "JOY";
    public static final String TROUBLED = "TROUBLED";
    public static final String GUIDE = "GUIDE";
}
