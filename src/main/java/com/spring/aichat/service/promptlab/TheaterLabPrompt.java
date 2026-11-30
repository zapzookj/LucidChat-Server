package com.spring.aichat.service.promptlab;

import com.spring.aichat.service.prompt.TheaterPromptAssembler;
import com.spring.aichat.service.prompt.fragment.PromptFragment;
import com.spring.aichat.service.prompt.fragment.PromptFragments;
import com.spring.aichat.service.theater.TheaterBatchGenerator;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * [프롬프트 실험실 3단계] 극장 배치 요청 메시지 조립 — 순수 함수.
 *
 * <p>조립기({@link TheaterPromptAssembler#fragments})는 S·D·O 세 부분만 낸다. 운영 코드 경로(TheaterBatchGenerator)는 그 밖에서
 * <pre>system = S + "\n\n" + D [+ "\n\n" + 최근 씬 기억] + "\n\n" + O,   user = "Generate the next batch now."</pre>
 * 로 잇는다. 실험실은 이 둘을 블록으로 편다: 최근 씬 기억 = {@code th.recent_scenes}(SLOT, 그룹 D의 끝, sep "\n\n" — 빈 본문이면
 * 그룹 이음에서 빠지므로 "있을 때만 \n\n + R"과 같다), user 트리거 = {@code th.trigger}(TEXT, 그룹 U). 그룹 사이 이음 "\n\n"은 원문 그대로다.
 * 그래서 빈 설정 렌더 = 코드 경로 바이트(테스트로 고정).
 */
public final class TheaterLabPrompt {

    private TheaterLabPrompt() {}

    /** 그룹 사이 이음(원문 TheaterBatchGenerator). */
    public static final String GROUP_JOIN = "\n\n";

    public record Messages(String system, String user) {}

    /** 생성기와 같은 판정 — 비었거나 공백뿐이면 최근 씬 기억 블록은 빈 본문(= 붙지 않음). */
    static String recentText(String recentScenes) {
        return recentScenes != null && !recentScenes.isBlank() ? recentScenes : "";
    }

    /** 조립기 조각 19개 + th.recent_scenes(th.output_format 앞) + th.trigger(끝) — 카탈로그 블록 순서. */
    public static List<PromptFragment> defaults(List<PromptFragment> assemblerFragments, String recentScenes) {
        List<PromptFragment> out = new ArrayList<>(assemblerFragments.size() + 2);
        boolean placed = false;
        for (PromptFragment f : assemblerFragments) {
            if (!placed && "th.output_format".equals(f.id())) {
                out.add(recentFragment(recentScenes));
                placed = true;
            }
            out.add(f);
        }
        if (!placed) out.add(recentFragment(recentScenes));   // 방어(카탈로그 대조가 순서 불일치로 막는다)
        out.add(new PromptFragment(PromptLabCatalog.TH_TRIGGER, PromptFragment.TEXT, PromptLabCatalog.GROUP_THEATER_USER, "",
            TheaterBatchGenerator.BATCH_TRIGGER));
        return out;
    }

    private static PromptFragment recentFragment(String recentScenes) {
        return new PromptFragment(PromptLabCatalog.TH_RECENT_SCENES, PromptFragment.SLOT, TheaterPromptAssembler.GROUP_DYNAMIC,
            "\n\n", recentText(recentScenes));
    }

    /** 적용된 조각 → system(S·D·O 그룹을 "\n\n"으로) + user(U 그룹). */
    public static Messages compose(List<PromptFragment> fragments) {
        String system = PromptFragments.join(fragments, TheaterPromptAssembler.GROUP_STATIC) + GROUP_JOIN
            + PromptFragments.join(fragments, TheaterPromptAssembler.GROUP_DYNAMIC) + GROUP_JOIN
            + PromptFragments.join(fragments, TheaterPromptAssembler.GROUP_OUTPUT);
        return new Messages(system, PromptFragments.join(fragments, PromptLabCatalog.GROUP_THEATER_USER));
    }

    /** 생성기 원문 이음(운영 코드 경로·오라클 대조용) — 실험실 블록을 거치지 않는다. */
    public static Messages codePath(String staticRules, String dynamicRules, String outputFormat, String recentScenes) {
        String d = dynamicRules;
        if (recentScenes != null && !recentScenes.isBlank()) d = d + "\n\n" + recentScenes;
        return new Messages(staticRules + "\n\n" + d + "\n\n" + outputFormat, TheaterBatchGenerator.BATCH_TRIGGER);
    }

    /** 설정을 적용한 조각(기본 조각 = 조립기 + 최근 씬 + 트리거). 설정 해석·적용 예외는 그대로 던진다. */
    public static List<PromptFragment> apply(TheaterPromptAssembler assembler, TheaterPromptAssembler.AssemblyContext ctx,
                                             String recentScenes, PromptLabConfig cfg) {
        List<PromptFragment> defaults = defaults(assembler.fragments(ctx), recentScenes);
        Map<String, String> vars = assembler.templateVariables(ctx);
        return PromptLabAssembler.apply(PromptLabCatalog.THEATER_BATCH, defaults, Set.of(),
            cfg == null ? PromptLabConfig.empty() : cfg, id -> vars);
    }

    public static Messages render(TheaterPromptAssembler assembler, TheaterPromptAssembler.AssemblyContext ctx,
                                  String recentScenes, PromptLabConfig cfg) {
        return compose(apply(assembler, ctx, recentScenes, cfg));
    }
}
