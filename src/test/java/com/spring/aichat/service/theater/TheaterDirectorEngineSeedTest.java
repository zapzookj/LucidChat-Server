package com.spring.aichat.service.theater;

import com.spring.aichat.domain.character.Character;
import com.spring.aichat.domain.character.CharacterRepository;
import com.spring.aichat.domain.chat.ChatRoom;
import com.spring.aichat.domain.enums.ChatMode;
import com.spring.aichat.domain.enums.WorldId;
import com.spring.aichat.domain.theater.TheaterHeroineAffection;
import com.spring.aichat.domain.theater.TheaterHeroineAffectionRepository;
import com.spring.aichat.domain.theater.TheaterState;
import com.spring.aichat.domain.user.User;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

/**
 * [프롬프트 실험실 3단계 · 결정 6] 화자 결정 오버로드 — 호출자가 준 난수원만 쓴다(실제 진행용 난수원에 추가 추첨 없음),
 * 같은 시드면 같은 화자. 기존 3-인자 메서드는 그대로 내부 난수원을 쓴다.
 */
class TheaterDirectorEngineSeedTest {

    static final class ExplodingRandom extends Random {
        @Override protected int next(int bits) {
            throw new AssertionError("실제 진행용 난수원을 쓰면 안 된다");
        }
    }

    @Test
    void seededOverload_isDeterministic_andNeverTouchesEngineRandom() {
        TheaterHeroineAffectionRepository repo = mock(TheaterHeroineAffectionRepository.class);
        TheaterDirectorEngine engine = new TheaterDirectorEngine(repo, mock(CharacterRepository.class));
        ReflectionTestUtils.setField(engine, "random", new ExplodingRandom());
        User u = User.local("u", null, "n", null);
        List<Character> cs = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            Character c = new Character("H" + i, "h" + i, "", "m");
            ReflectionTestUtils.setField(c, "id", 10L + i);
            cs.add(c);
        }
        ChatRoom room = new ChatRoom(u, cs.get(0), ChatMode.THEATER);
        ReflectionTestUtils.setField(room, "id", 5L);
        List<TheaterHeroineAffection> affs = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            TheaterHeroineAffection a = TheaterHeroineAffection.create(room, cs.get(i));
            a.applyDelta(10 * i);
            affs.add(a);
        }
        when(repo.findByRoom_Id(5L)).thenReturn(affs);
        for (int act = 1; act <= 3; act++) {
            TheaterState st = TheaterState.create(room, WorldId.MODERN_KOREA, "a", null, null, null);
            for (int k = 1; k < act; k++) st.advanceToNextAct();
            for (long seed = 0; seed < 20; seed++) {
                Character a = engine.decideNextSpeakerHeroine(room, st, null, new Random(seed));
                Character b = engine.decideNextSpeakerHeroine(room, st, null, new Random(seed));
                assertThat(a).isSameAs(b);
            }
        }
    }
}
