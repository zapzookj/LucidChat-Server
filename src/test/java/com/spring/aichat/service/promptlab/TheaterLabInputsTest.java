package com.spring.aichat.service.promptlab;

import com.spring.aichat.domain.chat.ChatRoom;
import com.spring.aichat.domain.enums.ChatMode;
import com.spring.aichat.domain.theater.TheaterState;
import com.spring.aichat.exception.BusinessException;
import com.spring.aichat.service.prompt.fragment.PromptFragment;
import org.junit.jupiter.api.Test;

import java.util.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * [프롬프트 실험실 3단계 · 결정 6] 내장 표본 — 결정적, 저장 0, 조건 축 커버(히로인 1·2·3 / 첫 배치·최근 씬·요약 / 분기 주입·없음 /
 * 감독 명령 유무 / Act 1·4), 빈 설정 렌더 = 동결 오라클. 실제 방 경로는 극장 방·상태 검사 후 생성기 수집기로 간다.
 */
class TheaterLabInputsTest {

    final TheaterLabFixture fx = new TheaterLabFixture();

    @Test
    void samples_areDeterministic_coverAxes_andMatchOracleWhenEmpty() {
        assertThat(TheaterLabInputs.samples()).hasSize(5);
        Set<Integer> heroineCounts = new TreeSet<>(), acts = new TreeSet<>();
        Set<Boolean> recent = new HashSet<>(), branch = new HashSet<>(), command = new HashSet<>(), summary = new HashSet<>();
        for (TheaterLabInputs.SampleInfo s : TheaterLabInputs.samples()) {
            TheaterLabInputs.Input a = fx.inputs.sample(s.id()), b = fx.inputs.sample(s.id());
            assertThat(a.synthetic()).isTrue();
            assertThat(a.key()).isEqualTo("sample:" + s.id());
            TheaterLabPrompt.Messages ma = TheaterLabPrompt.compose(fx.inputs.apply(a, PromptLabConfig.empty()));
            TheaterLabPrompt.Messages mb = TheaterLabPrompt.compose(fx.inputs.apply(b, PromptLabConfig.empty()));
            assertThat(ma).as("결정적 " + s.id()).isEqualTo(mb);
            assertThat(ma).as("빈 설정 = 오라클 " + s.id()).isEqualTo(fx.inputs.oracle(a));
            assertThat(ma).as("빈 설정 = 코드 경로 " + s.id()).isEqualTo(fx.inputs.code(a));
            assertThat(ma.user()).isEqualTo("Generate the next batch now.");
            assertThat(ma.system()).contains("# 📤 Output Format").contains("# Role Definition — Theater Mode");
            var ctx = a.lab().ctx();
            heroineCounts.add(ctx.allAffections().size());
            acts.add(ctx.state().getCurrentAct().getNumber());
            recent.add(a.lab().recentScenes() != null);
            branch.add(ctx.injectedBranchLevel() != null);
            command.add(ctx.activeDirectorCommand() != null);
            summary.add(ctx.rollingSummary() != null);
            assertThat(ma.system().contains("# 📚 Recent Scenes")).isEqualTo(a.lab().recentScenes() != null);
            assertThat(ctx.effectiveSecretMode()).isFalse();
            assertThat(fx.inputs.codeModel(a, false)).isEqualTo(TheaterLabFixture.FLASH);   // 캐릭터 모델 우선
        }
        assertThat(heroineCounts).containsExactly(1, 2, 3);
        assertThat(acts).contains(1, 4);
        assertThat(recent).containsExactlyInAnyOrder(true, false);
        assertThat(branch).containsExactlyInAnyOrder(true, false);
        assertThat(command).containsExactlyInAnyOrder(true, false);
        assertThat(summary).containsExactlyInAnyOrder(true, false);
        // 저장 0 — 리포지토리·엔티티 매니저는 조회만
        verify(fx.characters, atLeastOnce()).findByWorldIdAndTheaterAvailableTrueAndHiddenFalse(any());
        verifyNoMoreInteractions(fx.characters);
        verifyNoInteractions(fx.states, fx.rooms);
        verify(fx.em, never()).persist(any());
        verify(fx.em, never()).merge(any());
    }

