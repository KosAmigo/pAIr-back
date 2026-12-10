package com.pair.domain.taskgen.dto;

import java.util.List;

/**
 * 건식 실행 결과: 판정, 이유, 바뀐 곳(문서별 diff), 지적별 처리, 고치기 전과 뒤의 검사 결과, 비용.
 * 원본 과제는 건드리지 않는다. 판정은 "고쳐서 공개 후보"나 "공개 안 함" 둘뿐이다
 */
public record TaskFixResultDto(String verdict, List<String> reasons, List<Change> changes, List<FindingResult> findings,
        List<GenCheckResultDto> checksBefore, List<GenCheckResultDto> checksAfter, int rewrites, double costUsd, boolean stoppedByBudget) {

    public static final String PUBLISH = "고쳐서 공개 후보";
    public static final String HIDE = "공개 안 함";

    /** 지적 처리 상태 */
    public static final String FIXED = "FIXED";
    public static final String ALREADY_OK = "ALREADY_OK";
    public static final String UNFIXED = "UNFIXED";
    public static final String REFUSED = "REFUSED";
    /** 못 고치는 지적이 있어 손대지 않음 */
    public static final String SKIPPED = "SKIPPED";

    /** how: 고친 방법(지적 종류 이름들), diff: 없어진 줄은 "- ", 생긴 줄은 "+ " */
    public record Change(String path, String language, String how, String before, String after, List<String> diff) {}

    public record FindingResult(FixKindDto kind, String file, FixKindDto.Way way, String status, String note) {}

    public boolean publishable() {
        return PUBLISH.equals(verdict);
    }
}
