package com.spring.aichat.domain.character;

import com.spring.aichat.config.CharacterSeedProperties;
import com.spring.aichat.domain.enums.CharacterSource;
import com.spring.aichat.domain.enums.CharacterVisibility;
import com.spring.aichat.domain.enums.RelationStatus;
import com.spring.aichat.domain.enums.SecretReviewStatus;
import com.spring.aichat.domain.enums.WorldId;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.util.*;

/**
 * AI 캐릭터 메타정보 엔티티
 *
 * [Phase 4.5] 로비 표시용 필드 추가
 * [Phase 5]   멀티캐릭터 확장 — 프롬프트/에셋 필드 분리
 * [Phase 5.5-Theater] Theater 모드 소속 세계관, 영역 장소, Theater 가용 플래그 추가
 *
 *   ▸ slug:                URL-safe 식별자 (에셋 경로: /characters/{slug}/...)
 *   ▸ role:                역할 설명 ("저택의 메이드", "숲속의 구미호")
 *   ▸ personality:         성격 (일반 모드)
 *   ▸ personalitySecret:   성격 (시크릿 모드, nullable)
 *   ▸ tone:                말투 (일반 모드)
 *   ▸ toneSecret:          말투 (시크릿 모드, nullable)
 *   ▸ oocExample:          메타 질문 회피 예시 대사
 *   ▸ storyBehaviorGuide:  관계별 행동 가이드 (스토리 모드 전용, TEXT)
 *   ▸ promotionScenarios:  승급 이벤트 시나리오 가이드 (TEXT, nullable)
 *   ▸ easterEggDialogue:   이스터에그 커스텀 대사 가이드 (TEXT, nullable)
 *   ▸ defaultOutfit:       기본 복장 (enum string)
 *   ▸ defaultLocation:     기본 장소 (enum string)
 *   ▸ endingRoleDesc:      엔딩 프롬프트용 역할 설명 (영문)
 *   ▸ endingQuoteHappy:    해피엔딩 폴백 인용구
 *   ▸ endingQuoteBad:      배드엔딩 폴백 인용구
 *   ▸ [Theater] worldId:            소속 세계관 (nullable, Theater 미지원 캐릭터는 null)
 *   ▸ [Theater] homeLocations:      영역 장소 (줄 구분, Theater 장소 선택 분기용)
 *   ▸ [Theater] theaterAvailable:   Theater 모드 지원 여부
 *   ▸ [Theater] theaterIntroBeat:   Theater Act 1 첫 만남 씬 시드 (TEXT)
 */
@Getter
@NoArgsConstructor
@Entity
@Table(name = "characters")
public class Character {

    @Column(name = "expression_catalog_json", columnDefinition = "TEXT")
    private String expressionCatalogJson;

