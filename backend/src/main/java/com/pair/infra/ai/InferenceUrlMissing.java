package com.pair.infra.ai;

import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.core.type.AnnotatedTypeMetadata;
import org.springframework.lang.NonNull;

/** Keep the in-process fake only for local setups without an inference endpoint (no URL and no registration). */
public final class InferenceUrlMissing implements Condition {
    @Override
    public boolean matches(@NonNull ConditionContext context, @NonNull AnnotatedTypeMetadata metadata) {
        return !InferenceUrlConfigured.realInference(context);
    }
}
