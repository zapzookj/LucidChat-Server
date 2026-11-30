package com.spring.aichat.service.promptlab;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * [프롬프트 실험실 1b · 리뷰 상-1] 서비스 → 모델 체인 배선 가드(소스 수준).
 * 체인에는 턴 시작 스냅샷이 아니라 <b>조립이 실제로 적용한 스냅샷</b>({@code assembled.applied()})을 넘겨야 한다 —
 * 극장 방(FREE 라이브 설정 미적용)과 실험실 조립 실패로 코드 경로가 된 턴이 칸 설정까지 코드 기본값을 쓰도록.
 * 서비스 단위 테스트는 의존성이 수십 개라, 호출 형태만 소스에서 고정한다.
 */
class ModelChainWiringTest {

    private static void assertWiring(String file, String mode) throws Exception {
        String src = Files.readString(Path.of("src/main/java/com/spring/aichat/service/" + file), StandardCharsets.UTF_8);
        Matcher m = Pattern.compile("modelChain\\.run\\(\\s*com\\.spring\\.aichat\\.service\\.promptlab\\.PromptLabCatalog\\."
            + mode + ",\\s*(\\S+?),").matcher(src);
        assertThat(m.find()).as(file + " modelChain.run(" + mode + ", …)").isTrue();
        assertThat(m.group(1)).as(file + " 스냅샷 인자").isEqualTo("assembled.applied()");
        assertThat(m.find()).as(file + " 호출은 한 곳").isFalse();
        assertThat(src).doesNotContain("claudeStreamClient.tryStream(").doesNotContain("llmCircuitBreaker.");
    }

    @Test
    void servicesPassAppliedSnapshotToChain() throws Exception {
        assertWiring("stream/ChatStreamService.java", "FREE");
        assertWiring("story/ChatStreamServiceV2.java", "STORY");
    }
}
