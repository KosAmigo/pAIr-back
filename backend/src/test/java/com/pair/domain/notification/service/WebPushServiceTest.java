package com.pair.domain.notification.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Security;
import java.security.spec.ECGenParameterSpec;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import com.fasterxml.jackson.databind.ObjectMapper;
import nl.martijndwars.webpush.Utils;
import org.bouncycastle.jce.interfaces.ECPrivateKey;
import org.bouncycastle.jce.interfaces.ECPublicKey;
import org.bouncycastle.jce.provider.BouncyCastleProvider;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.pair.domain.notification.dto.NotificationCreatedDto;
import com.pair.domain.notification.dto.PushSubscribeRequest;
import com.pair.domain.notification.entity.PushSubscription;
import com.pair.domain.notification.repository.PushSubscriptionRepository;
import com.pair.global.config.PushProperties;
import com.pair.global.error.BadRequestException;

class WebPushServiceTest {
    private static final String FCM = "https://fcm.googleapis.com/fcm/send/abc";
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-10T00:00:00Z"), ZoneOffset.UTC);

    private final PushSubscriptionRepository repo = mock(PushSubscriptionRepository.class);
    private WebPushService enabled;

    @BeforeEach
    void setUp() throws Exception {
        if (Security.getProvider("BC") == null) Security.addProvider(new BouncyCastleProvider());
        KeyPairGenerator gen = KeyPairGenerator.getInstance("ECDSA", "BC");
        gen.initialize(new ECGenParameterSpec("prime256v1"));
        KeyPair kp = gen.generateKeyPair();
        String pub = b64(Utils.encode((ECPublicKey) kp.getPublic()));
        byte[] d = ((ECPrivateKey) kp.getPrivate()).getD().toByteArray();
        String priv = b64(d.length > 32 ? Arrays.copyOfRange(d, d.length - 32, d.length) : d);
        enabled = spy(new WebPushService(repo, new PushProperties(pub, priv, null), new ObjectMapper(), CLOCK));
    }

    private static String b64(byte[] bytes) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static PushSubscription sub(long id, String endpoint) {
        PushSubscription s = new PushSubscription(7L, endpoint, "p256dh", "auth", CLOCK.instant());
        org.springframework.test.util.ReflectionTestUtils.setField(s, "id", id);
        return s;
    }

    private static NotificationCreatedDto event() {
        return new NotificationCreatedDto(Set.of(7L), "추론 서버 준비", "시험을 시작할 수 있습니다.", "/console/sessions/1");
    }

