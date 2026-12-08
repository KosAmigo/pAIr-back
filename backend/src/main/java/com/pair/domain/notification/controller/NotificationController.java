package com.pair.domain.notification.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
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
@Tag(name = "알림", description = "로그인한 본인의 앱 안 알림")
public class NotificationController {

    private final NotificationService notifications;

    @Operation(summary = "내 알림 목록 조회")
    @GetMapping
    public NotificationListResponse list(CurrentUser user) {
        return notifications.list(user.userId());
    }

    @Operation(summary = "알림 읽음 처리")
    @PostMapping("/{id}/read")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void read(CurrentUser user, @PathVariable Long id) {
        notifications.markRead(user.userId(), id);
    }

    @Operation(summary = "알림 모두 읽음 처리")
    @PostMapping("/read-all")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void readAll(CurrentUser user) {
        notifications.markAllRead(user.userId());
    }
}
