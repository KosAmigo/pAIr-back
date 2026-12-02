package com.pair.domain.taskgen.dto;

import com.pair.domain.taskgen.entity.GenStep;

/** 직군별 단계 계획의 한 줄(작업 응답 steps). group 은 BUILD, CHECK, SAVE */
public record StepPlanDto(String key, String name, String group) {

    public static StepPlanDto of(GenStep s) {
        return new StepPlanDto(s.name(), s.label(), s.group().name());
    }
}
