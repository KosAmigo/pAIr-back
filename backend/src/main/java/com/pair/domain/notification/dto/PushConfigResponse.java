package com.pair.domain.notification.dto;

/** enabled 가 false 면 서버에 VAPID 키가 없어 푸시를 쓸 수 없다 (publicKey 는 null) */
public record PushConfigResponse(boolean enabled, String publicKey) {}
