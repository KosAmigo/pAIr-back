package com.pair.infra.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.pair.global.config.AiKeyProperties;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.util.concurrent.CountDownLatch;
import org.junit.jupiter.api.Test;

/** 모델 서버가 응답을 안 줄 때 호출이 끝없이 기다리지 않고 설정한 읽기 시간 안에 끊기는지 */
class SpringAiTimeoutTest {

    @Test
    void 응답이_없으면_읽기_시간_안에_끊긴다() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", ex -> {
            try {
                release.await(); // 응답을 주지 않고 붙잡는다
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                ex.close();
            }
        });
        server.start();
        try {
            AiKeyProperties keys = new AiKeyProperties("k", "k", 1, 1);
            long started = System.nanoTime();

            assertThatThrownBy(() -> SpringAi.rest(keys).baseUrl("http://127.0.0.1:" + server.getAddress().getPort()).build()
                    .get().uri("/v1/x").retrieve().body(String.class)).isInstanceOf(RuntimeException.class);

            long seconds = (System.nanoTime() - started) / 1_000_000_000L;
            assertThat(seconds).isLessThan(5);
        } finally {
            release.countDown();
            server.stop(0);
        }
    }

    @Test
    void 설정한_시간이_그대로_쓰인다() {
        AiKeyProperties keys = new AiKeyProperties("k", "k", 7, 90);

        assertThat(keys.connectTimeout().toSeconds()).isEqualTo(7);
        assertThat(keys.readTimeout().toSeconds()).isEqualTo(90);
    }
}
