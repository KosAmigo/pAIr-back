package com.pair.domain.agent.entity;

import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * 에이전트 단계 기록 (agent_steps). 도구 호출 하나가 한 행이고, 도구 없이 글만 낸 모델 호출은 toolName 이 null 인 한 행이다.
 * 토큰과 modelMs 는 그 호출을 낳은 모델 호출의 것이고, 한 모델 호출이 도구를 여러 개 불렀으면 첫 행에만 적는다(합산이 맞도록).
 */
@Entity
@Table(name = "agent_steps")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class AgentStep {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "step_id")
    private Long id;

    @Column(name = "run_id", nullable = false)
    private Long runId;

    /** 몇 번째 모델 호출인지(1부터) */
    @Column(name = "step_no", nullable = false)
    private int stepNo;

    @Column(name = "tool_name", length = 100)
    private String toolName;

    @Column(name = "tool_input", columnDefinition = "text")
    private String toolInput;

    /** 도구가 돌려준 글의 앞부분(전체는 모델에게만 간다) */
    @Column(name = "output_summary", columnDefinition = "text")
    private String outputSummary;

    @Column(name = "is_error", nullable = false)
    private boolean error;

    @Column(name = "input_tokens", nullable = false)
    private long inputTokens;

    @Column(name = "output_tokens", nullable = false)
    private long outputTokens;

    @Column(name = "model_ms", nullable = false)
    private long modelMs;

    /** 도구 실행 시간 */
    @Column(name = "tool_ms", nullable = false)
    private long toolMs;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    public AgentStep(Long runId, int stepNo, String toolName, String toolInput, String outputSummary, boolean error,
            long inputTokens, long outputTokens, long modelMs, long toolMs, Instant createdAt) {
        this.runId = runId;
        this.stepNo = stepNo;
        this.toolName = toolName;
        this.toolInput = toolInput;
        this.outputSummary = outputSummary;
        this.error = error;
        this.inputTokens = inputTokens;
        this.outputTokens = outputTokens;
        this.modelMs = modelMs;
        this.toolMs = toolMs;
        this.createdAt = createdAt;
    }
}
