package com.pair.domain.announcement.entity;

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

/** 화면 맨 위에 띄우는 서비스 공지(장애·점검). 관리자가 올리고 내린다 */
@Entity
@Table(name = "service_announcements")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Announcement {
    public enum Level { INFO, WARNING, ERROR }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "announcement_id")
    private Long id;

    @Column(nullable = false, length = 200)
    private String message;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10)
    private Level level;

    @Column(name = "created_by", nullable = false)
    private Long createdBy;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "ends_at")
    private Instant endsAt;

    @Column(name = "closed_at")
    private Instant closedAt;

    public Announcement(String message, Level level, Long createdBy, Instant endsAt, Instant now) {
        this.message = message;
        this.level = level;
        this.createdBy = createdBy;
        this.endsAt = endsAt;
        this.createdAt = now;
    }

    public void close(Instant now) {
        if (closedAt == null) closedAt = now;
    }

    public boolean isActive(Instant now) {
        return closedAt == null && (endsAt == null || endsAt.isAfter(now));
    }
}
