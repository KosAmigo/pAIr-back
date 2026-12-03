package com.pair.domain.notification.controller;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.pair.domain.notification.dto.NotificationListResponse;
import com.pair.domain.notification.service.NotificationService;
import com.pair.global.security.CurrentUser;

/** 로그인한 본인의 앱 안 알림 */
@RestController
@RequestMapping("/api/notifications")
@RequiredArgsConstructor
public class NotificationController {

    private final NotificationService notifications;

    @GetMapping
    public NotificationListResponse list(CurrentUser user) {
        return notifications.list(user.userId());
    }

    @PostMapping("/{id}/read")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void read(CurrentUser user, @PathVariable Long id) {
        notifications.markRead(user.userId(), id);
    }

    @PostMapping("/read-all")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void readAll(CurrentUser user) {
        notifications.markAllRead(user.userId());
    }
}
