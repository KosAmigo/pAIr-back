package com.pair.domain.attempt.dto;

import java.time.Instant;
import java.util.List;

public record AttemptStateDto(
        String id,
        String taskId,
        String provider,
        String model,
        Instant startedAt,
        Instant submittedAt,
        Instant followupsDoneAt,
        Instant firstValidAt,
        Status status,
        List<String> followUpAnswers,
        String error,
        /* 답할 때 보인 후속 질문 문구. 과제의 질문이 나중에 바뀌어도 채점은 응시자가 본 질문으로 한다. */
        List<String> followUpQuestions,
        /* followUpQuestions 와 같은 순서의 종류, 가리킨 턴, 인용. 옛 응시는 null */
        List<FollowUpMetaDto> followUpMeta) {

    public enum Status { SOLVING, FOLLOWUP, SCORING, DONE, ERROR }

    /** 후속 질문 부가 정보 없이 만든다 */
    public AttemptStateDto(String id, String taskId, String provider, String model, Instant startedAt, Instant submittedAt,
            Instant followupsDoneAt, Instant firstValidAt, Status status, List<String> followUpAnswers, String error,
            List<String> followUpQuestions) {
        this(id, taskId, provider, model, startedAt, submittedAt, followupsDoneAt, firstValidAt, status, followUpAnswers, error,
                followUpQuestions, null);
    }

    public AttemptStateDto withStatus(Status s) {
        return new AttemptStateDto(id, taskId, provider, model, startedAt, submittedAt, followupsDoneAt, firstValidAt, s, followUpAnswers, error, followUpQuestions, followUpMeta);
    }

    public AttemptStateDto withSubmitted(Instant at) {
        return new AttemptStateDto(id, taskId, provider, model, startedAt, at, followupsDoneAt, firstValidAt, Status.FOLLOWUP, followUpAnswers, error, followUpQuestions, followUpMeta);
    }

    public AttemptStateDto withFollowUps(List<String> answers, List<String> questions, List<FollowUpMetaDto> meta, Instant at) {
        return new AttemptStateDto(id, taskId, provider, model, startedAt, submittedAt, at, firstValidAt, Status.SCORING, answers, error, questions, meta);
    }

    public AttemptStateDto withFollowUps(List<String> answers, List<String> questions, Instant at) {
        return withFollowUps(answers, questions, followUpMeta, at);
    }

    public AttemptStateDto withFollowUps(List<String> answers, Instant at) {
        return withFollowUps(answers, followUpQuestions, followUpMeta, at);
    }

    public AttemptStateDto withFirstValid(Instant at) {
        return firstValidAt != null ? this
                : new AttemptStateDto(id, taskId, provider, model, startedAt, submittedAt, followupsDoneAt, at, status, followUpAnswers, error, followUpQuestions, followUpMeta);
    }

    public AttemptStateDto withError(String message) {
        return new AttemptStateDto(id, taskId, provider, model, startedAt, submittedAt, followupsDoneAt, firstValidAt, Status.ERROR, followUpAnswers, message, followUpQuestions, followUpMeta);
    }
}
