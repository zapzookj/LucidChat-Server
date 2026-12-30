package com.spring.aichat.service.prompt;

import com.spring.aichat.service.promptlab.PromptLabCatalog;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MinorRuleTest {

    @Test
    @DisplayName("미성년 문구는 세 모드에 항상 들어가고, 실험실이 끌 수 없다")
    void lockedEverywhere() {
        assertTrue(CharacterPromptAssembler.TEXT_TEMPLATES.get("v1.minor_rule").contains(MinorRule.TEXT));
        assertTrue(StoryDirectorPromptAssemblerV2.TEXT_TEMPLATES.get("v2.minor_rule").contains(MinorRule.TEXT));
        assertTrue(TheaterPromptAssembler.TEXT_TEMPLATES.get("th.role_rules").contains(MinorRule.TEXT));
        assertTrue(PromptLabCatalog.FREE_LOCKED.contains("v1.minor_rule"));
        assertTrue(PromptLabCatalog.STORY_LOCKED.contains("v2.minor_rule"));
        assertTrue(PromptLabCatalog.THEATER_LOCKED.contains("th.role_rules"));
    }

    @Test
    @DisplayName("문구는 성적인 것만 막는다 — 연애를 막는 말이 없다")
    void onlySexual() {
        assertFalse(MinorRule.TEXT.contains("연애") || MinorRule.TEXT.contains("연인"));
    }
}
