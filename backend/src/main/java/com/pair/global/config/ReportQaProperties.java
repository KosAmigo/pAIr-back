package com.pair.global.config;

import java.util.Locale;
import java.util.Set;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;

/**
 * 리포트 근거 질문 에이전트 설정(pair.report-qa). 설계: pAIr-docs 설계/리포트_근거_질문_에이전트.md
 * mode: off(기본, 관리자 API가 막힘), on(켬). 모델은 claude-* 만 받는다: 비었거나 다른 회사 이름이면 Sonnet(OpenAI로 넘어가지 않는다).
 * effort 는 low, medium 만 받고 그 위 값은 low 로 낮춘다. 예산을 넘으면 답 없음으로 끝난다.
 */
@ConfigurationProperties(prefix = "pair.report-qa")
public record ReportQaProperties(String mode, String model, String effort, Integer maxOutputTokens, Integer maxSteps, Integer maxToolCalls,
        Long maxTokens, Integer maxSeconds, Integer maxConcurrent) {

    public static final String ON = "on";

    /** 생성자가 둘이라 설정 바인딩이 쓸 쪽(모든 값을 받는 쪽)을 표시한다 */
    @ConstructorBinding
    public ReportQaProperties {
    }

    /** maxConcurrent 없이 만드는 쪽(테스트)용 */
    public ReportQaProperties(String mode, String model, String effort, Integer maxOutputTokens, Integer maxSteps, Integer maxToolCalls,
            Long maxTokens, Integer maxSeconds) {
        this(mode, model, effort, maxOutputTokens, maxSteps, maxToolCalls, maxTokens, maxSeconds, null);
    }
    public static final String DEFAULT_MODEL = "claude-sonnet-5-5";
    private static final Set<String> EFFORTS = Set.of("low", "medium");

    public boolean enabled() {
        return mode != null && ON.equals(mode.strip().toLowerCase(Locale.ROOT));
    }

    public String modelOrDefault() {
        String m = model == null ? "" : model.strip();
        return m.toLowerCase(Locale.ROOT).startsWith("claude-") ? m : DEFAULT_MODEL;
    }

    public String effortOrLow() {
        String e = effort == null ? "" : effort.strip().toLowerCase(Locale.ROOT);
        return EFFORTS.contains(e) ? e : "low";
    }

    public int maxOutputTokensOr() {
        return positive(maxOutputTokens, 3000);
    }

    public int maxStepsOr() {
        return positive(maxSteps, 6);
    }

    public int maxToolCallsOr() {
        return positive(maxToolCalls, 10);
    }

    public long maxTokensOr() {
        return maxTokens == null || maxTokens <= 0 ? 60_000 : maxTokens;
    }

    public int maxSecondsOr() {
        return positive(maxSeconds, 60);
    }

    /** 한 서버에서 동시에 돌리는 질문 수. 넘으면 바로 429(요청 스레드가 질문마다 최대 maxSeconds 초 묶이므로) */
    public int maxConcurrentOr() {
        return positive(maxConcurrent, 10);
    }

    private static int positive(Integer v, int def) {
        return v == null || v <= 0 ? def : v;
    }
}
