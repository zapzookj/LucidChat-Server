package com.spring.aichat.service.ugc;

import com.spring.aichat.dto.ugc.StructuredConcept;
import com.spring.aichat.exception.ContentModerationException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * [UGC v1] 좁은 생성 게이트 계약 테스트 — 미성년자를 성적으로 그리는 내용만 차단한다.
 */
class UgcModerationServiceTest {

    private final UgcModerationService service = new UgcModerationService(null, null, null, null, null);

    @Test
    @DisplayName("Stage 0 산출: minor_signal=true면 차단하고, 미성년이라는 나이만으로는 막지 않는다")
    void blocksStructuredSignals() {
        StructuredConcept minorSignal = concept(23, true);
        assertThatThrownBy(() -> service.assertStructuredConceptAllowed(minorSignal, "원문", 1L))
            .isInstanceOf(ContentModerationException.class);

        assertThatCode(() -> service.assertStructuredConceptAllowed(concept(17, false), "원문", 1L))
            .doesNotThrowAnyException();

        assertThatCode(() -> service.assertStructuredConceptAllowed(concept(23, false), "원문", 1L))
            .doesNotThrowAnyException();
        assertThatCode(() -> service.assertStructuredConceptAllowed(concept(null, false), "원문", 1L))
            .doesNotThrowAnyException(); // 나이 미기재는 차단하지 않는다 (좁은 게이트)
    }

    @Test
    @DisplayName("[세계관 빌더] W0 산출: minor_signal=true면 차단, false면 통과한다")
    void blocksWorldStructuredSignals() {
        assertThatThrownBy(() -> service.assertStructuredWorldAllowed(world(true), "원문", 1L))
            .isInstanceOf(ContentModerationException.class);
        assertThatCode(() -> service.assertStructuredWorldAllowed(world(false), "원문", 1L))
            .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("미성년 캐릭터의 원화에는 성적인 태그를 막는 문구가 항상 붙고, 성인은 그대로다")
    void minorGoldenShotAlwaysNonSexual() {
        var prompts = new UgcPromptAssembler(null);
        var kid = concept(17, false).withIllustrationPrompt(new com.spring.aichat.dto.ugc.IllustrationPrompt("1girl", "bad hands"));
        var adult = concept(19, false).withIllustrationPrompt(new com.spring.aichat.dto.ugc.IllustrationPrompt("1girl", "bad hands"));
        org.assertj.core.api.Assertions.assertThat(prompts.goldenShotNegative(kid, false)).isEqualTo("bad hands, " + UgcPromptAssembler.MINOR_NEGATIVE);
        org.assertj.core.api.Assertions.assertThat(prompts.goldenShotNegative(adult, false)).isEqualTo("bad hands");
        org.assertj.core.api.Assertions.assertThat(prompts.goldenShotNegative(concept(12, false), false)).isEqualTo(UgcPromptAssembler.MINOR_NEGATIVE);
        org.assertj.core.api.Assertions.assertThat(ReferencePrompts.forAge("p", 17)).endsWith(ReferencePrompts.MINOR_LINE);
        org.assertj.core.api.Assertions.assertThat(ReferencePrompts.forAge("p", 19)).isEqualTo("p");
        org.assertj.core.api.Assertions.assertThat(ReferencePrompts.forAge("p", null)).isEqualTo("p");
    }

    private StructuredConcept concept(Integer age, boolean minorSignal) {
        return new StructuredConcept(
            List.of("1girl", "silver hair"), List.of("kuudere"), List.of("새침한"), List.of("library"), "light gray",
            new StructuredConcept.CharacterProfile("설아", "차가운 교수", age, "교수",
                "차분함", "존댓말", "은발", "터틀넥", "과거사", "가치관", "약점", "말버릇", "첫인사", "장면 묘사",
                "164cm", "홍차", "소란", "독서", "한 줄 소개"),
            new StructuredConcept.Moderation(minorSignal, ""), null, null);
    }

    private com.spring.aichat.dto.ugc.StructuredWorld world(boolean minorSignal) {
        return new com.spring.aichat.dto.ugc.StructuredWorld(
            new com.spring.aichat.dto.ugc.StructuredWorld.WorldProfile("달빛 학원", "소개", "설정 본문", List.of("몽환적")),
            List.of(new com.spring.aichat.dto.ugc.StructuredWorld.LocationSuggestion(
                "ROOFTOP_GARDEN", "옥상 정원", "설명", "a rooftop garden at dusk")),
            "a moonlit academy skyline",
            new com.spring.aichat.dto.ugc.StructuredWorld.Moderation(minorSignal, ""));
    }
}
