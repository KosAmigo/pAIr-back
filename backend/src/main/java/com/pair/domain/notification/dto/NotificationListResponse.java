package com.pair.domain.notification.dto;

import java.util.List;

/** 최근 알림과, 목록에 안 담긴 것까지 센 전체 안 읽은 수 */
public record NotificationListResponse(List<NotificationResponse> items, long unreadCount) {
}
