package com.pair.domain.announcement.dto;

import java.time.Instant;

import com.pair.domain.announcement.entity.Announcement;

public record AnnouncementResponse(Long id, String message, Announcement.Level level, Instant createdAt, Instant endsAt,
        Instant closedAt, boolean active) {
    public static AnnouncementResponse from(Announcement a, Instant now) {
        return new AnnouncementResponse(a.getId(), a.getMessage(), a.getLevel(), a.getCreatedAt(), a.getEndsAt(),
                a.getClosedAt(), a.isActive(now));
    }
}
