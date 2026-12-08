package com.pair.domain.exam;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

import java.lang.management.ManagementFactory;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.LongAdder;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.lang.NonNull;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.web.socket.BinaryMessage;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.adapter.NativeWebSocketSession;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.handler.AbstractWebSocketHandler;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pair.domain.exam.service.AttemptSubmitService;
import com.pair.domain.exam.service.RelayAuthService;
import com.pair.domain.exam.service.RelayLimitService;

/**
 * 휴대폰 프레임 중계 부하 측정. 평소 빌드에는 돌지 않고 환경변수 RELAY_LOAD=1 일 때만 돈다.
 * 실행: RELAY_LOAD=1 ./gradlew test --tests '*ProctorRelayLoadTest'  결과: build/relay-load-report.txt
 * 서버와 클라이언트가 한 JVM 에 있어 CPU·메모리 수치에는 가짜 클라이언트 몫도 들어 있다(실제보다 크게 나온다).
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("examtest")
@TestPropertySource(properties = "spring.datasource.url=jdbc:h2:mem:relayload;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1")
@Tag("slow")
@EnabledIfEnvironmentVariable(named = "RELAY_LOAD", matches = "1")
class ProctorRelayLoadTest {

    private static final int PAIRS = RelayLimitService.MAX_PHONES - 10;
    private static final int FRAME_BYTES = 15_000;
    private static final int RUN_SECONDS = 20;
    private static final Path REPORT = Path.of("build", "relay-load-report.txt");

    @LocalServerPort int port;
    @Autowired ObjectMapper json;
    @MockitoBean RelayAuthService authorizer;
    @MockitoBean AttemptSubmitService attempts;
    @MockitoBean org.springframework.mail.javamail.JavaMailSender mail;

    private final List<Peer> open = new ArrayList<>();
    private final StringBuilder report = new StringBuilder();

    /** 받은 글을 모으고, PC 쪽에서는 받은 프레임의 지연(보낸 시각을 프레임에 심어 둔다)을 잰다 */
    static class Peer extends AbstractWebSocketHandler {
        static final LongAdder RECEIVED = new LongAdder();
        static final ConcurrentLinkedQueue<Long> LATENCY_MS = new ConcurrentLinkedQueue<>();
        final BlockingQueue<String> texts = new LinkedBlockingQueue<>();
        volatile WebSocketSession session;
        volatile boolean closed;
        volatile CloseStatus closeStatus;
        volatile long closedAtMs;

        @Override public void afterConnectionEstablished(@NonNull WebSocketSession s) {
            session = s;
            // 컨테이너 기본(8KB)이 프레임(15KB)보다 작아서 PC 쪽 받기 한도를 올린다
            if (s instanceof NativeWebSocketSession ns) ns.getNativeSession(jakarta.websocket.Session.class).setMaxBinaryMessageBufferSize(65_536);
        }
        @Override protected void handleTextMessage(@NonNull WebSocketSession s, @NonNull TextMessage m) { texts.add(m.getPayload()); }
        @Override protected void handleBinaryMessage(@NonNull WebSocketSession s, @NonNull BinaryMessage m) {
            long sentNanos = m.getPayload().getLong(4);
            LATENCY_MS.add(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - sentNanos));
            RECEIVED.increment();
        }
        @Override public void afterConnectionClosed(@NonNull WebSocketSession s, @NonNull CloseStatus st) {
            closeStatus = st;
            closedAtMs = System.currentTimeMillis();
            closed = true;
        }
    }

    private record Couple(Peer pc, Peer phone) {}

    private Peer connect() throws Exception {
        Peer p = new Peer();
        new StandardWebSocketClient().execute(p, new org.springframework.web.socket.WebSocketHttpHeaders(),
                URI.create("ws://localhost:" + port + "/ws/proctor")).get(10, TimeUnit.SECONDS);
        open.add(p);
        return p;
    }

    private JsonNode waitFor(Peer p, String type) throws Exception {
        for (int i = 0; i < 50; i++) {
            String text = p.texts.poll(2, TimeUnit.SECONDS);
            if (text == null) break;
            JsonNode node = json.readTree(text);
            if (type.equals(node.path("type").asText())) return node;
        }
        throw new AssertionError(type + " 메시지를 받지 못했습니다");
    }

    private static String token(int n) {
        return String.format("%043d", n).replace('0', 'A');
    }

    private Peer helloPc(int n) throws Exception {
        Peer pc = connect();
        pc.session.sendMessage(new TextMessage("{\"type\":\"hello-pc\",\"invite\":\"" + token(n) + "\"}"));
        return pc;
    }

    private Couple pair(int n) throws Exception {
        Peer pc = helloPc(n);
        String code = waitFor(pc, "paired").get("pairCode").asText();
        Peer phone = connect();
        phone.session.sendMessage(new TextMessage("{\"type\":\"hello-phone\",\"pairCode\":\"" + code + "\"}"));
        waitFor(phone, "phone-joined");
        return new Couple(pc, phone);
    }

    private static byte[] frame() {
        byte[] f = new byte[FRAME_BYTES];
        f[0] = (byte) 0xFF;
        f[1] = (byte) 0xD8;
        f[2] = (byte) 0xFF;
        return f;
    }

    /** 모든 휴대폰이 초당 fps 장씩 RUN_SECONDS 초 동안 프레임을 보낸다. 보낸 장수를 돌려준다 */
    private long sendFrames(List<Couple> couples, int fps, String label) throws Exception {
        Peer.RECEIVED.reset();
        Peer.LATENCY_MS.clear();
        System.gc();
        long heapBefore = usedHeapMb();
        com.sun.management.OperatingSystemMXBean os = (com.sun.management.OperatingSystemMXBean) ManagementFactory.getOperatingSystemMXBean();
        long cpuBefore = os.getProcessCpuTime();
        long wallBefore = System.nanoTime();
        long startedMs = System.currentTimeMillis();
        LongAdder sent = new LongAdder();
        ScheduledExecutorService ticker = Executors.newSingleThreadScheduledExecutor();
        ticker.scheduleAtFixedRate(() -> {
            for (Couple c : couples) {
                ByteBuffer buf = ByteBuffer.wrap(frame());
                buf.putLong(4, System.nanoTime());
                try {
                    c.phone().session.sendMessage(new BinaryMessage(buf));
                    sent.increment();
                } catch (Exception ignored) {
                    // 연결이 끊긴 휴대폰은 보내지 못한 것으로 센다
                }
            }
        }, 0, 1000 / fps, TimeUnit.MILLISECONDS);
        Thread.sleep(RUN_SECONDS * 1000L);
        ticker.shutdown(); // 보내는 도중에 끊으면(interrupt) 그 연결이 닫혀 결과가 흐려지므로 끝날 때까지 기다린다
        ticker.awaitTermination(10, TimeUnit.SECONDS);
        Thread.sleep(2000); // 마지막 프레임이 도착할 시간
        double cpuPercent = 100.0 * (os.getProcessCpuTime() - cpuBefore)
                / ((System.nanoTime() - wallBefore) * (double) Runtime.getRuntime().availableProcessors());
        List<Long> sorted = new ArrayList<>(Peer.LATENCY_MS);
        sorted.sort(Long::compare);
        long delivered = Peer.RECEIVED.sum();
        List<Couple> dropped = couples.stream().filter(c -> c.phone().closed).toList();
        long closedPhones = dropped.size();
        report.append(String.format("[%s] 휴대폰 %d대 x 초당 %d장, %d초%n", label, couples.size(), fps, RUN_SECONDS))
                .append(String.format("  보낸 %d장, PC 도착 %d장 (%.1f%%), 끊긴 휴대폰 %d대%n", sent.sum(), delivered, 100.0 * delivered / Math.max(1, sent.sum()), closedPhones))
                .append(String.format("  지연(ms) p50 %d, p95 %d, p99 %d, 최대 %d%n", pct(sorted, 50), pct(sorted, 95), pct(sorted, 99), pct(sorted, 100)))
                .append(String.format("  힙 %dMB -> %dMB, 스레드 %d, CPU %.1f%% (전체 코어 대비, 클라이언트 포함)%n", heapBefore, usedHeapMb(),
                        ManagementFactory.getThreadMXBean().getThreadCount(), cpuPercent));
        dropped.forEach(c -> report.append(String.format("  끊긴 휴대폰: 짝 %d번, %s, 시작 %d초 뒤%n", couples.indexOf(c) + 1, c.phone().closeStatus, (c.phone().closedAtMs - startedMs) / 1000)));
        return sent.sum();
    }

    private static long pct(List<Long> sorted, int p) {
        if (sorted.isEmpty()) return -1;
        return sorted.get(Math.min(sorted.size() - 1, (int) Math.ceil(sorted.size() * p / 100.0) - 1));
    }

    private static long usedHeapMb() {
        Runtime r = Runtime.getRuntime();
        return (r.totalMemory() - r.freeMemory()) / (1024 * 1024);
    }

    /** 휴대폰 수 상한(300)과 연결 수 상한(1000)이 실제로 새 연결을 거절하는지 */
    private void checkCaps(List<Couple> couples) throws Exception {
        // 부하 중 끊긴 휴대폰이 있으면 그만큼 새 짝으로 채워 살아 있는 휴대폰을 상한(300)에 맞춘다
        int next = PAIRS + 1;
        while (couples.stream().filter(c -> !c.phone().closed).count() < RelayLimitService.MAX_PHONES) couples.add(pair(next++));

        Peer extraPc = helloPc(next);
        String code = waitFor(extraPc, "paired").get("pairCode").asText();
        Peer extraPhone = connect();
        extraPhone.session.sendMessage(new TextMessage("{\"type\":\"hello-phone\",\"pairCode\":\"" + code + "\"}"));
        JsonNode refused = waitFor(extraPhone, "error");
        report.append(String.format("[상한] 휴대폰 %d대 뒤 %d번째 휴대폰: %s%n", RelayLimitService.MAX_PHONES, RelayLimitService.MAX_PHONES + 1, refused.path("message").asText()));
        assertThat(refused.path("message").asText()).contains("연결이 많아");

        Thread.sleep(500); // 거절된 연결이 닫히며 연결 수에서 빠질 시간
        long baseline = open.stream().filter(p -> !p.closed).count();
        int idleToTry = (int) (RelayLimitService.MAX_CONNECTIONS - baseline + 30);
        List<Peer> idle = new ArrayList<>();
        for (int i = 0; i < idleToTry; i++) idle.add(connect());
        Thread.sleep(1000);
        long rejected = idle.stream().filter(p -> p.closed).count();
        long accepted = idleToTry - rejected;
        report.append(String.format("[상한] 연결 %d개를 이미 쓰는 상태에서 hello 없는 연결 %d개를 더 열었더니 %d개 받고 %d개 거절 (상한 %d)%n",
                baseline, idleToTry, accepted, rejected, RelayLimitService.MAX_CONNECTIONS));
        assertThat(baseline + accepted).isBetween((long) RelayLimitService.MAX_CONNECTIONS - 2, (long) RelayLimitService.MAX_CONNECTIONS + 2);
    }

    @Test
    void relayHoldsUpAtTheServerWideLimits() throws Exception {
        when(authorizer.authorize(anyString())).thenReturn(true);
        List<Couple> couples = new ArrayList<>();
        try {
            for (int n = 1; n <= PAIRS; n++) couples.add(pair(n));
            report.append(String.format("연결 준비: 짝 %d개 (PC %d + 휴대폰 %d)%n", PAIRS, PAIRS, PAIRS));

            sendFrames(couples, 1, "평소 속도");
            long sentFast = sendFrames(couples, RelayLimitService.MAX_FRAMES_PER_SEC - 1, "상한 근처 속도");
            assertThat(sentFast).isPositive();
            checkCaps(couples);
        } finally {
            open.forEach(p -> {
                try {
                    if (p.session != null) p.session.close();
                } catch (Exception ignored) {
                    // 이미 닫힌 연결
                }
            });
            Files.createDirectories(REPORT.getParent());
            Files.writeString(REPORT, report.toString());
        }
    }
}
