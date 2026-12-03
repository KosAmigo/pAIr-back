package com.pair.domain.exam.dto;

import java.time.Instant;
import java.util.List;
import com.pair.domain.exam.entity.ExamSession;

public record SessionSummaryResponse(Long id, Long companyId, String title, Instant startsAt, Instant endsAt, boolean proctoring,
        ExamSession.Phase phase, List<String> taskIds, long participants, long entered, long submitted,
        Instant canceledAt, long unreviewedEvents, Instant createdAt,
        /* 서버 추론 감독 회차 플래그 (백엔드 스위치가 꺼져 있으면 켜져 있어도 쓰지 않는다) */
        boolean serverVision,
        /* 회사 이름(화면에는 회사 번호 대신 이것을 보여 준다). 삭제한 회사도 이름은 남는다 */
        String companyName,
        ExamSession.ScoringMode scoringMode,
        /* 빠른 구성에서 고른 중점. 직접 골라 만든 회차는 null */
        ExamSession.Focus focus,
        /* 실전 응시자 본인에게 강점 요약을 보여 줄지 (기본 false) */
        boolean candidateSummaryVisible) {}
