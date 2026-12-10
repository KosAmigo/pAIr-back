package com.pair.global.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 웹 푸시 설정 (application.yml 의 pair.push). VAPID 키 쌍이 둘 다 있어야 켜진다(없으면 푸시만 꺼지고 앱 안 알림은 그대로).
 * 키 만들기: npx web-push generate-vapid-keys. subject 는 푸시 서비스가 문제 때 연락할 mailto: 또는 https 주소.
 */
@ConfigurationProperties(prefix = "pair.push")
public record PushProperties(String publicKey, String privateKey, String subject) {

    public PushProperties {
        if (subject == null || subject.isBlank()) subject = "mailto:no-reply@pair.test";
    }

    public boolean enabled() {
        return publicKey != null && !publicKey.isBlank() && privateKey != null && !privateKey.isBlank();
    }
}
