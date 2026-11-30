package com.spring.aichat.service.promptlab;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.spring.aichat.config.OpenAiProperties;
import com.spring.aichat.domain.character.Character;
import com.spring.aichat.domain.character.CharacterRepository;
import com.spring.aichat.domain.chat.ChatRoomRepository;
import com.spring.aichat.domain.enums.WorldId;
import com.spring.aichat.domain.theater.TheaterHeroineAffectionRepository;
import com.spring.aichat.domain.theater.TheaterStateRepository;
import com.spring.aichat.security.PromptInjectionGuard;
import com.spring.aichat.service.prompt.TheaterPromptAssembler;
import com.spring.aichat.service.prompt.legacy.LegacyTheaterPromptAssembler;
import com.spring.aichat.service.story.WorldView;
import com.spring.aichat.service.story.WorldViewService;
import com.spring.aichat.service.theater.TheaterBatchGenerator;
import com.spring.aichat.service.theater.TheaterDirectorEngine;
import com.spring.aichat.service.theater.TheaterModelResolver;
import jakarta.persistence.EntityManager;
import jakarta.persistence.TypedQuery;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.ArrayList;
import java.util.List;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * [프롬프트 실험실 3단계 테스트] 극장 배치 입력 수집기 픽스처 — DB·Redis·Mongo는 목, 조립기·오라클·디렉터 엔진·리졸버는 실물.
 * 공식 시드 히로인 3명(MEDIEVAL_FANTASY, 캐릭터 모델 = flash). 실제 극장 방은 기본 0개(내장 표본 경로).
 */
final class TheaterLabFixture {

    static final String FLASH = "google/gemini-3-flash-preview";

    final CharacterRepository characters = mock(CharacterRepository.class);
    final WorldViewService worlds = mock(WorldViewService.class);
    final TheaterStateRepository states = mock(TheaterStateRepository.class);
    final ChatRoomRepository rooms = mock(ChatRoomRepository.class);
    final EntityManager em = mock(EntityManager.class);
    @SuppressWarnings("unchecked")
    final TypedQuery<Long> roomQuery = mock(TypedQuery.class);
    @SuppressWarnings("unchecked")
    final ObjectProvider<TheaterBatchGenerator> generator = mock(ObjectProvider.class);
    final TheaterBatchGenerator generatorBean = mock(TheaterBatchGenerator.class);
    final List<Character> cast = new ArrayList<>();
    final PromptInjectionGuard guard = new PromptInjectionGuard();
    final ObjectMapper mapper = new ObjectMapper();
    final TheaterPromptAssembler assembler = new TheaterPromptAssembler(guard, mapper);
    final LegacyTheaterPromptAssembler legacy = new LegacyTheaterPromptAssembler(guard, mapper);
    final TheaterLabInputs inputs;

    TheaterLabFixture() {
        String[][] rows = {{"로제타", "rosetta"}, {"시에라 \"S\" %s", "sierra"}, {"에델 {{char}}", "edel"}};
        for (int i = 0; i < rows.length; i++) {
            Character c = new Character(rows[i][0], rows[i][1], "", FLASH);
            ReflectionTestUtils.setField(c, "id", 201L + i);
            ReflectionTestUtils.setField(c, "personality", "PERSONALITY " + i);
            ReflectionTestUtils.setField(c, "tone", "TONE " + i);
            cast.add(c);
        }
        when(characters.findByWorldIdAndTheaterAvailableTrueAndHiddenFalse(WorldId.MEDIEVAL_FANTASY)).thenReturn(new ArrayList<>(cast));
        WorldView w = mock(WorldView.class);
        when(w.displayName()).thenReturn("중세 판타지");
        when(w.tagline()).thenReturn("고딕 저택 🌙");
        when(w.description()).thenReturn("설명 %s {{char}}");
        when(w.moodKeywords()).thenReturn("고요함");
        when(w.isUgc()).thenReturn(false);
        when(worlds.resolve(any())).thenReturn(w);
        when(em.createQuery(anyString(), eq(Long.class))).thenReturn(roomQuery);
        when(roomQuery.setMaxResults(anyInt())).thenReturn(roomQuery);
        when(roomQuery.getResultList()).thenReturn(List.of());
        when(generator.getObject()).thenReturn(generatorBean);
        OpenAiProperties props = new OpenAiProperties("k", "http://x", FLASH, "google/pro", null, "r", "t");
        TheaterDirectorEngine director = new TheaterDirectorEngine(mock(TheaterHeroineAffectionRepository.class),
            mock(CharacterRepository.class));
        inputs = new TheaterLabInputs(states, rooms, characters, worlds, director, new TheaterModelResolver(props), generator,
            assembler, legacy, guard, em, mapper);
    }
}
