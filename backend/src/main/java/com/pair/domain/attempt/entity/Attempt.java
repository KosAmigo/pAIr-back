package com.pair.domain.attempt.entity;

import com.pair.domain.attempt.dto.AttemptStateDto;
import java.time.Instant;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import lombok.Getter;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

@Entity
@Table(name = "attempts")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Attempt {

    public enum Mode { SELF, LIVE }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "attempt_id")
    private Long id;

    /** 자가진단만 (실전은 null) */
    @Column(name = "user_id")
    private Long userId;

    /** 실전만 (자가진단은 null) */
    @Column(name = "participant_id")
    private Long participantId;

    @Column(name = "task_id", nullable = false)
    private Long taskId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10)
    private Mode mode;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private AttemptStateDto.Status status = AttemptStateDto.Status.SOLVING;

    @Column(name = "assistant_model", nullable = false, length = 50)
    private String assistantModel;

    /** 롤백으로 갈라진 응시만: 출발한 체크포인트 (복기 트리의 부모) */
    @Column(name = "forked_from_checkpoint_id")
    private Long forkedFromCheckpointId;

    @Column(name = "started_at", nullable = false)
    private Instant startedAt;

    @Column(name = "submitted_at")
    private Instant submittedAt;

    @Column(name = "followups_done_at")
    private Instant followupsDoneAt;

    @Column(length = 20)
    private String provider;

    @Column(name = "first_valid_at")
    private Instant firstValidAt;

    @Column(columnDefinition = "text")
    private String error;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "followup_questions")
    private String followupQuestions;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "followup_answers")
    private String followupAnswers;

    /** 후속 질문 목록과 같은 순서의 [{kind, turn, quote, generated}] (JSON). 옛 응시는 null */
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "followup_meta")
    private String followupMeta;

    /** 후속 질문을 대화에서 뽑은 모델과 토큰(비용 기록). 호출하지 않았으면 null */
    @Column(name = "followup_gen_model", length = 50)
    private String followupGenModel;

    @Column(name = "followup_gen_input_tokens")
    private Integer followupGenInputTokens;

    @Column(name = "followup_gen_output_tokens")
    private Integer followupGenOutputTokens;

    /** 응시자가 지운 시각. 먼저 읽어 둔 엔티티를 저장해도 지워지지 않게 AttemptRepository.softDelete 만 쓴다 */
    @Column(name = "deleted_at", updatable = false)
    private Instant deletedAt;

    /** 자가진단 응시 화면을 보고 있던 시간 합(초). 남은 시간은 제한 시간에서 이 값을 뺀다(자리를 비운 시간은 빠진다) */
    @Column(name = "active_seconds", nullable = false)
    private long activeSeconds;

    /** 마지막으로 화면 신호를 받은 시각 */
    @Column(name = "active_at")
    private Instant activeAt;

    /** 풀이 중 고른 언어(java | python | cpp). null 이면 과제 기준 언어 */
    @Column(length = 10)
    private String language;

    private Attempt(Mode mode, Long userId, Long participantId, Long taskId, String assistantModel, Instant startedAt) {
        this.mode = mode;
        this.userId = userId;
        this.participantId = participantId;
        this.taskId = taskId;
        this.assistantModel = assistantModel;
        this.startedAt = startedAt;
    }

    public static Attempt self(Long userId, Long taskId, String model, Instant at) {
        if (userId == null) throw new IllegalArgumentException("자가진단 응시는 회원이 있어야 합니다.");
        return new Attempt(Mode.SELF, userId, null, taskId, model, at);
    }

    /** 체크포인트에서 갈라진 자가진단 응시 */
    public static Attempt forkedSelf(Long userId, Long taskId, String model, Long checkpointId, Instant at) {
        Attempt r = self(userId, taskId, model, at);
        r.forkedFromCheckpointId = checkpointId;
        return r;
    }

    public static Attempt live(Long participantId, Long taskId, String model, Instant at) {
        return new Attempt(Mode.LIVE, null, participantId, taskId, model, at);
    }

    /** questions·answers 는 JSON 문자열 */
    public void apply(AttemptStateDto a, String questionsJson, String answersJson, String metaJson) {
        sync(a.status(), a.submittedAt(), a.followupsDoneAt());
        this.provider = a.provider();
        if (a.model() != null) this.assistantModel = a.model();
        if (this.firstValidAt == null) this.firstValidAt = a.firstValidAt();
        this.error = a.error();
        this.followupQuestions = questionsJson;
        this.followupAnswers = answersJson;
        this.followupMeta = metaJson;
    }

    /** 후속 질문 목록이 아직 비어 있는지(옛 응시, 아직 안 만든 응시) */
    public boolean hasNoFollowUpQuestions() {
        return followupQuestions == null || followupQuestions.isBlank() || "[]".equals(followupQuestions.strip()) || "null".equals(followupQuestions.strip());
    }

    /** 응시별 후속 질문을 한 번 채운다. 모델을 부르지 않았으면 model 이 null 이다 */
    public void fillFollowUps(String questionsJson, String metaJson, String genModel, Integer inputTokens, Integer outputTokens) {
        this.followupQuestions = questionsJson;
        this.followupMeta = metaJson;
        this.followupGenModel = genModel;
        this.followupGenInputTokens = inputTokens;
        this.followupGenOutputTokens = outputTokens;
    }

    /** 응시 상태를 맞춘다. 제출 시각은 한 번 정해지면 바꾸지 않는다 */
    public void sync(AttemptStateDto.Status status, Instant submittedAt, Instant followupsDoneAt) {
        if (this.submittedAt == null && submittedAt != null) this.submittedAt = submittedAt;
        if (this.followupsDoneAt == null && followupsDoneAt != null) this.followupsDoneAt = followupsDoneAt;
        // 풀이 중이 아니면 제출 시각, 채점 단계면 후속 질문 완료 시각이 있어야 한다
        // 오래된 값으로 저장해도 단계가 뒤로 가지 않는다: 풀이 중 → 후속 질문 → 채점 순으로만 나아간다
        if (status == AttemptStateDto.Status.SOLVING && this.status != AttemptStateDto.Status.SOLVING) return;
        if (status == AttemptStateDto.Status.FOLLOWUP && this.status != AttemptStateDto.Status.SOLVING && this.status != AttemptStateDto.Status.FOLLOWUP) return;
        if (status != AttemptStateDto.Status.SOLVING && this.submittedAt == null) return;
        if (status != AttemptStateDto.Status.SOLVING && status != AttemptStateDto.Status.FOLLOWUP && this.followupsDoneAt == null) return;
        this.status = status;
    }

    public void changeLanguage(String language) {
        this.language = language;
    }

    public boolean isDeleted() {
        return deletedAt != null;
    }

    public boolean isSubmitted() {
        return submittedAt != null;
    }


    /**
     * 화면 신호: 직전 신호에서 maxGap 안이면 그 사이를 푼 시간으로 더한다. 더 오래 비었으면(자리 비움·창 닫음) 더하지 않고 다시 센다.
     */
    public void touchActive(Instant now, java.time.Duration maxGap) {
        activeSeconds = activeSecondsAfter(now, maxGap);
        activeAt = now;
    }

    /** 지금 신호를 받으면 쌓일 풀이 시간(초). 엔티티를 바꾸지 않는다 */
    public long activeSecondsAfter(Instant now, java.time.Duration maxGap) {
        if (activeAt == null) return activeSeconds;
        long gap = java.time.Duration.between(activeAt, now).toSeconds();
        return gap > 0 && gap <= maxGap.toSeconds() ? activeSeconds + gap : activeSeconds;
    }

    /** 지금까지 푼 시간(초): 쌓인 시간 + 마지막 신호 뒤 아직 maxGap 안이면 그 시간 */
    public long activeElapsed(Instant now, java.time.Duration maxGap) {
        if (activeAt == null) return activeSeconds;
        long gap = java.time.Duration.between(activeAt, now).toSeconds();
        return activeSeconds + (gap > 0 && gap <= maxGap.toSeconds() ? gap : 0);
    }
}
