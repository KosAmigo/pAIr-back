package com.pair.domain.notification.dto;

import java.util.Set;

/** 앱 안 알림을 새로 만든 뒤 푸시로도 보내라는 사건. 커밋된 다음에 처리한다 */
public record NotificationCreatedDto(Set<Long> userIds, String title, String body, String link) {}
