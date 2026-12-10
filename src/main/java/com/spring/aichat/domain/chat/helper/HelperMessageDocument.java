package com.spring.aichat.domain.chat.helper;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * 로비 도우미 대화 기록 — docs/69 §4-2. 방(ChatRoom) 없이 유저당 단일 세션.
 *
 * <p>⚠ 패키지가 {@code domain.chat} 하위인 이유: {@code MongoConfig}의 {@code @EnableMongoRepositories(basePackages)}가
 * {@code domain.chat}을 스캔한다(2026-08-21 basePackages 누락으로 부팅 불가 사고 — CLAUDE.md §3).
 *
 * <p>⚠ 인덱스(TTL 30일 포함)는 어노테이션이 아니라 {@code HelperMongoIndexInitializer}가 기동 시 명시 생성한다 —
 * 운영은 {@code auto-index-creation: false}라 {@code @Indexed(expireAfter)}만으로는 운영에 TTL이 생기지 않는다.
 */
@Document(collection = HelperMessageDocument.COLLECTION)
@Getter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class HelperMessageDocument {

    public static final String COLLECTION = "helper_messages";

    public static final String ROLE_USER = "USER";
    public static final String ROLE_ASSISTANT = "ASSISTANT";
    /** 새 대화(↺) 표식 — 세션 경계. 화면에는 나가지 않는다. */
    public static final String ROLE_MARKER = "MARKER";

    public static final String STATUS_OK = "OK";
    /** 모델 호출 실패(장애) — 횟수 환원됨 */
    public static final String STATUS_UNAVAILABLE = "UNAVAILABLE";
    /** 일일 제한 정적 응답 */
    public static final String STATUS_QUOTA = "QUOTA";

    @Id
    private String id;

    private Long userId;
    private String sessionId;
    private String role;
    private String status;

    /** 화면에 나간 텍스트(후처리 후). USER는 유저 원문. */
    private String text;
    /** 화면 블록 그대로(SSE block 이벤트의 data) — 패널 재진입 시 같은 화면 복원 */
    private List<Map<String, Object>> blocks;
    /** 도구 호출 기록 [{name, ms, ok}] */
    private List<Map<String, Object>> toolCalls;
    /** {input, output, cacheRead, cacheWrite, calls} */
    private Map<String, Long> usage;
    private Double costUsd;
    private String model;

    /** 마지막 감정 키 IDLE|THINKING|JOY|TROUBLED|GUIDE */
    private String emotion;
    /** NORMAL|DEFLECT (suggest_replies tone) */
    private String tone;
    /** USER 메시지의 의도 — null(일반) | ADULT_REDIRECT */
    private String intent;
    /** 정책 분류기 적중 카테고리(USER) */
    private String policyCategory;
    /** 이 응답에 §4-7 리다이렉트 칩을 붙였는지 — 다음 턴 ADULT_REDIRECT 허용 근거 */
    private boolean redirectOffered;
    /** 다음 턴 컨텍스트용 블록 요약("카드 3장 보여 줌: 시에라(12)…") */
    private String summary;

    private Instant createdAt;
}
