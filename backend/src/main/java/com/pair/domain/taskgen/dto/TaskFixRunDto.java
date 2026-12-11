package com.pair.domain.taskgen.dto;

/** 과제 수정 에이전트 한 번의 결과와, 고친 뒤의 과제 사본(생성 중 수정이 글을 되돌려 쓸 때 쓴다) */
public record TaskFixRunDto(TaskFixResultDto result, TaskFixTaskDto task) {}
