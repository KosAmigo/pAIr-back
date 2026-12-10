package com.pair.domain.scoring.dto;

import java.util.List;

/** 갈린 항목의 판정 한 표. shown 은 근거와 함께 "보임"(큰 감점 체크는 "해당함")이라고 한 표, weight 는 가중 투표에서 이 표의 무게 */
public record SplitVoteDto(String judge, String model, boolean shown, double weight, List<String> evidence, String reason) {}
