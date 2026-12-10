package com.pair.domain.notification.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.pair.domain.notification.dto.PushConfigResponse;
import com.pair.domain.notification.dto.PushSubscribeRequest;
import com.pair.domain.notification.dto.PushUnsubscribeRequest;
import com.pair.domain.notification.service.WebPushService;
import com.pair.global.security.CurrentUser;

@RestController
@RequestMapping("/api/push")
@RequiredArgsConstructor
@Tag(name = "웹 푸시", description = "브라우저 알림(웹 푸시) 구독 관리")
public class PushController {

    private final WebPushService push;

    @Operation(summary = "웹 푸시 사용 가능 여부와 공개 키")
    @GetMapping("/config")
    public PushConfigResponse config(CurrentUser user) {
        return push.config();
    }

    @Operation(summary = "이 브라우저를 웹 푸시에 등록")
    @PostMapping("/subscriptions")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void subscribe(CurrentUser user, @Valid @RequestBody PushSubscribeRequest request) {
        push.subscribe(user.userId(), request);
    }

    @Operation(summary = "이 브라우저의 웹 푸시 등록 해제")
    @PostMapping("/subscriptions/remove")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void unsubscribe(CurrentUser user, @Valid @RequestBody PushUnsubscribeRequest request) {
        push.unsubscribe(user.userId(), request.endpoint());
    }
}
