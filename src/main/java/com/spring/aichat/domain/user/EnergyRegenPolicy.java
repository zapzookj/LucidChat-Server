package com.spring.aichat.domain.user;

/**
 * 무료 에너지 자동 회복 규칙 — 숫자의 단일 정본.
 *
 * <p>[docs/69 §3-4] 도우미 이용 안내(guide.yml)가 이 상수를 그대로 주입한다. 스케줄러 주기·JPQL 상한·
 * {@link User#getFreeEnergyMax()}가 모두 여기서 읽으므로 안내문 숫자가 실제 동작과 갈라질 수 없다.
 * 값을 바꾸면 컴파일 타임 상수라 세 곳이 함께 바뀐다.
 */
public final class EnergyRegenPolicy {

    /** 비구독자: 이 분마다 무료 에너지 +1 */
    public static final int FREE_INTERVAL_MINUTES = 10;
    /** 비구독자 무료 에너지 회복 상한 */
    public static final int FREE_MAX = 30;
    /** 구독자: 이 분마다 무료 에너지 +1 */
    public static final int SUBSCRIBER_INTERVAL_MINUTES = 5;
    /** 구독자 무료 에너지 회복 상한 */
    public static final int SUBSCRIBER_MAX = 100;

    private EnergyRegenPolicy() {}
}
