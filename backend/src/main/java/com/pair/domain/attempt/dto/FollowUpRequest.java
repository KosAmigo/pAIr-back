package com.pair.domain.attempt.dto;

import java.util.List;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/** 후속 질문은 응시마다 보통 3~5개다. 답 글자 수는 화면에 제한이 없어 요청 전체 한도(2MB) 안에서 넉넉하게 잡았다 */
public record FollowUpRequest(@Size(max = 20) List<@NotNull @Size(max = 20_000) String> answers) {}
