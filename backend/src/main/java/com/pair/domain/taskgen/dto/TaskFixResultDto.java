package com.pair.domain.taskgen.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;

/**
 * 건식 실행 결과: 판정, 이유, 바뀐 곳(문서별 diff), 지적별 처리, 고치기 전과 뒤의 검사 결과, 비용.
 * 원본 과제는 건드리지 않는다. 판정은 "고쳐서 공개 후보"나 "공개 안 함" 둘뿐이다. agent 는 에이전트 방식으로 돌렸을 때만 채운다
 */
public record TaskFixResultDto(String verdict, List<String> reasons, List<Change> changes, List<FindingResult> findings,
        List<GenCheckResultDto> checksBefore, List<GenCheckResultDto> checksAfter, int rewrites, double costUsd, boolean stoppedByBudget,
        @JsonInclude(JsonInclude.Include.NON_NULL) Agent agent) {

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

    /** 에이전트 실행 정보. agentCostUsd 는 에이전트 모델 호출 비용(다시 쓰기 비용은 costUsd 에서 이 값을 뺀 것), claimedVerdict 는 안전망 전 에이전트의 판정 */
    public record Agent(Long runId, int steps, int toolCalls, long inputTokens, long outputTokens, double agentCostUsd, String claimedVerdict,
            boolean decided, String undecidedReason) {}

    public TaskFixResultDto(String verdict, List<String> reasons, List<Change> changes, List<FindingResult> findings,
            List<GenCheckResultDto> checksBefore, List<GenCheckResultDto> checksAfter, int rewrites, double costUsd, boolean stoppedByBudget) {
        this(verdict, reasons, changes, findings, checksBefore, checksAfter, rewrites, costUsd, stoppedByBudget, null);
    }

    public boolean publishable() {
        return PUBLISH.equals(verdict);
    }
}