    @ParameterizedTest
    @ValueSource(strings = { "http://fcm.googleapis.com/x", "https://localhost/x", "https://169.254.169.254/latest",
            "https://evil.example.com/fcm.googleapis.com", "https://fcm.googleapis.com.evil.com/x", "https://user@fcm.googleapis.com/x",
            "not a url" })
    @DisplayName("알려진 푸시 서비스가 아닌 구독 주소는 거절한다(서버가 그 주소로 요청을 보내므로)")
    void subscribe_rejectsUnknownEndpoints(String endpoint) {
        assertThatThrownBy(() -> WebPushService.requireKnownPushService(endpoint)).isInstanceOf(BadRequestException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = { FCM, "https://updates.push.services.mozilla.com/wpush/v2/x", "https://web.push.apple.com/x",
            "https://wns2-par02p.notify.windows.com/w/?token=x" })
    @DisplayName("크롬·파이어폭스·사파리·엣지의 푸시 서비스 주소는 받는다")
    void subscribe_acceptsKnownEndpoints(String endpoint) {
        WebPushService.requireKnownPushService(endpoint);
    }

    @Test
    @DisplayName("같은 브라우저가 다시 구독하면 새로 만들지 않고 주인과 키만 바꾼다")
    void subscribe_existingEndpointIsReassigned() {
        PushSubscription existing = sub(1, FCM);
        when(repo.findByEndpoint(FCM)).thenReturn(Optional.of(existing));

        enabled.subscribe(9L, new PushSubscribeRequest(FCM, new PushSubscribeRequest.Keys("newkey", "newauth")));

        assertThat(existing.getUserId()).isEqualTo(9L);
        assertThat(existing.getP256dh()).isEqualTo("newkey");
        verify(repo, never()).save(any());
    }

    @Test
    @DisplayName("한 사용자의 기기가 한도에 이르면 가장 오래된 구독부터 지운다")
    void subscribe_dropsOldestBeyondLimit() {
        List<PushSubscription> mine = java.util.stream.LongStream.rangeClosed(1, WebPushService.MAX_PER_USER)
                .mapToObj(i -> sub(i, "https://fcm.googleapis.com/" + i)).toList();
        when(repo.findByEndpoint(FCM)).thenReturn(Optional.empty());
        when(repo.findByUserIdOrderByIdAsc(7L)).thenReturn(mine);

        enabled.subscribe(7L, new PushSubscribeRequest(FCM, new PushSubscribeRequest.Keys("k", "a")));

        verify(repo).deleteAll(mine.subList(0, 1));
        verify(repo).save(any(PushSubscription.class));
    }

    @Test
    @DisplayName("알림이 만들어지면 사용자의 모든 구독에 제목·내용·링크를 JSON 으로 보낸다")
    void notificationCreated_sendsPayloadToEveryDevice() throws Exception {
        when(repo.findByUserIdIn(Set.of(7L))).thenReturn(List.of(sub(1, FCM), sub(2, "https://web.push.apple.com/x")));
        doReturn(201).when(enabled).post(any(), anyString());

        enabled.onNotificationCreated(event());

        var payload = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(enabled, org.mockito.Mockito.times(2)).post(any(), payload.capture());
        assertThat(payload.getValue()).contains("\"title\":\"추론 서버 준비\"").contains("\"link\":\"/console/sessions/1\"");
        verify(repo, never()).deleteByEndpoint(anyString());
    }

    @Test
    @DisplayName("푸시 서비스가 만료(404·410)로 답한 구독은 지우고, 한 기기가 실패해도 다음 기기는 보낸다")
    void notificationCreated_removesGoneAndContinuesAfterFailure() throws Exception {
        PushSubscription gone = sub(1, FCM);
        PushSubscription broken = sub(2, "https://web.push.apple.com/b");
        PushSubscription fine = sub(3, "https://web.push.apple.com/c");
        when(repo.findByUserIdIn(Set.of(7L))).thenReturn(List.of(gone, broken, fine));
        doReturn(410).when(enabled).post(org.mockito.ArgumentMatchers.eq(gone), anyString());
        doThrow(new java.io.IOException("boom")).when(enabled).post(org.mockito.ArgumentMatchers.eq(broken), anyString());
        doReturn(201).when(enabled).post(org.mockito.ArgumentMatchers.eq(fine), anyString());

        enabled.onNotificationCreated(event());

        verify(repo).deleteByEndpoint(FCM);
        verify(enabled).post(org.mockito.ArgumentMatchers.eq(fine), anyString());
        verify(repo, never()).deleteByEndpoint("https://web.push.apple.com/b");
    }

    @Test
    @DisplayName("실제 라이브러리로 암호화·서명해 푸시 서비스에 보내면 VAPID 서명 헤더와 암호화된 본문이 가고, 상태 코드를 돌려준다")
    void post_sendsSignedEncryptedRequest() throws Exception {
        var received = new java.util.concurrent.atomic.AtomicReference<com.sun.net.httpserver.HttpExchange>();
        var body = new java.util.concurrent.atomic.AtomicReference<byte[]>();
        var latch = new java.util.concurrent.CountDownLatch(1);
        var server = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        var headers = new java.util.concurrent.atomic.AtomicReference<com.sun.net.httpserver.Headers>();
        server.createContext("/push", ex -> {
            headers.set(ex.getRequestHeaders());
            body.set(ex.getRequestBody().readAllBytes());
            ex.sendResponseHeaders(201, -1);
            ex.close();
            latch.countDown();
        });
        server.start();
        try {
            KeyPairGenerator gen = KeyPairGenerator.getInstance("ECDSA", "BC");
            gen.initialize(new ECGenParameterSpec("prime256v1"));
            KeyPair client = gen.generateKeyPair(); // 브라우저가 만드는 구독 키 쌍 역할
            byte[] authSecret = new byte[16];
            new java.security.SecureRandom().nextBytes(authSecret);
            PushSubscription sub = new PushSubscription(7L, "http://127.0.0.1:" + server.getAddress().getPort() + "/push",
                    b64(Utils.encode((ECPublicKey) client.getPublic())), b64(authSecret), CLOCK.instant());

            int status = enabled.post(sub, "{\"title\":\"t\"}");

            assertThat(latch.await(5, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            assertThat(status).isEqualTo(201);
            assertThat(headers.get().getFirst("Authorization")).startsWith("vapid t=").contains("k=");
            assertThat(headers.get().getFirst("Content-Encoding")).isEqualTo("aes128gcm");
            assertThat(body.get()).isNotEmpty();
            assertThat(new String(body.get(), java.nio.charset.StandardCharsets.ISO_8859_1)).doesNotContain("title"); // 평문이 아니다
        } finally {
            server.stop(0);
        }
    }

    @Test
    @DisplayName("VAPID 키가 올바르지 않으면 서버는 뜨고 푸시만 꺼진다")
    void invalidKeysDisablePushWithoutFailingStartup() {
        WebPushService broken = new WebPushService(repo, new PushProperties("bad", "keys", null), new ObjectMapper(), CLOCK);

        assertThat(broken.config().enabled()).isFalse();
    }

    @Test
    @DisplayName("VAPID 키가 없으면 푸시를 끄고(설정 enabled=false) 알림 사건이 와도 아무것도 보내지 않는다")
    void disabledWithoutKeys() {
        WebPushService off = new WebPushService(repo, new PushProperties("", "", null), new ObjectMapper(), CLOCK);

        off.onNotificationCreated(event());

        assertThat(off.config().enabled()).isFalse();
        assertThat(off.config().publicKey()).isNull();
        verify(repo, never()).findByUserIdIn(any());
        assertThat(enabled.config().enabled()).isTrue();
    }
}
