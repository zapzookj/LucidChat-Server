package com.spring.aichat.dto.chat;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;

/**
 * [Phase 5.5-NPC] Scene.speaker 필드 추가
 * [Phase 5.5-EV]  topic_concluded, event_status 필드
 * [Phase 5.5-Illust] generate_illustration, new_location_name, location_description 추가
 * [Phase 6-Illust] location_canonical_key, illustration_scene_hint 추가
 *
 * <p>Phase 6 신규 필드 의미:
 * <ul>
 *   <li>{@code location_canonical_key} — 배경 캐시 매칭용 정규화 키.
 *       양식: {@code "<WORLD>__<CATEGORY>_<MOD1>_<MOD2>..."} (SCREAMING_SNAKE_CASE).
 *       예) {@code "MODERN__CAFE_NIGHT_UNMANNED"}, {@code "MEDIEVAL_FANTASY__TAVERN_DUSK_QUIET"}.
 *       표시명이 미묘하게 달라도 같은 카테고리는 cache hit. 세계관 prefix로 시대 정합성 보장.</li>
 *   <li>{@code illustration_scene_hint} — 캐릭터 일러스트의 자세/액션/시츄에이션 hint.
 *       Danbooru 영문 콤마 키워드 (SDXL prompt 직삽입 가능).
 *       매 LLM 응답마다 nullable로 출력 시도 → ChatRoom.lastIllustrationHint에 영속화.
 *       Manual/Auto 일러스트 트리거 모두 이 필드를 단일 source로 활용.</li>
 * </ul>
 */
