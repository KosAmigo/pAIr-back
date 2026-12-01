package com.pair.domain.scoring.repository;

import com.pair.domain.scoring.entity.JudgeCall;
import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;

public interface JudgeCallRepository extends JpaRepository<JudgeCall, Long> {
    List<JudgeCall> findByScoringId(Long scoringId);

    /** 모델별 토큰 합계 (회차 AI 비용). 실패·재채점 호출도 비용이 들었으므로 모두 센다 */
    @SuppressWarnings("unused") // 스프링 데이터가 구현하는 조회 결과 인터페이스
    interface ModelUsage {
        String getModel();
        long getCalls();
        long getInputTokens();
        long getOutputTokens();
        long getCachedTokens();
        /** 이 중 배치 API 로 받은 호출의 토큰 (절반 가격으로 계산) */
        long getBatchInputTokens();
        long getBatchOutputTokens();
    }

    @org.springframework.data.jpa.repository.Query("""
            select j.model as model, count(j) as calls, coalesce(sum(j.inputTokens), 0) as inputTokens,
                   coalesce(sum(j.outputTokens), 0) as outputTokens, coalesce(sum(j.cachedTokens), 0) as cachedTokens,
                   coalesce(sum(case when j.batch = true then j.inputTokens else 0 end), 0) as batchInputTokens,
                   coalesce(sum(case when j.batch = true then j.outputTokens else 0 end), 0) as batchOutputTokens
            from JudgeCall j, com.pair.domain.scoring.entity.Scoring s, com.pair.domain.attempt.entity.Attempt a,
                 com.pair.domain.exam.entity.ExamParticipant p
            where j.scoringId = s.id and s.attemptId = a.id and a.participantId = p.id and p.session.id = :sessionId
            group by j.model
            """)
    List<ModelUsage> sumBySession(@org.springframework.data.repository.query.Param("sessionId") Long sessionId);

    /** 관리자 통계: 기간 안에 시작한 채점의 모델 호출 토큰을 모델별로 */
    @org.springframework.data.jpa.repository.Query("""
            select j.model as model, count(j) as calls, coalesce(sum(j.inputTokens), 0) as inputTokens,
                   coalesce(sum(j.outputTokens), 0) as outputTokens, coalesce(sum(j.cachedTokens), 0) as cachedTokens,
                   coalesce(sum(case when j.batch = true then j.inputTokens else 0 end), 0) as batchInputTokens,
                   coalesce(sum(case when j.batch = true then j.outputTokens else 0 end), 0) as batchOutputTokens
            from JudgeCall j, com.pair.domain.scoring.entity.Scoring s
            where j.scoringId = s.id and s.startedAt >= :from and s.startedAt < :to
            group by j.model
            """)
    java.util.List<ModelUsage> sumBetween(@org.springframework.data.repository.query.Param("from") java.time.Instant from, @org.springframework.data.repository.query.Param("to") java.time.Instant to);
}