    @Test
    void act4Sample_isLastChapter_withConfirmedMain_andClimax() {
        TheaterLabInputs.Input in = fx.inputs.sample("s_act4_3h_climax_cmd");
        TheaterState st = in.lab().state();
        assertThat(st.getCurrentAct().getNumber()).isEqualTo(4);
        assertThat(st.getCurrentChapter()).isEqualTo(4);
        assertThat(st.getScenesInCurrentChapter()).isEqualTo(26);
        assertThat(st.getTotalSceneCount()).isEqualTo(700);
        assertThat(in.lab().isLastChapter()).isTrue();
        assertThat(in.lab().ctx().injectedBranchLevel()).isEqualTo("CLIMAX");
        assertThat(in.lab().ctx().allAffections().get(0).isConfirmedMain()).isTrue();
        TheaterLabPrompt.Messages m = TheaterLabPrompt.compose(fx.inputs.apply(in, PromptLabConfig.empty()));
        assertThat(m.system()).contains("[CONFIRMED MAIN]").contains("갑자기 소나기가 쏟아진다");
        assertThat(fx.inputs.masker(in).apply("레오")).isEqualTo("레오");   // 가상 데이터는 가리지 않는다
    }

    @Test
    void unknownSample_andMissingSeeds_are400() {
        assertThrows(BusinessException.class, () -> fx.inputs.sample("nope"));
        when(fx.characters.findByWorldIdAndTheaterAvailableTrueAndHiddenFalse(any())).thenReturn(List.of());
        assertThrows(BusinessException.class, () -> fx.inputs.sample("s_act1_first_1h"));
    }

    @Test
    void gateInputs_useSyntheticWhenNoTheaterRooms_realRoomsOtherwise() {
        TheaterLabInputs.Collected c = fx.inputs.gateInputs(TheaterLabInputs.SAMPLE_ROOMS);
        assertThat(c.synthetic()).isTrue();
        assertThat(c.inputs()).hasSize(5);
        assertThat(fx.inputs.liveTestInput(c).sampleId()).isEqualTo(TheaterLabInputs.RICH_SAMPLE);

        // 실제 극장 방이 있으면 그 방(생성기 수집기 — 1회용 값 peek)만
        ChatRoom room = mock(ChatRoom.class);
        when(room.getChatMode()).thenReturn(ChatMode.THEATER);
        TheaterState state = mock(TheaterState.class);
        when(fx.roomQuery.getResultList()).thenReturn(List.of(42L));
        when(fx.rooms.findById(42L)).thenReturn(Optional.of(room));
        when(fx.states.findByRoom_Id(42L)).thenReturn(Optional.of(state));
        var lab = fx.inputs.sample("s_act2_2h_major_choice").lab();
        when(fx.generatorBean.collectLabInput(room, state, null)).thenReturn(lab);
        TheaterLabInputs.Collected real = fx.inputs.gateInputs(TheaterLabInputs.SAMPLE_ROOMS);
        assertThat(real.synthetic()).isFalse();
        assertThat(real.inputs()).extracting(TheaterLabInputs.Input::roomId).containsExactly(42L);
        assertThat(fx.inputs.liveTestInput(real).roomId()).isEqualTo(42L);
    }

    @Test
    void realRoom_rejectsNonTheaterAndStateless() {
        ChatRoom sandbox = mock(ChatRoom.class);
        when(sandbox.getChatMode()).thenReturn(ChatMode.SANDBOX);
        when(fx.rooms.findById(1L)).thenReturn(Optional.of(sandbox));
        assertThat(assertThrows(BusinessException.class, () -> fx.inputs.room(1L, null)).getMessage()).contains("극장 방이 아니다");
        ChatRoom theater = mock(ChatRoom.class);
        when(theater.getChatMode()).thenReturn(ChatMode.THEATER);
        when(fx.rooms.findById(2L)).thenReturn(Optional.of(theater));
        when(fx.states.findByRoom_Id(2L)).thenReturn(Optional.empty());
        assertThat(assertThrows(BusinessException.class, () -> fx.inputs.room(2L, null)).getMessage()).contains("극장 상태가 없는");
        assertThrows(BusinessException.class, () -> fx.inputs.room(3L, null));   // 없는 방 404
    }

    @Test
    void defaultsMatchCatalogOrder() {
        TheaterLabInputs.Input in = fx.inputs.sample("s_act1_mid_3h_minor_cmd");
        List<String> ids = fx.inputs.defaults(in).stream().map(PromptFragment::id).toList();
        assertThat(ids).isEqualTo(PromptLabCatalog.mode("THEATER_BATCH").blocks().stream().map(PromptLabCatalog.BlockDef::id).toList());
    }
}
