package com.pair.domain.attempt.dto;

import jakarta.validation.constraints.Size;

/** 서비스가 앞뒤 공백을 지운 뒤 100자로 막는다. 여기는 공백이 섞인 입력을 잘못 거절하지 않도록 두 배로 둔 안전망이다 */
public record CheckpointLabelRequest(@Size(max = 200) String label) {}