public record AiJsonOutput(
    String reasoning, List<Scene> scenes,
    @JsonProperty("affection_change") int affectionChange,
    @JsonProperty("easter_egg_trigger") String easterEggTrigger,
    @JsonProperty("stat_changes") StatChanges statChanges,
    @JsonProperty("inner_thought") String innerThought,
    @JsonProperty("topic_concluded") Boolean topicConcluded,
    @JsonProperty("event_status") String eventStatus,

    // ── [Phase 5.5-Illust] 실시간 일러스트 생성 트리거 ──
    @JsonProperty("generate_illustration") Boolean generateIllustration,

    // ── [Phase 5.5-Illust] 새로운 장소 전환 ──
    @JsonProperty("new_location_name") String newLocationName,
    @JsonProperty("location_description") String locationDescription,

    // ── [Phase 6-Illust] 신규 필드 ──
    @JsonProperty("location_canonical_key") String locationCanonicalKey,
    @JsonProperty("illustration_scene_hint") String illustrationSceneHint,

    // ── [2026-07-30 A-1 재피벗] 매턴 씬 일러 (illustration.scene.enabled일 때만 프롬프트가 지시 —
    //     비활성이면 LLM이 출력하지 않아 null, 전체 파이프라인 무영향) ──
    /** 옵트아웃 반전(디오라마 검증): 기본 매턴 렌더, 변화가 적으면 LLM이 스킵 지시. */
    @JsonProperty("skip_illustration_regen") Boolean skipIllustrationRegen,
    @JsonProperty("scene_illustration") SceneIllustrationSpec sceneIllustration
) {
    // ── 하위 호환 생성자 체인 ──
    public AiJsonOutput(String reasoning, List<Scene> scenes, int affectionChange,
                        String easterEggTrigger,
                        StatChanges statChanges, String innerThought,
                        Boolean topicConcluded, String eventStatus) {
        this(reasoning, scenes, affectionChange, easterEggTrigger,
            statChanges, innerThought, topicConcluded, eventStatus,
            null, null, null, null, null, null, null);
    }
    public AiJsonOutput(String reasoning, List<Scene> scenes, int affectionChange,
                        String easterEggTrigger,
                        StatChanges statChanges, String innerThought) {
        this(reasoning, scenes, affectionChange, easterEggTrigger,
            statChanges, innerThought, null, null, null, null, null, null, null, null, null);
    }
    public AiJsonOutput(String reasoning, List<Scene> scenes, int affectionChange,
                        String easterEggTrigger, StatChanges statChanges) {
        this(reasoning, scenes, affectionChange, easterEggTrigger,
            statChanges, null, null, null, null, null, null, null, null, null, null);
    }
    public AiJsonOutput(String reasoning, List<Scene> scenes, int affectionChange,
                        String easterEggTrigger) {
        this(reasoning, scenes, affectionChange, easterEggTrigger,
            null, null, null, null, null, null, null, null, null, null, null);
    }
    public AiJsonOutput(String reasoning, List<Scene> scenes, int affectionChange) {
        this(reasoning, scenes, affectionChange, null,
            null, null, null, null, null, null, null, null, null, null, null);
    }

    public boolean isTopicConcluded() { return Boolean.TRUE.equals(topicConcluded); }
    public boolean isEventOngoing()   { return "ONGOING".equalsIgnoreCase(eventStatus); }
    public boolean isEventResolved()  { return "RESOLVED".equalsIgnoreCase(eventStatus); }

    /** [Phase 5.5-Illust] LLM이 극적 순간에 일러스트 생성을 제안했는지 */
    public boolean shouldGenerateIllustration() { return Boolean.TRUE.equals(generateIllustration); }

    /** [Phase 5.5-Illust] 새로운 장소 전환이 발생했는지 */
    public boolean hasNewLocation() {
        return newLocationName != null && !newLocationName.isBlank()
            && locationDescription != null && !locationDescription.isBlank();
    }

    /** [Phase 6-Illust] 캐시 매칭용 canonical key 사용 가능 여부. null이면 폴백으로 newLocationName 직해싱. */
    public boolean hasCanonicalKey() {
        return locationCanonicalKey != null && !locationCanonicalKey.isBlank();
    }

    /** [Phase 6-Illust] 캐릭터 일러스트 자세/액션 hint 사용 가능 여부. */
    public boolean hasIllustrationSceneHint() {
        return illustrationSceneHint != null && !illustrationSceneHint.isBlank();
    }

    /**
     * [Phase 5.5-NPC] speaker 필드가 있는 Scene
     */
    @com.fasterxml.jackson.annotation.JsonIgnoreProperties(value = "tts_input")
    public record Scene(
        String speaker,
        String narration, String dialogue, String emotion,
        String location, String time, String outfit,
        @JsonProperty("bgmMode") String bgmMode,
        @JsonProperty("expression_id") String expressionId
    ) {
        public Scene(String speaker, String narration, String dialogue, String emotion,
                     String location, String time, String outfit, String bgmMode) {
            this(speaker, narration, dialogue, emotion, location, time, outfit, bgmMode, null);
        }
        public Scene(String narration, String dialogue, String emotion,
                     String location, String time, String outfit, String bgmMode) {
            this(null, narration, dialogue, emotion, location, time, outfit, bgmMode);
        }
    }

    /**
     * [2026-07-30 A-1 재피벗] 매턴 씬 일러 구성 — 배경 + 행위 + 등장 인물(cast, 화면 내 총원≤2 규약).
     * 디오라마 검증 스키마의 개별 포팅(snake_case 명시 — 이 레코드는 클래스 전역 네이밍 전략이 없음).
     */
    public record SceneIllustrationSpec(
        @JsonProperty("location_description") String locationDescription,
        @JsonProperty("action_description") String actionDescription,
        List<SceneCast> cast,
        // [2026-12-10 docs/68] i2i 경로용 자연어 장면 묘사 — 씬 디렉터가 i2i 방에서만 채운다(그 외 null).
        @JsonProperty("scene_prose") String sceneProse
    ) {}

    /**
     * 씬 등장 인물 1명.
     * @param ref    히로인이면 캐릭터 이름과 일치, 유저면 "user"
     * @param kind   "heroine" | "user"
     * @param gender "female" | "male" — 인원 카운트·성별 앵커용. 미지정 시 히로인=여성, 유저=남성
     */
    public record SceneCast(
        String ref,
        String kind,
        String gender,
        String emotion,
        String pose
    ) {
        public boolean isUser() {
            return "user".equalsIgnoreCase(kind) || "user".equalsIgnoreCase(ref);
        }

        /** 성별 해석 — 미지정 폴백: 유저=남성, 히로인=여성. */
        public boolean isMale() {
            if (gender != null && !gender.isBlank()) {
                String g = gender.trim().toLowerCase();
                return g.startsWith("m") || g.contains("boy") || "남".equals(g) || g.startsWith("남자");
            }
            return isUser();
        }
    }

    public record StatChanges(
        Integer intimacy, Integer affection, Integer dependency,
        Integer playfulness, Integer trust,
        Integer lust, Integer corruption, Integer obsession
    ) {
        /**
         * [2026-07-31 난이도] 양수 델타 확률 반올림 배율 — 이중 게이트의 결정론 층.
         * NORMAL/null이면 자기 자신 반환(무비용). 음수·null 델타는 그대로 통과.
         */
        public StatChanges scaledGains(com.spring.aichat.domain.enums.CharacterDifficulty d) {
            if (d == null || d.gainMultiplier() == 1.0) return this;
            return new StatChanges(
                d.scaleGain(intimacy), d.scaleGain(affection), d.scaleGain(dependency),
                d.scaleGain(playfulness), d.scaleGain(trust),
                d.scaleGain(lust), d.scaleGain(corruption), d.scaleGain(obsession));
        }

        public int safeIntimacy()    { return intimacy != null ? intimacy : 0; }
        public int safeAffection()   { return affection != null ? affection : 0; }
        public int safeDependency()  { return dependency != null ? dependency : 0; }
        public int safePlayfulness() { return playfulness != null ? playfulness : 0; }
        public int safeTrust()       { return trust != null ? trust : 0; }
        public int safeLust()        { return lust != null ? lust : 0; }
        public int safeCorruption()  { return corruption != null ? corruption : 0; }
        public int safeObsession()   { return obsession != null ? obsession : 0; }
    }
}
