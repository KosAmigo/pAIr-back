package com.pair.global.config;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 채점 큐 설정 (application.yml 의 pair.scoring-queue). 기본은 꺼짐이라 지금처럼 서버 안의 스레드 풀이 채점한다.
 * workers: 큐에서 꺼내 채점하는 스레드 수, maxAttempts: 한 작업을 시도하는 최대 횟수(첫 시도 포함),
 * retryDelay: 실패 뒤 다시 시도하기까지 기본 대기(시도 횟수만큼 곱해 늘린다),
 * staleAfter: 처리 중인 작업에서 이 시간 넘게 소식이 없으면 죽은 작업자의 것으로 보고 되살리는 기준.
 *   작업자가 처리 중인 작업을 30초마다 알리므로(touch) 살아 있는 작업은 걸리지 않는다. 그래서 짧게(2분) 둔다.
 */
@ConfigurationProperties(prefix = "pair.scoring-queue")
public record ScoringQueueProperties(
        boolean enabled,
        int workers,
        int maxAttempts,
        Duration retryDelay,
        Duration staleAfter,
        String keyPrefix) {

    public ScoringQueueProperties {
        if (workers <= 0) workers = 4;
        if (maxAttempts <= 0) maxAttempts = 3;
        if (retryDelay == null || retryDelay.isNegative()) retryDelay = Duration.ofSeconds(30);
        if (staleAfter == null || staleAfter.isZero() || staleAfter.isNegative()) staleAfter = Duration.ofMinutes(2);
        if (keyPrefix == null || keyPrefix.isBlank()) keyPrefix = "pair:scoring";
    }
}
