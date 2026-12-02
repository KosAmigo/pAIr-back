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

    @Column(columnDefinition = "text")
    private String verdict;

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

    @Column(name = "cache_write_input_tokens", nullable = false)
    private long cacheWriteInputTokens;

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

    public void progress(int steps, int toolCalls, long inputTokens, long outputTokens, long cachedInputTokens, long cacheWriteInputTokens) {
        this.stepCount = steps;
        this.toolCallCount = toolCalls;
        this.inputTokens = inputTokens;
        this.outputTokens = outputTokens;
        this.cachedInputTokens = cachedInputTokens;
        this.cacheWriteInputTokens = cacheWriteInputTokens;
    }

    public void finish(Status status, String verdict, String reason, Instant at) {
        this.status = status;
        this.verdict = verdict;
        this.reason = reason;
        this.finishedAt = at;
    }
}
