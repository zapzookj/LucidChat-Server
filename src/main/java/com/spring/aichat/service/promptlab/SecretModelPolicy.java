package com.spring.aichat.service.promptlab;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * [프롬프트 실험실 1단계 수리 · 통합 리뷰 중-4] 시크릿 칸 OpenRouter 모델 <b>허용 목록</b>(접두어, 대소문자 무시).
 *
 * <p>거부 목록({@code anthropic/})은 {@code openrouter/auto} 같은 메타 라우터로 우회된다 — 요청마다 공급자 모델을 고르는 라우터는
 * Claude 계열을 고를 수 있다. 그래서 시크릿 칸은 "허용한 접두어로 시작하는 모델만"으로 뒤집는다.
 * 설정: {@code prompt-lab.secret-allowed-model-prefixes: ${PROMPT_LAB_SECRET_MODEL_PREFIXES:google/}}(쉼표 구분).
 *
 * <p>코드 기본 단계(설정이 바꾸지 않은 단계)는 판정 대상이 아니다 — 운영 .env가 정한 값이라 허용 목록과 무관하게 믿는다.
 * 검증기({@link PromptLabValidator})와 런타임({@link ChatModelChain})이 같은 판정을 쓴다.
 */
public record SecretModelPolicy(List<String> prefixes) {

    public static final String DEFAULT_PREFIXES = "google/";
    public static final SecretModelPolicy DEFAULT = parse(DEFAULT_PREFIXES);

    public SecretModelPolicy {
        prefixes = List.copyOf(prefixes);
    }

    /** 쉼표 구분 접두어. 빈 값이면 허용 0개(시크릿 칸 모델은 코드 기본값만). */
    public static SecretModelPolicy parse(String csv) {
        List<String> l = new ArrayList<>();
        if (csv != null) {
            for (String p : csv.split(",")) {
                String s = p.trim().toLowerCase(Locale.ROOT);
                if (!s.isEmpty() && !l.contains(s)) l.add(s);
            }
        }
        return new SecretModelPolicy(l);
    }

    /** 모델 id가 허용 접두어로 시작하는지. null·빈 값은 불허. */
    public boolean allows(String model) {
        if (model == null || model.isBlank()) return false;
        String m = model.trim().toLowerCase(Locale.ROOT);
        for (String p : prefixes) if (m.startsWith(p)) return true;
        return false;
    }

    @Override
    public String toString() {
        return prefixes.toString();
    }
}
