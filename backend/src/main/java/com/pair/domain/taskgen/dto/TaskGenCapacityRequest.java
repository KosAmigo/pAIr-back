package com.pair.domain.taskgen.dto;

/** PUT /api/admin/task-gen/capacity 요청: 동시에 도는 생성 작업 최대치(1~200) */
public record TaskGenCapacityRequest(Integer max) {}
