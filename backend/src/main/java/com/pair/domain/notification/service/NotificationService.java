package com.pair.domain.notification.service;

import java.time.Clock;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.pair.domain.notification.dto.NotificationCreatedDto;
import com.pair.domain.notification.dto.NotificationListResponse;
import com.pair.domain.notification.dto.NotificationResponse;
import com.pair.domain.notification.entity.Notification;
import com.pair.domain.notification.repository.NotificationRepository;
import com.pair.global.error.CodedException;

/** 콘솔 앱 안 알림: 본인 것만 읽고, 다른 기능이 사용자에게 알림을 만든다 */
@Service
@RequiredArgsConstructor
public class NotificationService {
    /** 목록에 담는 최근 알림 수 */
    static final int RECENT_LIMIT = 20;

    private final NotificationRepository notifications;
    private final Clock clock;
    private final ApplicationEventPublisher events;

    @Transactional(readOnly = true)
    public NotificationListResponse list(Long userId) {
        List<NotificationResponse> items = notifications.findRecent(userId, PageRequest.of(0, RECENT_LIMIT)).stream()
                .map(NotificationResponse::from).toList();
        return new NotificationListResponse(items, notifications.countByUserIdAndReadAtIsNull(userId));
    }

    /** 다른 사람의 알림이나 없는 알림은 같은 404 로 답한다(존재 여부를 알리지 않는다) */
    @Transactional
    public void markRead(Long userId, Long id) {
        Notification n = notifications.findByIdAndUserId(id, userId)
                .orElseThrow(() -> new CodedException(HttpStatus.NOT_FOUND, "NOTIFICATION_NOT_FOUND", "알림을 찾을 수 없습니다."));
        if (!n.isRead()) n.markRead(clock.instant());
    }

    @Transactional
    public void markAllRead(Long userId) {
        notifications.markAllRead(userId, clock.instant());
    }

    /**
     * 사용자들에게 같은 알림을 만든다. dedupeKey 가 있으면 이미 그 키로 받은 사용자는 건너뛴다(없으면 매번 새로 만든다).
     * 새로 만든 알림 수를 돌려준다. 만든 뒤 커밋되면 웹 푸시로도 보낸다(WebPushService).
     */
    @Transactional
    public int createForUsers(Collection<Long> userIds, String type, String title, String body, String link, String dedupeKey) {
        Set<Long> targets = new HashSet<>(userIds);
        if (targets.isEmpty()) return 0;
        if (dedupeKey != null) targets.removeAll(notifications.findUserIdsWithDedupeKey(dedupeKey, targets));
        var now = clock.instant();
        notifications.saveAll(targets.stream().map(id -> new Notification(id, type, title, body, link, dedupeKey, now)).toList());
        if (!targets.isEmpty()) events.publishEvent(new NotificationCreatedDto(Set.copyOf(targets), title, body, link));
        return targets.size();
    }
}
