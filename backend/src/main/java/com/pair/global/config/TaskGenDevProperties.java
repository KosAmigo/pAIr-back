package com.pair.global.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 개발(DEV) 과제 생성 설정 (pair.taskgen.dev.*).
 * outputMode: 출력 비교형(cases/*.in 을 Main 에 넣어 출력 비교)으로 만든다. 끄면(기본) 테스트형(JUnit 숨은 테스트)으로 만든다.
 * 규칙: pAIr-docs 설계/출력_비교형_개발_과제.md. 검사·번역이 출력 비교형을 다 지원하면 기본값을 켠다.
 */
@ConfigurationProperties(prefix = "pair.taskgen.dev")
public record TaskGenDevProperties(Boolean outputMode) {

    @org.springframework.boot.context.properties.bind.ConstructorBinding
    public TaskGenDevProperties {
        if (outputMode == null) outputMode = false;
    }
}
