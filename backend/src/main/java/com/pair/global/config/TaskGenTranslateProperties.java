package com.pair.global.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 같은 개발 과제를 Java·Python·C++ 세 언어로 내는 번역 단계 설정 (pair.taskgen.translate.*, 설계 pAIr-docs 설계/같은_과제_여러_언어.md).
 * model: 번역 모델(claude-* 는 Anthropic, gpt-* 는 OpenAI), effort: 추론 강도, maxTokens: 출력 토큰 한도(생각 토큰 포함),
 * maxRetries: 언어마다 다시 번역하는 최대 횟수(기본 2, 첫 번역은 따로).
 * 개발(DEV) 과제는 항상 Java·Python·C++ 세 언어로 만든다(켜고 끄는 값 없음). 한 언어라도 끝내 통과하지 못하면 그 생성 작업이 실패다.
 * requireDocker: Python·C++ 실행은 pair.run.mode 가 docker 나 remote 일 때만 되므로, true(기본)면 local 일 때 DEV 생성 시작을 거절한다. false 는 테스트용.
 */
@ConfigurationProperties(prefix = "pair.taskgen.translate")
public record TaskGenTranslateProperties(String model, String effort, Integer maxTokens, Integer maxRetries, Boolean requireDocker) {

    @org.springframework.boot.context.properties.bind.ConstructorBinding
    public TaskGenTranslateProperties {
        if (model == null || model.isBlank()) model = "claude-sonnet-5-5";
        if (effort == null || effort.isBlank()) effort = "medium";
        if (maxTokens == null || maxTokens < 1000) maxTokens = 48000;
        if (maxRetries == null || maxRetries < 0) maxRetries = 2;
        if (requireDocker == null) requireDocker = true;
    }
}
