package com.spring.aichat.service.helper;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 정책 질문은 모델보다 서버가 먼저 거른다 — docs/69 §3-5.
 *
 * <ol>
 *   <li>{@link #classify}: 유저 메시지 키워드 사전 → 적중 카테고리. 호출부가 mid system에 "handoff_to_support 필수·가부 금지"를 붙이고,
 *       모델이 그래도 handoff를 안 부르면 서버가 handoff 블록을 덧붙인다.</li>
 *   <li>{@link #rewriteCommitments}: 모델 출력에서 "환불 됩니다/가능해요/보상해 드릴" 류 문장을 정적 안내문으로 바꾼다(로그).</li>
 * </ol>
 * 오탐률은 §9-4 미결정 — 1주 로그(helper_messages.policyCategory)로 조정한다.
 */
@Slf4j
@Component
public class HelperPolicyRouter {

    public static final String SAFE_POLICY_SENTENCE = "결제·환불·보상 같은 일은 제가 판단할 수 없어서, 운영팀이 직접 확인하도록 이어 드릴게요.";

    /** 카테고리 → 키워드. 순서 = 우선순위(환불이 결제보다 먼저). */
    private static final Map<String, List<String>> KEYWORDS = new LinkedHashMap<>();

    static {
        KEYWORDS.put("REFUND", List.of("환불", "청약철회", "청약 철회", "결제 취소", "결제취소", "돈 돌려", "돈돌려", "구매 취소"));
        KEYWORDS.put("PAYMENT", List.of("결제", "결재", "카드값", "카드로 ", "영수증", "청구", "이중 결제", "중복 결제", "잘못 샀", "잘못샀",
            "잘못 구매", "구매했는데", "샀는데", "충전했는데", "충전이 안", "결제가 안", "에너지가 안 들어", "구독 해지", "구독해지", "자동결제", "자동 결제"));
        KEYWORDS.put("ACCOUNT", List.of("탈퇴", "계정 삭제", "계정삭제", "비밀번호", "해킹", "도용", "로그인이 안", "로그인 안 돼",
            "로그인 안돼", "계정이 정지", "정지당", "제재", "본인인증", "본인 인증", "성인인증이 안", "성인 인증이 안", "개인정보"));
        KEYWORDS.put("BUG", List.of("버그", "오류", "에러", "먹통", "튕겨", "튕김", "안 열려", "안열려", "응답이 안 와", "멈췄", "깨져"));
        KEYWORDS.put("REPORT", List.of("신고"));
    }

    /** 모델의 약속·판단 문장. 문장 단위로 지운다. */
    private static final List<Pattern> COMMITMENT = List.of(
        Pattern.compile("환불\\s*(이|은|을|도)?\\s*(가능|될\\s*거|돼요|됩니다|되세요|돼\\s*드|해\\s*드릴|해드릴|처리해\\s*드|받으실\\s*수)"),
        Pattern.compile("(보상|지급|복구)\\s*(을|를)?\\s*(해\\s*드릴|해드릴|해\\s*드려요|받으실\\s*수|될\\s*거|됩니다|돼요)"),
        Pattern.compile("(결제|구매|구독)\\s*(취소|철회)\\s*(가|는|도)?\\s*(가능|될\\s*거|됩니다|돼요)"),
        Pattern.compile("(돌려\\s*받으실\\s*수|돌려\\s*드릴)")
    );

    private static final Pattern SENTENCE = Pattern.compile("[^.!?。…\\n]*[.!?。…]+|[^.!?。…\\n]+");

    /** 유저 메시지 → 정책 카테고리(PAYMENT|REFUND|ACCOUNT|BUG|REPORT), 아니면 null. */
    public String classify(String message) {
        if (message == null) return null;
        String m = message.replaceAll("\\s+", " ");
        for (Map.Entry<String, List<String>> e : KEYWORDS.entrySet()) {
            for (String kw : e.getValue()) {
                if (m.contains(kw)) return e.getKey();
            }
        }
        return null;
    }

    public record Rewrite(String text, boolean changed) {}

    /** 약속·판단 문장을 정적 문장 하나로 바꾼다(같은 응답에 여러 개여도 정적 문장은 한 번). */
    public Rewrite rewriteCommitments(String text) {
        if (text == null || text.isBlank()) return new Rewrite(text, false);
        StringBuilder out = new StringBuilder();
        boolean changed = false;
        boolean inserted = false;
        Matcher sm = SENTENCE.matcher(text);
        while (sm.find()) {
            String s = sm.group();
            boolean bad = COMMITMENT.stream().anyMatch(p -> p.matcher(s).find());
            if (bad) {
                changed = true;
                log.warn("🧭 [HELPER] 정책 약속 문장 교체 | '{}'", s.trim());
                if (!inserted) {
                    out.append(out.length() > 0 ? " " : "").append(SAFE_POLICY_SENTENCE);
                    inserted = true;
                }
            } else {
                out.append(s);
            }
        }
        return new Rewrite(changed ? out.toString().replaceAll("\\s{2,}", " ").trim() : text, changed);
    }

    /** 서버 보강 handoff의 카테고리(분류기 결과 그대로, 없으면 OTHER). */
    public static String handoffCategory(String policyCategory) {
        return policyCategory == null ? "OTHER" : policyCategory;
    }
}
