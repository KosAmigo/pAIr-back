package com.pair.domain.task.entity;

import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import lombok.Getter;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

/** 실전(LIVE) 과제는 자가진단 원본의 복사본이라 parent_task_id 로 원본을 가리키며 내용 행을 따로 두지 않는다. 파일·후속 질문은 TaskDefRepository 가 읽고, 행은 Flyway(V3, V6)가 넣으므로 여기서는 공개 상태만 바꾼다. */
@Entity
@Table(name = "tasks")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Task {

    public enum Usage { SELF, LIVE }

    /** OPEN 응시 가능 / CLOSED 목록에만 보이고 응시 막힘 / HIDDEN 숨김(검수 대기) */
    public enum Status { OPEN, CLOSED, HIDDEN }

    /** CODE 개발 과제 / DOC 비개발 중 고칠 문서가 있는 기획안형 / QUIZ 비개발 중 문항만 있는 문답형 */
    public enum Format { CODE, DOC, QUIZ }

    @Id
    @Column(name = "task_id")
    private Long id;

    @Column(nullable = false, length = 50, unique = true)
    private String code;

    @Column(nullable = false, length = 200)
    private String title;

    /** DEV | BIZ */
    @Column(nullable = false, length = 10)
    private String track;

    @Column(name = "time_limit_min", nullable = false)
    private int timeLimitMin;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10)
    private Usage usage;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private Status status;

    @Column(nullable = false, length = 200)
    private String summary = "";

    @Column(nullable = false, length = 30)
    private String category = "";

    /** 쉬움 | 보통 | 어려움 */
    @Column(nullable = false, length = 10)
    private String difficulty = "";

    @Column(columnDefinition = "text")
    private String description;

    @Column(columnDefinition = "text")
    private String requirements;

    /** 응시 화면 설정 JSON(openFile, editableFile, requiredHeadings, d4Minutes). 원본 과제만 값이 있다 */
    @JdbcTypeCode(SqlTypes.JSON)
    private String settings;

    @Column(name = "parent_task_id")
    private Long parentTaskId;

    /** 다른 언어판이면 기준 과제. 목록에는 기준 과제만 나오고, 시작할 때 언어판을 고른다 */
    @Column(name = "base_task_id")
    private Long baseTaskId;

    @Column(name = "created_by", nullable = false)
    private Long createdBy;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Column(name = "published_at")
    private Instant publishedAt;

    public Task(Long id, String code, String title, String track, int timeLimitMin, Usage usage, Status status,
            Long parentTaskId, Long createdBy, Instant at) {
        this.id = id;
        this.code = code;
        this.title = title;
        this.track = track;
        this.timeLimitMin = timeLimitMin;
        this.usage = usage;
        this.status = status;
        this.parentTaskId = parentTaskId;
        this.createdBy = createdBy;
        this.createdAt = at;
        this.updatedAt = at;
        this.publishedAt = status == Status.HIDDEN ? null : at;
    }

    public void setCard(String summary, String category, String difficulty) {
        this.summary = summary;
        this.category = category;
        this.difficulty = difficulty;
    }

    public void setContent(String description, String requirements, String settingsJson) {
        this.description = description;
        this.requirements = requirements;
        this.settings = settingsJson;
    }

    /** MMR·랭킹·추천에서 이 과제를 세는 과제 ID: 언어판이면 기준 과제 */
    public Long groupId() {
        return baseTaskId != null ? baseTaskId : id;
    }

    /** 테스트·시드용: 기준 과제의 다른 언어판으로 묶기 */
    public void setBaseTaskId(Long baseTaskId) {
        this.baseTaskId = baseTaskId;
    }

    /** 공개 전(HIDDEN) 원본 과제만 허용하는 검사는 서비스가 한다 */
    public void changeUsage(Usage next, Instant at) {
        this.usage = next;
        this.updatedAt = at;
    }

    /** 처음 공개한 시각은 다시 숨겨도 남긴다 (ERD: HIDDEN 이 아니면 published_at 필수) */
    public void changeStatus(Status next, Instant at) {
        this.status = next;
        this.updatedAt = at;
        if (next != Status.HIDDEN && publishedAt == null) publishedAt = at;
    }

}
