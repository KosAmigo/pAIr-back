package com.pair.domain.taskstar.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import java.io.Serializable;
import java.util.Objects;

import lombok.Getter;

/** 과제 별점의 키: (사용자, 과제) */
@Embeddable
@Getter
public class TaskStarKey implements Serializable {

    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Column(name = "task_id", nullable = false)
    private Long taskId;

    protected TaskStarKey() {}

    public TaskStarKey(Long userId, Long taskId) {
        this.userId = userId;
        this.taskId = taskId;
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof TaskStarKey k && Objects.equals(k.userId, userId) && Objects.equals(k.taskId, taskId);
    }

    @Override
    public int hashCode() {
        return Objects.hash(userId, taskId);
    }
}
