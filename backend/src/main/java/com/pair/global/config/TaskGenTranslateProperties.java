package com.pair.global.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 같은 개발 과제를 Java·Python·C++ 세 언어로 내는 번역 단계 설정 (pair.taskgen.translate.*, 설계 pAIr-docs 설계/같은_과제_여러_언어.md).
 * model: 번역 모델(claude-* 는 Anthropic, gpt-* 는 OpenAI), effort: 추론 강도, maxTokens: 출력 토큰 한도(생각 토큰 포함),
 * maxRetries: 언어마다 다시 번역하는 최대 횟수(기본 2, 첫 번역은 따로), defaultEnabled: 생성 폼에 세 언어 출제가 없을 때의 기본값(기본 false).
 * Python·C++ 실행은 pair.run.mode 가 docker 나 remote 일 때만 되므로, local 이면 켜 두어도 번역을 건너뛴다.
 */
@ConfigurationProperties(prefix = "pair.taskgen.translate")
public record TaskGenTranslateProperties(String model, String effort, Integer maxTokens, Integer maxRetries, Boolean defaultEnabled) {

    @org.springframework.boot.context.properties.bind.ConstructorBinding
    public TaskGenTranslateProperties {
        if (model == null || model.isBlank()) model = "claude-sonnet-5-5";
        if (effort == null || effort.isBlank()) effort = "medium";
        if (maxTokens == null || maxTokens < 1000) maxTokens = 48000;
        if (maxRetries == null || maxRetries < 0) maxRetries = 2;
        if (defaultEnabled == null) defaultEnabled = false;
    }
}
