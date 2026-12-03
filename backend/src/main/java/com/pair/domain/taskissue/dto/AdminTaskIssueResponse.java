package com.pair.domain.taskissue.dto;

import java.time.Instant;

/** taskId·taskTitle: 기준 과제. language: 건의를 낸 언어판(java|python|cpp), 개발 과제가 아니면 null */
public record AdminTaskIssueResponse(long id, String taskId, String taskTitle, String category, String questionNumber,
        String message, String status, String language, String submitterName, String submitterEmail, Instant createdAt, Instant updatedAt) {}
