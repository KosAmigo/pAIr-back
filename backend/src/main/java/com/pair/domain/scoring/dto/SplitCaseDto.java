package com.pair.domain.scoring.dto;

import java.util.List;

/**
 * 판정 표가 갈린 체크 하나. context 는 과제 글과 판정 기준(체크 하나), hint 는 그 체크의 판정 기준 글.
 * weightedRatio 는 기존 가중 투표에서 "보임"이라고 한 표의 무게 비율(0~1)
 */
public record SplitCaseDto(String attemptId, String code, String label, String hint, boolean penalty, int points, String context,
        List<SplitVoteDto> votes, double weightedRatio) {

    /** 기존 가중 투표의 이분 결론: 절반 이상이 보임이면 보임 */
    public boolean weightedShown() {
        return weightedRatio >= 0.5;
    }
}
