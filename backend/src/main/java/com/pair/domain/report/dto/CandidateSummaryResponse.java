package com.pair.domain.report.dto;

import java.util.List;

/** 실전 응시자 본인에게 기업이 켜 준 요약: 역량별 강점 한 줄. 점수, 순위, 감점은 넣지 않는다 */
public record CandidateSummaryResponse(List<Entry> summary) {

    public record Entry(String competency, String strength) {}
}
