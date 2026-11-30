package com.pair.domain.agent.entity;

import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/** 에이전트 실행 한 번의 기록 (agent_runs). 판정을 냈든 못 냈든 모두 남긴다 */
@Entity
@Table(name = "agent_runs")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class AgentRun {

    /** RUNNING 실행 중, DECIDED 판정을 냄, UNDECIDED 예산 초과·판정 없이 끝남, ERROR 모델 호출 실패 */
    public enum Status { RUNNING, DECIDED, UNDECIDED, ERROR }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "run_id")
    private Long id;

    @Column(name = "agent_name", nullable = false, length = 100)
    private String agentName;

    @Column(nullable = false, length = 100)
    private String model;

    @Column(name = "input_text", columnDefinition = "text")
    private String input;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private Status status;

    /** 판정 도구로 낸 JSON (못 냈으면 null) */
    @Column(columnDefinition = "text")
    private String verdict;

    /** 판정을 못 한 이유 */
    @Column(columnDefinition = "text")
    private String reason;

    @Column(name = "step_count", nullable = false)
    private int stepCount;

    @Column(name = "tool_call_count", nullable = false)
    private int toolCallCount;

    @Column(name = "input_tokens", nullable = false)
    private long inputTokens;

    @Column(name = "output_tokens", nullable = false)
    private long outputTokens;

    @Column(name = "cached_input_tokens", nullable = false)
    private long cachedInputTokens;

    @Column(name = "started_at", nullable = false)
    private Instant startedAt;

    @Column(name = "finished_at")
    private Instant finishedAt;

    public AgentRun(String agentName, String model, String input, Instant startedAt) {
        this.agentName = agentName;
        this.model = model;
        this.input = input;
        this.status = Status.RUNNING;
        this.startedAt = startedAt;
    }

    /** 지금까지의 사용량을 맞춰 둔다(실행 중 확인용) */
    public void progress(int steps, int toolCalls, long inputTokens, long outputTokens, long cachedInputTokens) {
        this.stepCount = steps;
        this.toolCallCount = toolCalls;
        this.inputTokens = inputTokens;
        this.outputTokens = outputTokens;
        this.cachedInputTokens = cachedInputTokens;
    }

    public void finish(Status status, String verdict, String reason, Instant at) {
        this.status = status;
        this.verdict = verdict;
        this.reason = reason;
        this.finishedAt = at;
    }
}
