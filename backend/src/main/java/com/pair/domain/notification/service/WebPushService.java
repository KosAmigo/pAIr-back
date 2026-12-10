package com.pair.domain.notification.service;

import java.io.UncheckedIOException;
import java.net.URI;
import java.security.Security;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import nl.martijndwars.webpush.Encoding;
import nl.martijndwars.webpush.Notification;
import nl.martijndwars.webpush.PushService;
import org.bouncycastle.jce.provider.BouncyCastleProvider;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import com.pair.domain.notification.dto.NotificationCreatedDto;
import com.pair.domain.notification.dto.PushConfigResponse;
import com.pair.domain.notification.dto.PushSubscribeRequest;
import com.pair.domain.notification.entity.PushSubscription;
import com.pair.domain.notification.repository.PushSubscriptionRepository;
import com.pair.global.config.PushProperties;
import com.pair.global.error.BadRequestException;

/**
 * 브라우저 웹 푸시: 구독을 저장하고, 앱 안 알림이 만들어지면 그 사용자의 모든 기기에 같은 내용을 보낸다.
 * 구독 주소(endpoint)는 브라우저가 보낸 값이라 서버가 그 주소로 요청을 보낸다. 그래서 알려진 푸시 서비스 주소만 받는다(SSRF 방지).
 */
@Service
@Slf4j
public class WebPushService {
    /** 한 사용자가 가질 수 있는 기기 수. 넘으면 가장 오래된 것부터 지운다 */
    static final int MAX_PER_USER = 10;
    /** 푸시 서비스가 받아 주지 않는 만료 구독(주소 없음·사라짐) */
    private static final Set<Integer> GONE = Set.of(404, 410);
    /** 알려진 푸시 서비스의 호스트: 정확히 같거나 이 이름으로 끝나는 하위 호스트 */
    private static final List<String> PUSH_HOSTS = List.of("fcm.googleapis.com", "push.services.mozilla.com", "push.apple.com",
            "notify.windows.com");

    static {
        if (Security.getProvider(BouncyCastleProvider.PROVIDER_NAME) == null) Security.addProvider(new BouncyCastleProvider());
    }

    private final PushSubscriptionRepository subscriptions;
    private final PushProperties props;
    private final ObjectMapper json;
    private final Clock clock;
    private final PushService push;

    public WebPushService(PushSubscriptionRepository subscriptions, PushProperties props, ObjectMapper json, Clock clock) {
        this.subscriptions = subscriptions;
        this.props = props;
        this.json = json;
        this.clock = clock;
        this.push = props.enabled() ? createPushService(props) : null;
    }

    /** 키가 올바르지 않으면 서버는 그대로 띄우고 푸시만 끈다(앱 안 알림은 계속 동작한다) */
    private static PushService createPushService(PushProperties props) {
        try {
            return new PushService(props.publicKey(), props.privateKey(), props.subject());
        } catch (java.security.GeneralSecurityException | IllegalArgumentException e) {
            log.error("pair.push 의 VAPID 키가 올바르지 않아 웹 푸시를 끕니다.", e);
            return null;
        }
    }

    public PushConfigResponse config() {
        return new PushConfigResponse(push != null, push != null ? props.publicKey() : null);
    }

    @Transactional
    public void subscribe(Long userId, PushSubscribeRequest request) {
        requireKnownPushService(request.endpoint());
        PushSubscription existing = subscriptions.findByEndpoint(request.endpoint()).orElse(null);
        if (existing != null) {
            existing.reassign(userId, request.keys().p256dh(), request.keys().auth());
            return;
        }
        List<PushSubscription> mine = subscriptions.findByUserIdOrderByIdAsc(userId);
        if (mine.size() >= MAX_PER_USER) subscriptions.deleteAll(mine.subList(0, mine.size() - MAX_PER_USER + 1));
        subscriptions.save(new PushSubscription(userId, request.endpoint(), request.keys().p256dh(), request.keys().auth(), clock.instant()));
    }

    @Transactional
    public void unsubscribe(Long userId, String endpoint) {
        subscriptions.deleteByEndpointAndUserId(endpoint, userId);
    }

    static void requireKnownPushService(String endpoint) {
        URI uri;
        try {
            uri = URI.create(endpoint);
        } catch (IllegalArgumentException e) {
            throw new BadRequestException("PUSH_ENDPOINT_INVALID", "구독 주소가 올바르지 않습니다.");
        }
        String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase();
        boolean known = PUSH_HOSTS.stream().anyMatch(h -> host.equals(h) || host.endsWith("." + h));
        if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getUserInfo() != null || !known) {
            throw new BadRequestException("PUSH_ENDPOINT_UNSUPPORTED", "지원하지 않는 푸시 서비스입니다.");
        }
    }

    /** 알림 만든 트랜잭션이 커밋된 뒤 별도 스레드에서 보낸다. 푸시가 실패해도 앱 안 알림에는 영향이 없다 */
    @Async
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onNotificationCreated(NotificationCreatedDto event) {
        if (push == null) return;
        String payload = payload(event);
        for (PushSubscription s : subscriptions.findByUserIdIn(event.userIds())) deliver(s, payload);
    }

    private String payload(NotificationCreatedDto event) {
        try {
            return json.writeValueAsString(Map.of("title", event.title(), "body", event.body(),
                    "link", event.link() == null ? "" : event.link()));
        } catch (JsonProcessingException e) {
            throw new UncheckedIOException(e);
        }
    }

    private void deliver(PushSubscription s, String payload) {
        try {
            int status = post(s, payload);
            if (GONE.contains(status)) {
                subscriptions.deleteByEndpoint(s.getEndpoint());
            } else if (status >= 400) {
                log.warn("웹 푸시 발송 거절: subscriptionId={} status={}", s.getId(), status);
            }
        } catch (Exception e) {
            // 구독 주소는 기기를 가리키는 값이라 로그에 남기지 않는다
            log.warn("웹 푸시 발송 실패: subscriptionId={} ({})", s.getId(), e.getClass().getSimpleName());
        }
    }

    /** 푸시 서비스에 한 건 보내고 HTTP 상태를 돌려준다. 라이브러리 기본값(구형 aesgcm)은 사파리가 받지 않아 aes128gcm 으로 보낸다 */
    int post(PushSubscription s, String payload) throws Exception {
        var notification = new Notification(s.getEndpoint(), s.getP256dh(), s.getAuth(), payload);
        return push.send(notification, Encoding.AES128GCM).getStatusLine().getStatusCode();
    }
}
