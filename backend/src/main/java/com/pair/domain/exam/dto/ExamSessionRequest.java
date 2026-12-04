package com.pair.domain.exam.dto;

import java.time.Instant;
import java.util.List;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/** companyId: 관리자만 넣는다. 기업 회원은 비워도 되고, 넣어도 로그인한 회사로 바뀐다 */
public record ExamSessionRequest(
        Long companyId,
        @NotBlank @Size(max = 100) String title,
        @NotNull Instant startsAt,
        @NotNull Instant endsAt,
        boolean proctoring,
        @NotEmpty @Size(max = 10) List<@NotBlank @Size(max = 64) String> taskIds,
        /* 서버 추론 감독 회차 여부. 비우면 바꾸지 않는다(새 회차는 꺼짐). 값을 바꾸는 것은 관리자만, 시작 전에만 된다 */
        Boolean serverVision,
        /* 채점 방식 BATCH(기본)/IMMEDIATE. 비우면 새 회차는 BATCH, 고칠 때는 바꾸지 않는다. 다른 값은 400 */
        String scoringMode,
        /* 빠른 구성에서 고른 중점(BALANCE/VERIFY/DECOMPOSE/JUDGE/DELIVER). 비우면 새 회차는 없음, 고칠 때는 바꾸지 않는다. 다른 값은 400 */
        String focus,
        /* 응시자 본인에게 강점 요약을 보여 줄지. 비우면 새 회차는 false(안 보임), 고칠 때는 바꾸지 않는다 */
        Boolean candidateSummaryVisible) {

    public ExamSessionRequest(Long companyId, String title, Instant startsAt, Instant endsAt, boolean proctoring, List<String> taskIds, Boolean serverVision) {
        this(companyId, title, startsAt, endsAt, proctoring, taskIds, serverVision, null, null, null);
    }

    public ExamSessionRequest(Long companyId, String title, Instant startsAt, Instant endsAt, boolean proctoring, List<String> taskIds) {
        this(companyId, title, startsAt, endsAt, proctoring, taskIds, null, null, null, null);
    }

    public ExamSessionRequest withCompany(Long company) {
        return new ExamSessionRequest(company, title, startsAt, endsAt, proctoring, taskIds, serverVision, scoringMode, focus,
                candidateSummaryVisible);
    }
}
