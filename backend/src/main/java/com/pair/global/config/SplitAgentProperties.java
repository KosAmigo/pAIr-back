package com.pair.global.config;

import java.util.Locale;
import java.util.Set;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;

/**
 * 채점 판정 갈림 조사 에이전트 설정(pair.scoring.split-agent). 설계: pAIr-docs 설계/채점_판정_갈림_에이전트.md
 * mode: off(기본, 안 부름), shadow(갈린 항목마다 에이전트를 돌려 리포트에만 기록, 점수는 기존 가중 투표), agent(에이전트 결과를 점수에 씀).
 * 모델 후보는 Sonnet, terra, sol 이다(Haiku, luna 는 쓰지 않음). effort 는 medium 이하로만 받고 그 위 값은 medium 으로 낮춘다.
 * 예산(모델 호출, 도구, 토큰, 시간)을 넘으면 판정 없음으로 끝나고 점수는 가중 투표 결과를 쓴다.
 */
@ConfigurationProperties(prefix = "pair.scoring.split-agent")
public record SplitAgentProperties(String mode, String modeDev, String modeBiz, String model, String effort, Integer maxOutputTokens, Integer maxSteps,
        Integer maxToolCalls, Long maxTokens, Integer maxSeconds, Integer maxCasesPerAttempt, Boolean showVotes, String alwaysChecksDev, String alwaysChecksBiz) {

    public static final String OFF = "off";
    public static final String SHADOW = "shadow";
    public static final String AGENT = "agent";

    public static final String DEFAULT_MODEL = "claude-sonnet-5-5";
    private static final Set<String> EFFORTS = Set.of("low", "medium");
    private static final Set<String> BANNED_MODEL_PARTS = Set.of("haiku", "luna");

    /** 설정 바인딩은 이 생성자로 한다(생성자가 둘이라 지정이 필요하다) */
    @ConstructorBinding
    public SplitAgentProperties {
    }

    /** 직군별 스위치 없이 만든다(mode 하나가 두 직군에 모두 적용) */
    public SplitAgentProperties(String mode, String model, String effort, Integer maxOutputTokens, Integer maxSteps, Integer maxToolCalls,
            Long maxTokens, Integer maxSeconds, Integer maxCasesPerAttempt, Boolean showVotes) {
        this(mode, null, null, model, effort, maxOutputTokens, maxSteps, maxToolCalls, maxTokens, maxSeconds, maxCasesPerAttempt, showVotes, null, null);
    }

    /**
     * 갈림 여부와 관계없이 항상 에이전트로 판정할 심판 체크 코드(쉼표로 구분, 기본은 비어 있음). 갈림은 회차마다 따로 정해져 같은 응시를 다시 채점하면
     * 점수가 엇갈리므로(흔들림), 한 회차에서만 갈리는 일이 잦은 체크는 표가 일치해도 에이전트가 정하게 한다
     */
    public Set<String> alwaysChecks(boolean dev) {
        String own = dev ? alwaysChecksDev : alwaysChecksBiz;
        if (own == null || own.isBlank()) return Set.of();
        return java.util.Arrays.stream(own.split(",")).map(String::strip).filter(s -> !s.isEmpty()).collect(java.util.stream.Collectors.toUnmodifiableSet());
    }

    /** 이 직군의 방식. 직군별 값(mode-dev, mode-biz)이 있으면 그것, 없으면 mode. 비었거나 모르는 값은 off(개발과 비개발은 따로 평가하고 따로 켠다) */
    public String modeOrOff(boolean dev) {
        String own = dev ? modeDev : modeBiz;
        String m = (own == null || own.isBlank() ? mode : own);
        m = m == null ? "" : m.strip().toLowerCase(Locale.ROOT);
        return Set.of(SHADOW, AGENT).contains(m) ? m : OFF;
    }

    public boolean enabled(boolean dev) {
        return !OFF.equals(modeOrOff(dev));
    }

    /** 비었거나 Haiku, luna 이면 Sonnet */
    public String modelOrDefault() {
        String m = model == null ? "" : model.strip();
        String lower = m.toLowerCase(Locale.ROOT);
        return m.isEmpty() || BANNED_MODEL_PARTS.stream().anyMatch(lower::contains) ? DEFAULT_MODEL : m;
    }

    /** low, medium 만. 비었거나 그 위(high 등)면 medium */
    public String effortOrMedium() {
        String e = effort == null ? "" : effort.strip().toLowerCase(Locale.ROOT);
        return EFFORTS.contains(e) ? e : "medium";
    }

    public int maxOutputTokensOr() {
        return positive(maxOutputTokens, 6000);
    }

    public int maxStepsOr() {
        return positive(maxSteps, 10);
    }

    public int maxToolCallsOr() {
        return positive(maxToolCalls, 24);
    }

    public long maxTokensOr() {
        return maxTokens == null || maxTokens <= 0 ? 120_000 : maxTokens;
    }

    public int maxSecondsOr() {
        return positive(maxSeconds, 120);
    }

    /** 응시 하나에서 조사할 갈린 항목의 상한. 넘는 항목은 가중 투표 결과를 쓴다 */
    public int maxCasesPerAttemptOr() {
        return positive(maxCasesPerAttempt, 12);
    }

    /** 에이전트에게 4표(이유와 근거)를 단서로 보여 줄지. 기본은 숨김: 틀린 표에 끌리지 않고 기록만 보고 정하게 한다(단서를 주는 쪽은 따로 평가해 본 뒤에만 켠다) */
    public boolean showVotesOrFalse() {
        return Boolean.TRUE.equals(showVotes);
    }

    private static int positive(Integer v, int def) {
        return v == null || v <= 0 ? def : v;
    }
}
