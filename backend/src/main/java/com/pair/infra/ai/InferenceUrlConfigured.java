package com.pair.infra.ai;

import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.core.type.AnnotatedTypeMetadata;
import org.springframework.lang.NonNull;

/**
 * 실제 추론 서버 클라이언트를 쓸지: 주소가 설정돼 있거나, 추론 서버가 주소를 등록하는 방식(inference-registration)일 때.
 * 등록 방식이면 처음에는 주소가 비어 있어도 실제 클라이언트를 쓴다(등록 전까지 준비 안 됨으로 보인다).
 */
public final class InferenceUrlConfigured implements Condition {
    @Override
    public boolean matches(@NonNull ConditionContext context, @NonNull AnnotatedTypeMetadata metadata) {
        return realInference(context);
    }

    static boolean realInference(ConditionContext context) {
        var env = context.getEnvironment();
        boolean hasUrl = !env.getProperty("pair.vision.inference-url", "").isBlank();
        boolean registration = env.getProperty("pair.vision.inference-registration", Boolean.class, false);
        return hasUrl || registration;
    }
}
