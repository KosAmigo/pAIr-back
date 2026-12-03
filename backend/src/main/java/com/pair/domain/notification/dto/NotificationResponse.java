package com.pair.domain.notification.dto;

import java.time.Instant;

import com.pair.domain.notification.entity.Notification;

public record NotificationResponse(Long id, String type, String title, String body, String link, Instant createdAt, Instant readAt) {
    public static NotificationResponse from(Notification n) {
        return new NotificationResponse(n.getId(), n.getType(), n.getTitle(), n.getBody(), n.getLink(), n.getCreatedAt(), n.getReadAt());
    }
}
