package com.pair.infra.ai;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pair.global.config.VisionProperties;
import com.sun.net.httpserver.HttpServer;

/** /readyz 판정: 200 이고 modelsLoaded·gpu 가 모두 true 일 때만 준비됨. 키는 Bearer 헤더로만 보낸다 (로컬 가짜 서버) */
class VisionReadyProbeTest {

    HttpServer server;
    final AtomicReference<String> auth = new AtomicReference<>();

    String serve(int status, String body) throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/readyz", ex -> {
            auth.set(ex.getRequestHeaders().getFirst("Authorization"));
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(status, bytes.length);
            ex.getResponseBody().write(bytes);
            ex.close();
        });
        server.start();
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    VisionReadyProbe probe() {
        VisionProperties props = new VisionProperties(false, null, "inference-key-value", null, null, 0, 0, 0, 0, 0, 0, 0, 0, true, 0, 0, 0, 0);
        return new VisionReadyProbe(props, new ObjectMapper());
    }

    @AfterEach
    void stop() {
        if (server != null) server.stop(0);
    }

    @Test
    @DisplayName("modelsLoaded 와 gpu 가 모두 true 면 준비됨, 키는 Bearer 로 보낸다")
    void ready() throws IOException {
        assertThat(probe().isReady(serve(200, "{\"modelsLoaded\":true,\"gpu\":true}"))).isTrue();
        assertThat(auth.get()).isEqualTo("Bearer inference-key-value");
    }

    @Test
    @DisplayName("모델 로딩 전·GPU 없음·200 이 아님·연결 실패는 준비 안 됨")
    void notReady() throws IOException {
        assertThat(probe().isReady(serve(200, "{\"modelsLoaded\":false,\"gpu\":true}"))).isFalse();
        server.stop(0);
        assertThat(probe().isReady(serve(200, "{\"modelsLoaded\":true,\"gpu\":false}"))).isFalse();
        server.stop(0);
        assertThat(probe().isReady(serve(503, "{}"))).isFalse();
        server.stop(0);
        assertThat(probe().isReady("http://127.0.0.1:1")).isFalse();
    }
}
