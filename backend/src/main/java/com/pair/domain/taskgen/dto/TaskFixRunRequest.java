package com.pair.domain.taskgen.dto;

import java.util.List;

/** 건식 실행 요청: 과제 사본, 지적 목록, 설정(비우면 기본값), mode(workflow 또는 agent, 비우면 workflow) */
public record TaskFixRunRequest(TaskFixTaskDto task, List<TaskFixFindingDto> findings, TaskFixOptionsDto options, String mode) {}
