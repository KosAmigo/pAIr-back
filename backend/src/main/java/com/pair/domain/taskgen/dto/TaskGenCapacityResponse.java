package com.pair.domain.taskgen.dto;

/** 생성 작업 동시 실행 상태. max: 최대치, minFreeHeapRatio: 이 비율 미만이면 새 작업을 안 집음, running: 지금 도는 수, freeHeapRatio: 지금 힙 여유(0~1) */
public record TaskGenCapacityResponse(int max, double minFreeHeapRatio, long running, double freeHeapRatio) {}
