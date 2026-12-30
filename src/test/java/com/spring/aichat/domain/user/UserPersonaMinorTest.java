package com.spring.aichat.domain.user;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** 시크릿 자격만 가른다 — 페르소나 저장이나 일반 대화에는 쓰지 않는다. */
class UserPersonaMinorTest {

    private static UserPersona persona(Integer age, String text) { return UserPersona.createCard(1L, "이름", age, null, text); }

    @Test
    @DisplayName("나이 칸이 성인이어도 소개가 스스로 미성년이라고 밝히면 시크릿 자격이 없다")
    void textWins() {
        for (String t : List.of("17세 여고생이다.", "평범한 고등학생이다. 검을 든다", "나는 열일곱 살 소녀", "17살, 학생", "나는 중학생이다")) {
            assertFalse(persona(25, t).isAdultPersona(), t);
            assertTrue(persona(25, t).isMinorPersona(), t);
        }
    }

    @Test
    @DisplayName("미성년 낱말이 스치기만 한 어른은 걸리지 않는다")
    void adultsPass() {
        for (String t : List.of("재벌 3세.", "루이 14세", "고등학생인 딸을 둔 아버지", "17살인 동생을 찾는 용병", "열 살 소녀를 구한 기사",
            "중학생, 고등학생을 가르치는 과외 교사", "15살, 부모를 잃었다. 지금은 스물셋.", "고3 담임", "스물다섯 살이다", ""))
            assertTrue(persona(25, t).isAdultPersona(), t);
    }

    @Test
    @DisplayName("나이 미설정은 시크릿은 막히지만 미성년으로 단정하지 않는다")
    void unknownAge() {
        assertFalse(persona(null, null).isAdultPersona());
        assertFalse(persona(null, null).isMinorPersona());
        assertTrue(persona(15, null).isMinorPersona());
    }
}