    public void assignExpressionCatalog(String catalog) {
        com.spring.aichat.service.ugc.ExpressionCatalog.read(catalog);
        if (expressionCatalogJson != null && !expressionCatalogJson.equals(catalog))
            throw new IllegalStateException("Character expressions are immutable");
        this.expressionCatalogJson = catalog;
    }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "character_id")
    private Long id;

    @Column(nullable = false, length = 50)
    private String name;

    @Column(nullable = false, unique = true, length = 50)
    private String slug;

    @Column(name = "base_system_prompt", nullable = false, columnDefinition = "TEXT")
    private String baseSystemPrompt;

    @Column(name = "llm_model_name", nullable = false, length = 100)
    private String llmModelName;

    @Column(name = "tts_voice_id", length = 100)
    private String ttsVoiceId;

    @Column(name = "default_image_url", length = 500)
    private String defaultImageUrl;

    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
    //  [Phase 4.5] 로비 표시용 필드
    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━

    @Column(name = "tagline", length = 100)
    private String tagline;

    @Column(name = "thumbnail_url", length = 500)
    private String thumbnailUrl;

    @Column(name = "description", columnDefinition = "TEXT")
    private String description;

    /**
     * [C-0.5 종결 · docs/19 §F D-33] <b>V1 STORY 트랙 잔재가 아니다.</b>
     *
     * <p>레지스터 C-0.5의 원 수정안(시드 일괄 {@code story-available: false} · 기본값 false)은
     * <b>폐기됐다</b> — 이 필드는 현재 <b>V2 STORY 월드 히로인 풀 필터</b>로 살아 있고
     * ({@code StoryV2Service}의 공식 월드 캐스팅 검증), 내리면 히로인 풀이 비어 라이브 기능이 죽는다.
     * V1 STORY 생성은 이 플래그가 아니라 {@code LobbyService}의 §G-2 무조건 400이 막는다.
     * <b>무수정 존치.</b>
     */
    @Column(name = "story_available", nullable = false)
    private boolean storyAvailable = true;

    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
    //  [Phase 5] 캐릭터별 프롬프트 메타데이터
    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━

    @Column(name = "role", length = 100)
    private String role;

    @Column(name = "age", length = 100)
    private Integer age;

    @Column(name = "personality", columnDefinition = "TEXT")
    private String personality;

    @Column(name = "personality_secret", columnDefinition = "TEXT")
    private String personalitySecret;

    @Column(name = "tone", length = 300)
    private String tone;

    @Column(name = "tone_secret", length = 300)
    private String toneSecret;

    @Column(name = "ooc_example", columnDefinition = "TEXT")
    private String oocExample;

    @Column(name = "story_behavior_guide", columnDefinition = "TEXT")
    private String storyBehaviorGuide;

    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
    //  [Phase 6 도그푸딩 #3] 캐릭터 영혼 필드 — Tier 1 스키마 확장
    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
    //  기존 personality/tone/oocExample/storyBehaviorGuide는 캐릭터를 *부분적으로*만 정의.
    //  도그푸딩 결과: 시스템 프롬프트의 90~95%가 게임 시스템, 캐릭터 정체성은 5~10%에 불과 →
    //  LLM의 RLHF 기본 성향(유저 만족 우선)이 빈 공간을 채워 "유저바라기" 현상.
    //  아래 5개 필드는 *살아있는 영혼*을 위한 콘텐츠 슬롯이며 nullable — 콘텐츠 작성은 별도 진행.

    /** 캐릭터 외모 설명. */
    @Column(name = "appearance", columnDefinition = "TEXT")
    private String appearance;

    /** 캐릭터 복장 설명. */
    @Column(name = "clothing", columnDefinition = "TEXT")
    private String clothing;

    /** 캐릭터 과거사 (3~5문단). 어떤 사건이 지금의 가치관을 형성했는가. */
    @Column(name = "backstory", columnDefinition = "TEXT")
    private String backstory;

    /** 가치관/철학 (구체적 5~7개 bullet). 무엇을 옳다/그르다 여기는가. */
    @Column(name = "core_values", columnDefinition = "TEXT")
    private String coreValues;

    /** 약점·두려움·모순 (3~5개 bullet). 살아있는 사람의 결. */
    @Column(name = "flaws", columnDefinition = "TEXT")
    private String flaws;

    /** 어휘 습관·말버릇 (구체 예시 포함). tone보다 한 단계 더 구체적. */
    @Column(name = "speech_quirks", columnDefinition = "TEXT")
    private String speechQuirks;

    @Column(name = "promotion_scenarios", columnDefinition = "TEXT")
    private String promotionScenarios;

    @Column(name = "easter_egg_dialogue", columnDefinition = "TEXT")
    private String easterEggDialogue;

    @Column(name = "default_outfit", length = 30)
    private String defaultOutfit;

    @Column(name = "default_location", length = 30)
    private String defaultLocation;

    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
    //  [Phase 4 Fix] 캐릭터별 복장/장소 독립 세계관
    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━

    @Column(name = "base_outfits", length = 500)
    private String baseOutfits;

    @Column(name = "base_locations", length = 500)
    private String baseLocations;

    @Column(name = "acquaintance_unlock_outfits", length = 200)
    private String acquaintanceUnlockOutfits;

    @Column(name = "acquaintance_unlock_locations", length = 200)
    private String acquaintanceUnlockLocations;

    @Column(name = "friend_unlock_outfits", length = 200)
    private String friendUnlockOutfits;

    @Column(name = "friend_unlock_locations", length = 200)
    private String friendUnlockLocations;

    @Column(name = "lover_unlock_outfits", length = 200)
    private String loverUnlockOutfits;

    @Column(name = "lover_unlock_locations", length = 200)
    private String loverUnlockLocations;

    @Column(name = "outfit_descriptions", columnDefinition = "TEXT")
    private String outfitDescriptions;

    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
    //  [Phase 5] 엔딩 프롬프트용 필드
    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━

    @Column(name = "ending_role_desc", length = 200)
    private String endingRoleDesc;

    @Column(name = "ending_quote_happy", columnDefinition = "TEXT")
    private String endingQuoteHappy;

    @Column(name = "ending_quote_bad", columnDefinition = "TEXT")
    private String endingQuoteBad;

    @Column(name = "intro_narration", columnDefinition = "TEXT")
    private String introNarration;

    @Column(name = "first_greeting", columnDefinition = "TEXT")
    private String firstGreeting;

    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
    //  [Phase 5.5-Theater] Theater 모드 관련 필드
    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━

    /** 소속 세계관 (Theater 미지원 캐릭터는 null) */
    @Enumerated(EnumType.STRING)
    @Column(name = "world_id", length = 50)
    private WorldId worldId;

    /** Theater 모드 지원 여부 */
    @Column(name = "theater_available", nullable = false)
    private boolean theaterAvailable = false;

    /** [Phase 6] 관리자 전역 숨김(로비/목록에서 즉시 비노출). 시드(YAML)가 건드리지 않아 admin 편집이 보존됨. */
    @Column(name = "hidden", nullable = false)
    private boolean hidden = false;

    /**
     * [V42 · 2026-11-09] 필드 단위 시드 잠금 — 어드민이 편집한 엔티티 필드명 CSV (null = 잠금 없음).
     * {@code CharacterSeeder}는 시드를 적용하되 이 필드들만 보존한다({@link com.spring.aichat.domain.common.SeedLocks}).
     * 어드민 '시드로 되돌리기'가 시드 재적용 후 비운다.
     */
    @Column(name = "seed_locked_fields", columnDefinition = "TEXT")
    private String seedLockedFields;

    /**
     * 영역 장소 — Theater의 Act 초입 장소 선택 분기에서 사용
     * 줄 단위 구분: 한 줄 = 하나의 장소
     * 예: "대학교 미술 동아리실\n근처 카페\n자취방"
     */
    @Column(name = "home_locations", columnDefinition = "TEXT")
    private String homeLocations;

    /**
     * Theater Act 1 첫 만남 시드 나레이션
     * LLM이 이 씬을 기반으로 Act 1 첫 Chapter를 전개함
     */
    @Column(name = "theater_intro_beat", columnDefinition = "TEXT")
    private String theaterIntroBeat;

    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
    //  [UGC v1] 소유·공개·Secret 심사 (additive only — V1 무회귀)
    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━

    /** 생성자 유저 (null = 공식 캐릭터). 의도적 FK 미설정(Long 참조 — V2 도메인 관례). */
    @Column(name = "owner_user_id")
    private Long ownerUserId;

    @Enumerated(EnumType.STRING)
    @Column(name = "source", nullable = false, length = 20)
    private CharacterSource source = CharacterSource.OFFICIAL;

    /**
     * Secret Mode 허용 여부 — 런타임 fast-path.
     * 공식 캐릭터는 true(V9 마이그레이션에서 일괄 설정), UGC는 승인 전 false.
     */
    @Column(name = "secret_eligible", nullable = false)
    private boolean secretEligible = false;

    /** 접근 규칙: PUBLIC은 전체, 그 외는 소유자만. PENDING_PUBLIC 동작은 PRIVATE와 동일. */
    @Enumerated(EnumType.STRING)
    @Column(name = "visibility", nullable = false, length = 20)
    private CharacterVisibility visibility = CharacterVisibility.PUBLIC;

    /** Secret 허용 심사 상태 — 공개 심사와 독립 경로. */
    @Enumerated(EnumType.STRING)
    @Column(name = "secret_review_status", nullable = false, length = 20)
    private SecretReviewStatus secretReviewStatus = SecretReviewStatus.NONE;

    /** 마지막 심사(공개/Secret) 반려·승인 사유. */
    @Column(name = "review_note", length = 500)
    private String reviewNote;

    /**
     * [UGC 세계관 빌더] 소속 UGC 월드 (FK 미설정 Long 참조 — {@code UgcWorld}).
     * 공식 연결은 기존 {@code worldId}(enum) 그대로 — 두 컬럼은 <b>배타적</b>(앱 레벨 XOR 가드).
     * 시드({@code applySeed})가 건드리지 않아 유저 연결이 보존된다(hidden 필드와 동일 관례).
     */
    @Column(name = "ugc_world_id")
    private Long ugcWorldId;

    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
    //  [2026-07-22 프로필 뷰] 몰입형 신상 정보 (전부 선택 — 없으면 "기록 없음" 처리)
    //  UGC는 Stage0 산출, 공식은 시드 수기 입력. 프롬프트 원문과 달리 유저에게 그대로 노출된다.
    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━

    /** 키 — "164cm" 형식 짧은 문자열. */
    @Column(name = "height", length = 30)
    private String height;

    /** 좋아하는 것 — 짧은 구, 콤마 구분. */
    @Column(name = "likes", length = 200)
    private String likes;

    /** 싫어하는 것 — 짧은 구, 콤마 구분. */
    @Column(name = "dislikes", length = 200)
    private String dislikes;

    /** 취미 — 짧은 구. */
    @Column(name = "hobby", length = 200)
    private String hobby;

    /** 무드 태그 칩 — 콤마 구분 (UGC: persona 태그 조인 저장 · 공식: 시드 입력). */
    @Column(name = "mood_tags", length = 200)
    private String moodTags;

    /** 프로필 카드 전용 한 줄 문장(자기소개/명대사) — null이면 firstGreeting 첫 문장 폴백. */
    @Column(name = "profile_quote", length = 200)
    private String profileQuote;

    /**
     * [2026-07-31 난이도] 공략 난이도 (V19) — 스탯 상승 배율+프롬프트 성격 지시 이중 게이트.
     * null=NORMAL(레거시·기본). 공식은 시드, UGC는 프로필 편집(무료)으로 설정.
     */
    @Enumerated(EnumType.STRING)
    @Column(name = "difficulty", length = 20)
    private com.spring.aichat.domain.enums.CharacterDifficulty difficulty;

    /** 난이도 — null(레거시 행) 폴백 NORMAL. 소비처는 항상 이 게터를 쓸 것. */
    public com.spring.aichat.domain.enums.CharacterDifficulty getDifficultyOrDefault() {
        return difficulty != null ? difficulty : com.spring.aichat.domain.enums.CharacterDifficulty.NORMAL;
    }

    public void updateDifficulty(com.spring.aichat.domain.enums.CharacterDifficulty difficulty) {
        this.difficulty = difficulty;
    }

    /** [2026-08-04 남캐] 성별 (V20) — null=FEMALE(레거시 전 캐릭터). 씬 렌더 캐스트·일러 앵커의 단일 기준. */
    @Enumerated(EnumType.STRING)
    @Column(name = "gender", length = 10)
    private com.spring.aichat.domain.enums.CharacterGender gender;

    public com.spring.aichat.domain.enums.CharacterGender getGenderOrDefault() {
        return gender != null ? gender : com.spring.aichat.domain.enums.CharacterGender.FEMALE;
    }

    public void updateGender(com.spring.aichat.domain.enums.CharacterGender gender) {
        this.gender = gender;
    }

    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
    //  [2026-07-30 A-4/B-3] 실시간 일러 정체성 태그 (V15 — 유저 비노출, 이미지 프롬프트 전용)
    //  UGC: Stage0 산출 저장 · 공식: 시드 입력. null이면 일러 조립기가 하드코딩 맵 폴백.
    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━

    /** Danbooru 외형 태그 CSV (영문) — 실시간 일러 정체성의 단일 소스. */
    @Column(name = "appearance_tags", columnDefinition = "TEXT")
    private String appearanceTags;

    /**
     * [V41 · docs/56 §10] 그림(레퍼런스) 방식으로 만든 UGC 캐릭터면 그 그림 id. null=글 방식·공식.
     * 그림 방식 캐릭터는 태그 역추출 재현율 한계(docs/56 §3)로 실시간 장면 일러를 잠근다.
     */
    @Column(name = "reference_image_id")
    private Long referenceImageId;

    public boolean isReferenceBuilt() { return referenceImageId != null; }

    public void markReferenceBuilt(Long referenceImageId) { this.referenceImageId = referenceImageId; }

    /** 성격·무드 태그 CSV (영문) — 이미지 positive 무드 보조. 프로필 노출용 moodTags(한글)와 별개. */
    @Column(name = "persona_tags", columnDefinition = "TEXT")
    private String personaTags;

    /** 기본 스탠딩 자세 (영문 1~2문장) — 씬 프롬프트 자세 폴백. */
    @Column(name = "base_pose", columnDefinition = "TEXT")
    private String basePose;

    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
    //  생성자 & 시드 적용
    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━

    public Character(String name, String slug, String baseSystemPrompt, String llmModelName) {
        this.name = name;
        this.slug = slug;
        this.baseSystemPrompt = baseSystemPrompt;
        this.llmModelName = llmModelName;
    }

    public void applySeed(CharacterSeedProperties.CharacterSeed seed) {
        this.name = seed.name();
        this.slug = seed.slug();
        this.baseSystemPrompt = seed.baseSystemPrompt();
        this.llmModelName = seed.llmModelName();
        this.ttsVoiceId = seed.ttsVoiceId();
        this.defaultImageUrl = seed.defaultImageUrl();

        if (seed.tagline() != null) this.tagline = seed.tagline();
        if (seed.thumbnailUrl() != null) this.thumbnailUrl = seed.thumbnailUrl();
        if (seed.description() != null) this.description = seed.description();
        if (seed.storyAvailable() != null) this.storyAvailable = seed.storyAvailable();

        if (seed.role() != null) this.role = seed.role();
        if (seed.personality() != null) this.personality = seed.personality();
        if (seed.personalitySecret() != null) this.personalitySecret = seed.personalitySecret();
        if (seed.tone() != null) this.tone = seed.tone();
        if (seed.toneSecret() != null) this.toneSecret = seed.toneSecret();
        if (seed.oocExample() != null) this.oocExample = seed.oocExample();
        if (seed.storyBehaviorGuide() != null) this.storyBehaviorGuide = seed.storyBehaviorGuide();
        // [Phase 6 도그푸딩 #3] 영혼 필드
        if (seed.backstory() != null) this.backstory = seed.backstory();
        if (seed.coreValues() != null) this.coreValues = seed.coreValues();
        if (seed.flaws() != null) this.flaws = seed.flaws();
        if (seed.speechQuirks() != null) this.speechQuirks = seed.speechQuirks();
        if (seed.promotionScenarios() != null) this.promotionScenarios = seed.promotionScenarios();
        if (seed.easterEggDialogue() != null) this.easterEggDialogue = seed.easterEggDialogue();
        if (seed.defaultOutfit() != null) this.defaultOutfit = seed.defaultOutfit();
        if (seed.defaultLocation() != null) this.defaultLocation = seed.defaultLocation();
        if (seed.baseOutfits() != null) this.baseOutfits = seed.baseOutfits();
        if (seed.baseLocations() != null) this.baseLocations = seed.baseLocations();
        if (seed.acquaintanceUnlockOutfits() != null) this.acquaintanceUnlockOutfits = seed.acquaintanceUnlockOutfits();
        if (seed.acquaintanceUnlockLocations() != null) this.acquaintanceUnlockLocations = seed.acquaintanceUnlockLocations();
        if (seed.friendUnlockOutfits() != null) this.friendUnlockOutfits = seed.friendUnlockOutfits();
        if (seed.friendUnlockLocations() != null) this.friendUnlockLocations = seed.friendUnlockLocations();
        if (seed.loverUnlockOutfits() != null) this.loverUnlockOutfits = seed.loverUnlockOutfits();
        if (seed.loverUnlockLocations() != null) this.loverUnlockLocations = seed.loverUnlockLocations();
        if (seed.outfitDescriptions() != null) this.outfitDescriptions = seed.outfitDescriptions();
        // [D-27 동반 · E-3 ④.9] 빈 문자열 시드를 DB에 영속시키지 않는다 — getEffective* 폴백이
        // isBlank()로 방어하더라도, ""가 저장되면 어드민 화면·시드 감사에서 '값 있음'으로 보인다.
        if (seed.endingRoleDesc() != null && !seed.endingRoleDesc().isBlank()) this.endingRoleDesc = seed.endingRoleDesc();
        if (seed.endingQuoteHappy() != null && !seed.endingQuoteHappy().isBlank()) this.endingQuoteHappy = seed.endingQuoteHappy();
        if (seed.endingQuoteBad() != null && !seed.endingQuoteBad().isBlank()) this.endingQuoteBad = seed.endingQuoteBad();
        if (seed.introNarration() != null) this.introNarration = seed.introNarration();
        if (seed.firstGreeting() != null) this.firstGreeting = seed.firstGreeting();

        // [Phase 5.5-Theater]
        if (seed.worldId() != null) {
            this.worldId = WorldId.fromStringOrNull(seed.worldId());
        }
        if (seed.theaterAvailable() != null) this.theaterAvailable = seed.theaterAvailable();
        if (seed.homeLocations() != null) this.homeLocations = seed.homeLocations();
        if (seed.theaterIntroBeat() != null) this.theaterIntroBeat = seed.theaterIntroBeat();

        // [2026-07-22 프로필 뷰] 몰입형 신상 — 공식 캐릭터는 시드 수기 입력
        if (seed.height() != null) this.height = seed.height();
        if (seed.likes() != null) this.likes = seed.likes();
        if (seed.dislikes() != null) this.dislikes = seed.dislikes();
        if (seed.hobby() != null) this.hobby = seed.hobby();
        if (seed.moodTags() != null) this.moodTags = seed.moodTags();
        if (seed.profileQuote() != null) this.profileQuote = seed.profileQuote();
        // [2026-07-31 난이도] 시드 문자열 → enum (무효값은 무시 — 기존값 유지)
        if (seed.difficulty() != null) {
            var parsed = com.spring.aichat.domain.enums.CharacterDifficulty.fromStringOrNull(seed.difficulty());
            if (parsed != null) this.difficulty = parsed;
        }
        // [2026-08-04 남캐] 성별 시드 — 공식 남캐 편입 대비(잘 뽑힌 UGC의 공식 승격 경로)
        if (seed.gender() != null) {
            var parsedGender = com.spring.aichat.domain.enums.CharacterGender.fromStringOrNull(seed.gender());
            if (parsedGender != null) this.gender = parsedGender;
        }

        // [2026-07-30 A-4 동반 픽스] appearance/clothing/age가 시드 바인딩만 되고 여기서 미복사돼
        // YAML의 공식 외형 데이터가 DB에 영속된 적이 없던 누락 수정 (UGC는 createUgc로 정상이었음).
        if (seed.appearance() != null) this.appearance = seed.appearance();
        if (seed.clothing() != null) this.clothing = seed.clothing();
        if (seed.age() != null) this.age = seed.age();

        // [2026-07-30 A-4/B-3] 실시간 일러 정체성 태그 — 공식 캐릭터 시드 입력
        if (seed.appearanceTags() != null) this.appearanceTags = seed.appearanceTags();
        if (seed.personaTags() != null) this.personaTags = seed.personaTags();
        if (seed.basePose() != null) this.basePose = seed.basePose();

        // [UGC v1] YAML 시드 = 공식 캐릭터 불변식 (신규 시드에도 Secret 허용 보장 — V9 일괄 UPDATE와 동일 의미)
        this.source = CharacterSource.OFFICIAL;
        this.visibility = CharacterVisibility.PUBLIC;
        this.secretEligible = true;
        this.ownerUserId = null;
    }

    // ── 기존 편의 메서드 ──

    public String getEffectivePersonality(boolean isSecretMode) {
        if (isSecretMode && personalitySecret != null && !personalitySecret.isBlank()) {
            return personalitySecret;
        }
        return personality != null ? personality : "다정하고 따뜻한 성격";
    }

    public String getEffectiveTone(boolean isSecretMode) {
        if (isSecretMode && toneSecret != null && !toneSecret.isBlank()) {
            return toneSecret;
        }
        return tone != null ? tone : "따뜻한 말투";
    }

    public String getEffectiveOocExample() {
        return oocExample != null ? oocExample
            : name + "은(는) 그런 어려운 말은 잘 몰라요...";
    }

    public String getEffectiveDefaultOutfit() {
        return defaultOutfit != null ? defaultOutfit : "MAID";
    }

    public String getEffectiveDefaultLocation() {
        return defaultLocation != null ? defaultLocation : "ENTRANCE";
    }

    public String getEffectiveRole() {
        return role != null ? role : name;
    }

    // [D-27 · docs/19_assets/decision_agenda.md D-27 (E-3 ④.10)] 엔딩 인용구 폴백은
    // `!= null`이 아니라 `isBlank()`로 판정한다. 빈 문자열 시드("")가 null 검사를 통과해
    // 극장 엔딩(TheaterEndingService:125-126·325-335)·엔딩(EndingService:169-171)이
    // 대사 없는 씬을 렌더하던 결함. 위 getEffective* 계열의 기존 관례와도 정합.
    public String getEffectiveEndingRoleDesc() {
        return (endingRoleDesc != null && !endingRoleDesc.isBlank())
            ? endingRoleDesc : "a character in a visual novel";
    }

    public String getEffectiveEndingQuoteHappy() {
        return (endingQuoteHappy != null && !endingQuoteHappy.isBlank()) ? endingQuoteHappy
            : "당신과의 모든 순간이, " + name + "에겐 기적이었어요.";
    }

    public String getEffectiveEndingQuoteBad() {
        return (endingQuoteBad != null && !endingQuoteBad.isBlank()) ? endingQuoteBad
            : "그 분이 처음 문을 열었을 때의 온기가... 아직도 손끝에 남아 있습니다.";
    }

    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
    //  [Phase 4 Fix] 캐릭터별 복장/장소 해금 로직
    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━

    private Set<String> parseCommaSet(String csv) {
        if (csv == null || csv.isBlank()) return new LinkedHashSet<>();
        Set<String> set = new LinkedHashSet<>();
        for (String s : csv.split(",")) {
            String trimmed = s.trim().toUpperCase();
            if (!trimmed.isEmpty()) set.add(trimmed);
        }
        return set;
    }

    /**
     * @param relationGated [블록 D · §G-5] 관계 단계별 해금(LOCK) 적용 여부.
     *   false면 전 복장 개방 — 복장 값 자체는 살아있는 연출 변수이고 죽이는 건 LOCK 규칙뿐이다
     *   (impl_spec §5). UGC 복장이 1종이라 이 문법은 공식 4캐릭 전용 no-op였다.
     */
    public Set<String> getAllowedOutfits(RelationStatus status, boolean isSecret, boolean relationGated) {
        Set<String> all = getAllOutfits();
        if (isSecret || !relationGated) return all;

        Set<String> allowed = new LinkedHashSet<>(getBaseOutfitSet());
        if (status.ordinal() >= RelationStatus.ACQUAINTANCE.ordinal()) {
            allowed.addAll(parseCommaSet(acquaintanceUnlockOutfits));
        }
        if (status.ordinal() >= RelationStatus.FRIEND.ordinal()) {
            allowed.addAll(parseCommaSet(friendUnlockOutfits));
        }
        if (status.ordinal() >= RelationStatus.LOVER.ordinal()) {
            allowed.addAll(parseCommaSet(loverUnlockOutfits));
        }
        return allowed;
    }

    /** @param relationGated [블록 D · §G-5] 관계 단계별 해금 적용 여부. false면 전 장소 개방. */
    public Set<String> getAllowedLocations(RelationStatus status, boolean isSecret, boolean relationGated) {
        Set<String> all = getAllLocations();
        if (isSecret || !relationGated) return all;

        Set<String> allowed = new LinkedHashSet<>(getBaseLocationSet());
        if (status.ordinal() >= RelationStatus.ACQUAINTANCE.ordinal()) {
            allowed.addAll(parseCommaSet(acquaintanceUnlockLocations));
        }
        if (status.ordinal() >= RelationStatus.FRIEND.ordinal()) {
            allowed.addAll(parseCommaSet(friendUnlockLocations));
        }
        if (status.ordinal() >= RelationStatus.LOVER.ordinal()) {
            allowed.addAll(parseCommaSet(loverUnlockLocations));
        }
        return allowed;
    }

    public Set<String> getAllOutfits() {
        Set<String> all = new LinkedHashSet<>(getBaseOutfitSet());
        all.addAll(parseCommaSet(acquaintanceUnlockOutfits));
        all.addAll(parseCommaSet(friendUnlockOutfits));
        all.addAll(parseCommaSet(loverUnlockOutfits));
        return all;
    }

    public Set<String> getAllLocations() {
        Set<String> all = new LinkedHashSet<>(getBaseLocationSet());
        all.addAll(parseCommaSet(acquaintanceUnlockLocations));
        all.addAll(parseCommaSet(friendUnlockLocations));
        all.addAll(parseCommaSet(loverUnlockLocations));
        return all;
    }

    public Set<String> getBaseOutfitSet() {
        Set<String> set = parseCommaSet(baseOutfits);
        if (set.isEmpty()) set.add(getEffectiveDefaultOutfit());
        return set;
    }

    public Set<String> getBaseLocationSet() {
        Set<String> set = parseCommaSet(baseLocations);
        if (set.isEmpty()) set.add(getEffectiveDefaultLocation());
        return set;
    }

    public record UnlockInfo(String type, String name, String displayName) {}

    public List<UnlockInfo> getUnlocksForRelation(RelationStatus relation) {
        List<UnlockInfo> unlocks = new ArrayList<>();
        String unlockOutfits = switch (relation) {
            case ACQUAINTANCE -> acquaintanceUnlockOutfits;
            case FRIEND -> friendUnlockOutfits;
            case LOVER -> loverUnlockOutfits;
            default -> null;
        };
        String unlockLocations = switch (relation) {
            case ACQUAINTANCE -> acquaintanceUnlockLocations;
            case FRIEND -> friendUnlockLocations;
            case LOVER -> loverUnlockLocations;
            default -> null;
        };

        if (unlockLocations != null) {
            for (String loc : parseCommaSet(unlockLocations)) {
                unlocks.add(new UnlockInfo("LOCATION", loc, loc));
            }
        }
        if (unlockOutfits != null) {
            for (String outfit : parseCommaSet(unlockOutfits)) {
                unlocks.add(new UnlockInfo("OUTFIT", outfit, outfit));
            }
        }
        return unlocks;
    }

    public String buildOutfitDescriptionsForPrompt(RelationStatus status, boolean isSecret, boolean relationGated) {
        if (outfitDescriptions == null || outfitDescriptions.isBlank()) return "";

        Set<String> allowed = getAllowedOutfits(status, isSecret, relationGated);
        StringBuilder sb = new StringBuilder();
        for (String line : outfitDescriptions.split("\n")) {
            String trimmed = line.trim();
            if (trimmed.isEmpty()) continue;
            int colonIdx = trimmed.indexOf(':');
            if (colonIdx <= 0) continue;
            String outfitKey = trimmed.substring(0, colonIdx).trim().toUpperCase();
            if (allowed.contains(outfitKey)) {
                sb.append("- ").append(trimmed).append("\n");
            }
        }
        return sb.toString();
    }

    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
    //  [Phase 5.5-Theater] Theater 전용 편의 메서드
    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━

    /**
     * Theater 장소 선택 분기용 영역 장소 리스트
     * 줄 구분 파싱. 비어있으면 defaultLocation만 반환.
     */
    public List<String> getHomeLocationList() {
        if (homeLocations == null || homeLocations.isBlank()) {
            String defaultLoc = getEffectiveDefaultLocation();
            List<String> fallback = new ArrayList<>();
            fallback.add(defaultLoc);
            return fallback;
        }
        List<String> list = new ArrayList<>();
        for (String line : homeLocations.split("\n")) {
            String trimmed = line.trim();
            if (!trimmed.isEmpty()) list.add(trimmed);
        }
        return list.isEmpty() ? List.of(getEffectiveDefaultLocation()) : list;
    }

    public boolean isTheaterAvailable() {
        // [2026-07-31 에픽 A] 무대(공식 또는 UGC 월드)가 있어야 Theater 가능 —
        // UGC는 UGC 월드 연결만 개방(격리 확정), 실개방은 ugc.modes.theater-enabled 게이트.
        return theaterAvailable && (worldId != null || ugcWorldId != null);
    }

    public String getEffectiveTheaterIntroBeat() {
        return theaterIntroBeat != null ? theaterIntroBeat
            : name + "과의 첫 만남. 운명이 갈리는 순간이 다가온다.";
    }

    // [Phase 6] 관리자 노출 토글 — 좁은 도메인 뮤테이터.
    public void setHidden(boolean hidden) { this.hidden = hidden; }
    public void setStoryAvailable(boolean storyAvailable) { this.storyAvailable = storyAvailable; }
    public void setTheaterAvailable(boolean theaterAvailable) { this.theaterAvailable = theaterAvailable; }
    public java.util.Set<String> getSeedLockedFieldSet() { return com.spring.aichat.domain.common.SeedLocks.parse(seedLockedFields); }
    public boolean isSeedLocked() { return !getSeedLockedFieldSet().isEmpty(); }
    public void lockSeedFields(java.util.Collection<String> fields) {
        this.seedLockedFields = com.spring.aichat.domain.common.SeedLocks.merge(seedLockedFields, fields);
    }
    public void unlockSeed() { this.seedLockedFields = null; }

    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
    //  [2026-11-09 백오피스 콘텐츠 편집] 부분 갱신 — null 필드는 변경 없음
    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
    //  선택 텍스트의 빈 문자열은 null로 저장한다(E-3 ④.9 — ""가 '값 있음'으로 보이지 않게).
    //  필수 컬럼(name/baseSystemPrompt/llmModelName)의 빈 값과 컬럼 길이 초과는 거부한다.
    //  편집 대상 밖: slug(시드 키)·소유/공개/심사 상태(UGC 심사 흐름 소관)·세계관 연결(방 무결성)·
    //  의상/장소 enum 키 CSV·일러 정체성 태그(이미지 파이프라인 소관).

    public record AdminContentEdit(
        String name, String tagline, String description, String thumbnailUrl, String defaultImageUrl,
        String role, Integer age, String llmModelName, String ttsVoiceId,
        String height, String likes, String dislikes, String hobby, String moodTags, String profileQuote,
        String difficulty,
        String baseSystemPrompt, String personality, String personalitySecret, String tone, String toneSecret,
        String oocExample, String storyBehaviorGuide,
        String appearance, String clothing, String backstory, String coreValues, String flaws,
        String speechQuirks, String promotionScenarios, String easterEggDialogue,
        String introNarration, String firstGreeting,
        String endingRoleDesc, String endingQuoteHappy, String endingQuoteBad,
        String homeLocations, String theaterIntroBeat
    ) {}

    /**
     * @return 실제로 값이 바뀐 필드명 목록(감사 로그·시드 잠금 판정용)
     * @throws IllegalArgumentException 필수값 공란·길이 초과·무효 enum
     */
    public List<String> applyAdminEdit(AdminContentEdit e) {
        List<String> changed = new java.util.ArrayList<>();
        name = editText(changed, "name", name, e.name(), 50, true);
        tagline = editText(changed, "tagline", tagline, e.tagline(), 100, false);
        description = editText(changed, "description", description, e.description(), 0, false);
        thumbnailUrl = editText(changed, "thumbnailUrl", thumbnailUrl, e.thumbnailUrl(), 500, false);
        defaultImageUrl = editText(changed, "defaultImageUrl", defaultImageUrl, e.defaultImageUrl(), 500, false);
        role = editText(changed, "role", role, e.role(), 100, false);
        if (e.age() != null) {
            if (e.age() < 1 || e.age() > 9999) throw new IllegalArgumentException("age: 1~9999 범위여야 합니다");
            if (!e.age().equals(age)) { age = e.age(); changed.add("age"); }
        }
        llmModelName = editText(changed, "llmModelName", llmModelName, e.llmModelName(), 100, true);
        ttsVoiceId = editText(changed, "ttsVoiceId", ttsVoiceId, e.ttsVoiceId(), 100, false);

        height = editText(changed, "height", height, e.height(), 30, false);
        likes = editText(changed, "likes", likes, e.likes(), 200, false);
        dislikes = editText(changed, "dislikes", dislikes, e.dislikes(), 200, false);
        hobby = editText(changed, "hobby", hobby, e.hobby(), 200, false);
        moodTags = editText(changed, "moodTags", moodTags, e.moodTags(), 200, false);
        profileQuote = editText(changed, "profileQuote", profileQuote, e.profileQuote(), 200, false);
        if (e.difficulty() != null && e.difficulty().isBlank()) {
            // 공란 = 미지정(null → getDifficultyOrDefault()가 NORMAL) — nullable 컬럼이라 비우기 허용
            if (difficulty != null) { difficulty = null; changed.add("difficulty"); }
        } else if (e.difficulty() != null) {
            var parsed = com.spring.aichat.domain.enums.CharacterDifficulty.fromStringOrNull(e.difficulty());
            if (parsed == null) throw new IllegalArgumentException("difficulty: 알 수 없는 값 '" + e.difficulty() + "'");
            if (parsed != difficulty) { difficulty = parsed; changed.add("difficulty"); }
        }

        baseSystemPrompt = editText(changed, "baseSystemPrompt", baseSystemPrompt, e.baseSystemPrompt(), 0, true);
        personality = editText(changed, "personality", personality, e.personality(), 0, false);
        personalitySecret = editText(changed, "personalitySecret", personalitySecret, e.personalitySecret(), 0, false);
        tone = editText(changed, "tone", tone, e.tone(), 300, false);
        toneSecret = editText(changed, "toneSecret", toneSecret, e.toneSecret(), 300, false);
        oocExample = editText(changed, "oocExample", oocExample, e.oocExample(), 0, false);
        storyBehaviorGuide = editText(changed, "storyBehaviorGuide", storyBehaviorGuide, e.storyBehaviorGuide(), 0, false);

        appearance = editText(changed, "appearance", appearance, e.appearance(), 0, false);
        clothing = editText(changed, "clothing", clothing, e.clothing(), 0, false);
        backstory = editText(changed, "backstory", backstory, e.backstory(), 0, false);
        coreValues = editText(changed, "coreValues", coreValues, e.coreValues(), 0, false);
        flaws = editText(changed, "flaws", flaws, e.flaws(), 0, false);
        speechQuirks = editText(changed, "speechQuirks", speechQuirks, e.speechQuirks(), 0, false);
        promotionScenarios = editText(changed, "promotionScenarios", promotionScenarios, e.promotionScenarios(), 0, false);
        easterEggDialogue = editText(changed, "easterEggDialogue", easterEggDialogue, e.easterEggDialogue(), 0, false);

        introNarration = editText(changed, "introNarration", introNarration, e.introNarration(), 0, false);
        firstGreeting = editText(changed, "firstGreeting", firstGreeting, e.firstGreeting(), 0, false);
        endingRoleDesc = editText(changed, "endingRoleDesc", endingRoleDesc, e.endingRoleDesc(), 200, false);
        endingQuoteHappy = editText(changed, "endingQuoteHappy", endingQuoteHappy, e.endingQuoteHappy(), 0, false);
        endingQuoteBad = editText(changed, "endingQuoteBad", endingQuoteBad, e.endingQuoteBad(), 0, false);

        homeLocations = editText(changed, "homeLocations", homeLocations, e.homeLocations(), 0, false);
        theaterIntroBeat = editText(changed, "theaterIntroBeat", theaterIntroBeat, e.theaterIntroBeat(), 0, false);
        return changed;
    }

    /** @param maxLen 0 = 제한 없음(TEXT) */
    private static String editText(List<String> changed, String field, String current, String next,
                                   int maxLen, boolean required) {
        if (next == null) return current;
        String normalized = next.isBlank() ? null : next;
        if (normalized == null && required) throw new IllegalArgumentException(field + ": 비울 수 없습니다");
        if (normalized != null && maxLen > 0 && normalized.length() > maxLen)
            throw new IllegalArgumentException(field + ": 최대 " + maxLen + "자입니다 (현재 " + normalized.length() + "자)");
        if (java.util.Objects.equals(current, normalized)) return current;
        changed.add(field);
        return normalized;
    }

    /** 관리 용도: Theater 메타데이터 수동 업데이트 */
    public void updateTheaterMetadata(WorldId worldId, boolean theaterAvailable,
                                      String homeLocations, String theaterIntroBeat) {
        this.worldId = worldId;
        this.theaterAvailable = theaterAvailable;
        this.homeLocations = homeLocations;
        this.theaterIntroBeat = theaterIntroBeat;
    }

    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
    //  [UGC v1] 생성·접근·심사
    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━

    /** UGC 캐릭터 생성 스펙 — Stage 0 산출 + 에셋 바인딩 결과를 도메인으로 전달하는 경계 레코드. */
    public record UgcCharacterSpec(
        Long ownerUserId,
        String name,
        String slug,
        String baseSystemPrompt,
        String llmModelName,
        String tagline,
        String description,
        String role,
        /**
         * [안건 9-D · docs/19_assets/decisions_confirmed.md §C] 캐릭터 나이 (Stage 0 산출).
         * 이 슬롯이 없어 위저드가 표시까지 하는 age가 바인딩에서 통째로 버려졌고,
         * 그 결과 모든 UGC 캐릭터가 프롬프트에 `- Age: null` 리터럴을 실었다.
         * 시크릿 자격 판정(SecretModeService·AdminUgcReviewService)의 유일한 판정 소스이기도 하다.
         */
        Integer age,
        String personality,
        String tone,
        String appearance,
        String clothing,
        String backstory,
        String coreValues,
        String flaws,
        String speechQuirks,
        String firstGreeting,
        /** 첫 만남 장면 묘사 — SYSTEM 나레이션 채널 (공식 intro-narration과 동일 렌더 경로). */
        String introNarration,
        String defaultImageUrl,
        String thumbnailUrl,
        String defaultOutfit,
        WorldId worldId,
        /** [세계관 빌더] UGC 월드 연결 (worldId와 배타 — 위저드 3택 중 '내 커스텀 월드'). */
        Long ugcWorldId,
        // ── [2026-07-22 프로필 뷰] 몰입형 신상 (Stage0 산출 — 전부 선택) ──
        String height,
        String likes,
        String dislikes,
        String hobby,
        /** 무드 태그 CSV — persona 태그 조인. */
        String moodTags,
        /** 프로필 카드 한 줄 문장 (Stage0 산출 profile_quote). */
        String profileQuote,
        // ── [2026-07-30 A-4/B-3] 실시간 일러 정체성 태그 (Stage0 산출 CSV) ──
        String appearanceTags,
        String personaTags,
        String basePose
    ) {}

    /**
     * UGC 캐릭터 바인딩 (Stage 4).
     * 불변식: source=UGC · visibility=PRIVATE(공개는 승인제) · secretEligible=false(승인 전 차단).
     *
     * <p>[2026-07-31 에픽 A] STORY/THEATER 개방(격리 확정): <b>UGC 월드 연결 캐릭터만</b>
     * story/theaterAvailable=true — 공식 월드 연결 UGC 캐릭터는 SANDBOX 유지(공식 STORY
     * 캐스트가 월드 풀에서 자동 파생되므로, 공식 월드에 開放하면 타 유저 방에 자동 합류하는
     * 캐스트 오염이 구조적으로 발생한다). 실개방은 서비스 게이트(ugc.modes.*)가 통제.
     */
    public static Character createUgc(UgcCharacterSpec spec) {
        Character c = new Character(spec.name(), spec.slug(), spec.baseSystemPrompt(), spec.llmModelName());
        c.ownerUserId = spec.ownerUserId();
        c.source = CharacterSource.UGC;
        c.visibility = CharacterVisibility.PRIVATE;
        c.secretEligible = false;
        c.secretReviewStatus = SecretReviewStatus.NONE;
        c.storyAvailable = spec.ugcWorldId() != null;
        c.theaterAvailable = spec.ugcWorldId() != null;
        c.hidden = false;

        c.tagline = spec.tagline();
        c.description = spec.description();
        c.role = spec.role();
        // [안건 9-D · docs/19_assets/decisions_confirmed.md §C] Stage 0 age 배선.
        // 미성년 캐릭터도 만들 수 있다 — 적힌 나이를 그대로 담아야 시크릿 자격 판정(19+)이 맞다.
        c.age = spec.age();
        c.personality = spec.personality();
        c.tone = spec.tone();
        c.appearance = spec.appearance();
        c.clothing = spec.clothing();
        c.backstory = spec.backstory();
        c.coreValues = spec.coreValues();
        c.flaws = spec.flaws();
        c.speechQuirks = spec.speechQuirks();
        c.firstGreeting = spec.firstGreeting();
        c.introNarration = spec.introNarration();
        c.defaultImageUrl = spec.defaultImageUrl();
        c.thumbnailUrl = spec.thumbnailUrl();
        c.defaultOutfit = spec.defaultOutfit();
        requireWorldXor(spec.worldId(), spec.ugcWorldId());
        c.worldId = spec.worldId();
        c.ugcWorldId = spec.ugcWorldId();
        c.height = spec.height();
        c.likes = spec.likes();
        c.dislikes = spec.dislikes();
        c.hobby = spec.hobby();
        c.moodTags = spec.moodTags();
        c.profileQuote = spec.profileQuote();
        c.appearanceTags = spec.appearanceTags();
        c.personaTags = spec.personaTags();
        c.basePose = spec.basePose();
        return c;
    }

    public boolean isUgc() {
        return source == CharacterSource.UGC;
    }

    public boolean isOwnedBy(Long userId) {
        return ownerUserId != null && ownerUserId.equals(userId);
    }

    /** 접근 규칙: PUBLIC은 전체, 그 외(PRIVATE/PENDING_PUBLIC)는 소유자만. */
    public boolean isAccessibleBy(Long userId) {
        return visibility.isPubliclyVisible() || isOwnedBy(userId);
    }

    // ── [세계관 빌더] 월드 연결/변경 (에셋 무관, 무료 — updateUgcTexts와 동일 정책) ──

    /**
     * 공식 세계관 연결 — UGC 월드 연결은 해제된다(XOR 유지).
     * [에픽 A 격리] 공식 월드 연결 UGC 캐릭터는 SANDBOX 전용 — STORY/THEATER 플래그 강제 해제.
     */
    public void linkOfficialWorld(WorldId worldId) {
        requireUgc();
        this.worldId = worldId;
        this.ugcWorldId = null;
        this.storyAvailable = false;
        this.theaterAvailable = false;
    }

    /**
     * UGC 월드 연결 — 공식 연결은 해제된다(XOR 유지). 승인 게이트는 서비스 계층 책임.
     * [에픽 A] UGC 월드 무대의 STORY/THEATER 개방 대상으로 마킹(실개방은 ugc.modes.* 게이트).
     */
    public void linkUgcWorld(Long ugcWorldId) {
        requireUgc();
        if (!Objects.equals(this.ugcWorldId, ugcWorldId)) reopenSecretReview();
        this.ugcWorldId = ugcWorldId;
        this.worldId = null;
        this.storyAvailable = true;
        this.theaterAvailable = true;
    }

    /** 세계관 연결 해제 ('나중에 연결' 회귀) — 무대가 없으므로 STORY/THEATER도 해제. */
    public void unlinkWorld() {
        requireUgc();
        this.worldId = null;
        this.ugcWorldId = null;
        this.storyAvailable = false;
        this.theaterAvailable = false;
    }

    private static void requireWorldXor(WorldId worldId, Long ugcWorldId) {
        if (worldId != null && ugcWorldId != null) {
            throw new IllegalArgumentException("공식 세계관과 UGC 월드는 동시 연결 불가");
        }
    }

    /**
     * UGC 텍스트 설정 수정 (완성 화면 인라인 수정 — 에셋 무관, 무료).
     * [2026-07-30 P1 빈값=삭제] tagline은 빈 문자열=삭제(null). 프롬프트 필수 필드
     * (name/personality/tone/firstGreeting)는 빈 문자열도 '유지' — "" 저장으로
     * getEffective* 폴백이 무력화되는 사고 방지.
     *
     * @return 이 수정으로 PUBLIC → PENDING_PUBLIC 재심사 회귀가 일어났으면 true (안건 20 (A))
     */
    public boolean updateUgcTexts(String name, String tagline, String personality,
                                  String tone, String firstGreeting) {
        boolean changed = false;
        if (name != null && !name.isBlank() && !name.equals(this.name)) { this.name = name; changed = true; }
        if (tagline != null) {
            String next = tagline.isBlank() ? null : tagline;
            if (!Objects.equals(next, this.tagline)) { this.tagline = next; changed = true; }
        }
        if (personality != null && !personality.isBlank() && !personality.equals(this.personality)) {
            this.personality = personality; changed = true;
        }
        if (tone != null && !tone.isBlank() && !tone.equals(this.tone)) { this.tone = tone; changed = true; }
        if (firstGreeting != null && !firstGreeting.isBlank() && !firstGreeting.equals(this.firstGreeting)) {
            this.firstGreeting = firstGreeting; changed = true;
        }

        // [안건 20 (A) · docs/19_assets/decisions_confirmed.md §B #20] 승인 후 텍스트 수정 재심사 회귀.
        // 여기 다섯 필드가 곧 심사 대상 텍스트다. 회귀가 없으면 심사를 통과시킨 뒤 personality/tone/
        // firstGreeting을 통째로 갈아끼우는 것이 무료·무제한이라 공개 심사가 무력화된다
        // (UgcWorld.updateTexts:112-126이 월드 트랙에서 이미 쓰는 것과 같은 원칙 — 캐릭터만 비대칭이었다).
        // PUBLIC만 되돌린다: PRIVATE는 심사 대상이 아니고, PENDING_PUBLIC은 이미 대기 상태다.
        // 시크릿 승인도 글을 보고 내준 것이다 — 승인 뒤에 미성년으로 고쳐 쓰는 길을 막으려면 다시 봐야 한다. 일반 대화는 그대로 된다.
        if (changed) reopenSecretReview();
        if (changed && visibility == CharacterVisibility.PUBLIC) {
            this.visibility = CharacterVisibility.PENDING_PUBLIC;
            return true;
        }
        return false;
    }

    /**
     * [E-5.3.b · 안건 20 (A)의 미적용분] 연결된 월드의 심사 대상 내용(텍스트·장소)이 바뀌어 재심사가
     * 필요해졌을 때 PUBLIC 캐릭터를 대기 상태로 되돌린다.
     *
     * <p>{@link #requestPublish()}를 쓰면 안 된다 — 그쪽은 PUBLIC에 대해
     * {@code IllegalStateException}을 던져서 월드 수정 트랜잭션을 통째로 롤백시킨다
     * ({@code addLocation}은 1E 과금 경로라 더 위험하다). 레지스터의 원 수정안이 그 함정에 걸려 있었다.
     *
     * <p>{@link #updateUgcTexts}와 같은 계약: 되돌렸으면 true. PRIVATE는 심사 대상이 아니고
     * PENDING_PUBLIC은 이미 대기 상태라 둘 다 건드리지 않는다.
     */
    public boolean revertToReviewForWorldChange() {
        if (isUgc() && visibility == CharacterVisibility.PUBLIC) {
            this.visibility = CharacterVisibility.PENDING_PUBLIC;
            return true;
        }
        return false;
    }

    // ── 공개 심사 경로 ──

    public void requestPublish() {
        requireUgc();
        if (visibility == CharacterVisibility.PUBLIC) {
            throw new IllegalStateException("이미 공개된 캐릭터: " + id);
        }
        this.visibility = CharacterVisibility.PENDING_PUBLIC;
    }

    public void cancelPublishRequest() {
        requireUgc();
        if (visibility == CharacterVisibility.PENDING_PUBLIC) {
            this.visibility = CharacterVisibility.PRIVATE;
        }
    }

    /** 승인 큐: 공개 승인 (+선택적 Secret 동시 판정은 approveSecret 별도 호출). */
    public void approvePublish(String note) {
        requireUgc();
        this.visibility = CharacterVisibility.PUBLIC;
        this.reviewNote = note;
    }

    /** 승인 큐: 공개 반려 → PRIVATE 회귀 + 사유. */
    public void rejectPublish(String note) {
        requireUgc();
        this.visibility = CharacterVisibility.PRIVATE;
        this.reviewNote = note;
    }

    /**
     * [2026-07-30 P0 공개 철회] PUBLIC/PENDING_PUBLIC → PRIVATE 즉시 회귀 — 소유자 자진 철회·
     * 어드민 강제 철회(부적절 공개 캐릭터 즉시 내림) 공용. 모든 노출 표면(프로필·방 생성·탐색 피드)이
     * {@link #isAccessibleBy}로 수렴하므로 신규 노출은 이 전환만으로 차단된다.
     * 타 유저의 기존 방은 채팅 전송 경로의 접근 재검증이 막는다(ChatStreamService).
     */
    public void unpublish(String note) {
        requireUgc();
        if (visibility == CharacterVisibility.PRIVATE) {
            throw new IllegalStateException("이미 비공개 캐릭터: " + id);
        }
        this.visibility = CharacterVisibility.PRIVATE;
        if (note != null && !note.isBlank()) this.reviewNote = note;
    }

    // ── Secret 심사 경로 (독립 — PRIVATE 캐릭터도 단독 신청 가능) ──

    public void requestSecretReview() {
        requireUgc();
        if (secretEligible) {
            throw new IllegalStateException("이미 Secret 허용된 캐릭터: " + id);
        }
        this.secretReviewStatus = SecretReviewStatus.PENDING;
    }

    /** 심사받은 글(캐릭터·연결된 세계관)이 바뀌면 시크릿 승인을 거두고 다시 심사로 보낸다. 승인 전이면 아무것도 하지 않는다. */
    public void reopenSecretReview() {
        if (!secretEligible) return;
        this.secretEligible = false;
        this.secretReviewStatus = SecretReviewStatus.PENDING;
    }

    public void approveSecret(String note) {
        requireUgc();
        this.secretEligible = true;
        this.secretReviewStatus = SecretReviewStatus.APPROVED;
        if (note != null) this.reviewNote = note;
    }

    public void rejectSecret(String note) {
        requireUgc();
        this.secretEligible = false;
        this.secretReviewStatus = SecretReviewStatus.REJECTED;
        if (note != null) this.reviewNote = note;
    }

    private void requireUgc() {
        if (!isUgc()) {
            throw new IllegalStateException("공식 캐릭터에 UGC 전용 연산 시도: " + id);
        }
    }
}
