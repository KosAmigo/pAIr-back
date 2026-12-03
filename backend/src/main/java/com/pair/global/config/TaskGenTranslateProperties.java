package com.pair.global.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 같은 개발 과제를 Java·Python·C++ 세 언어로 내는 번역 단계 설정 (pair.taskgen.translate.*, 설계 pAIr-docs 설계/같은_과제_여러_언어.md).
 * model: 번역 모델(claude-* 는 Anthropic, gpt-* 는 OpenAI), effort: 추론 강도, maxTokens: 출력 토큰 한도(생각 토큰 포함),
 * maxRetries: 언어마다 다시 번역하는 최대 횟수(기본 2, 첫 번역은 따로).
 * 개발(DEV) 과제는 항상 Java·Python·C++ 세 언어로 만든다(켜고 끄는 값 없음). 한 언어라도 끝내 통과하지 못하면 그 생성 작업이 실패다.
 * requireDocker: Python·C++ 실행은 pair.run.mode 가 docker 나 remote 일 때만 되므로, true(기본)면 local 일 때 DEV 생성 시작을 거절한다. false 는 테스트용.
 * attemptUsd: 언어 하나를 처음 번역하는 비용 어림($). 번역 비용은 과제 비용 상한에 들어가고, 번역 호출 전마다 남은 예산을 본다.
 * 첫 언어의 첫 번역만 이 값으로 어림하고, 그 뒤는 바로 앞 번역의 실제 비용으로 어림한다. 넘으면 그 언어를 실패로 처리한다(세 언어 필수라 번역을 건너뛰지 않는다).
 */
@ConfigurationProperties(prefix = "pair.taskgen.translate")
public record TaskGenTranslateProperties(String model, String effort, Integer maxTokens, Integer maxRetries, Boolean requireDocker, Double attemptUsd) {

    /** 번역 1번의 비용 어림 기본값($). 출력 비교형은 클래스만 번역해 테스트형(실측 $0.25~0.39)보다 작다고 보고 낮게 잡았다(실측 전 값, 6단계 배치에서 확인) */
    public static final double DEFAULT_ATTEMPT_USD = 0.15;

    /** 번역 비용 어림을 기본값으로 만든다 */
    public TaskGenTranslateProperties(String model, String effort, Integer maxTokens, Integer maxRetries, Boolean requireDocker) {
        this(model, effort, maxTokens, maxRetries, requireDocker, null);
    }

    @org.springframework.boot.context.properties.bind.ConstructorBinding
    public TaskGenTranslateProperties {
        if (model == null || model.isBlank()) model = "claude-sonnet-5-5";
        if (effort == null || effort.isBlank()) effort = "medium";
        if (maxTokens == null || maxTokens < 1000) maxTokens = 48000;
        if (maxRetries == null || maxRetries < 0) maxRetries = 2;
        if (requireDocker == null) requireDocker = true;
        if (attemptUsd == null || attemptUsd <= 0) attemptUsd = DEFAULT_ATTEMPT_USD;
    }
}
