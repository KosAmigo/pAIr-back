package com.pair.infra.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.pair.global.config.VisionProperties;

class InferenceEndpointTest {

    static final String POD_URL = "https://abc123xyz-8000.proxy.runpod.net";
    static final String OLD_URL = "https://old123xyz-8000.proxy.runpod.net";

    /** 테스트가 시각을 앞으로 돌릴 수 있는 시계 */
    static final class TestClock extends Clock {
        Instant now = Instant.parse("2026-11-30T03:00:00Z");
        void advance(Duration d) { now = now.plus(d); }
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
    }

    final TestClock clock = new TestClock();

    private static VisionProperties props(String inferenceUrl) {
        return new VisionProperties(true, inferenceUrl, "key", "secret", "", 0, 0, 0, 0, 0, 0, 0, 0, true, 0, 0, 0, 0);
    }

    private InferenceEndpoint endpoint(String configured, boolean registration) {
        return new InferenceEndpoint(props(configured), registration, clock);
    }

    @Test
    @DisplayName("등록 전에는 설정값 주소를 쓰고 끝의 / 는 뗀다")
    void fallsBackToConfiguredUrl() {
        assertThat(endpoint(OLD_URL + "/", true).baseUrl()).isEqualTo(OLD_URL);
    }

    @Test
    @DisplayName("등록하면 등록한 주소가 설정값보다 우선하고, 같은 주소를 다시 등록하면 바뀌지 않았다고 답한다")
    void registeredUrlWins() {
        InferenceEndpoint endpoint = endpoint(OLD_URL, true);
        assertThat(endpoint.register(POD_URL)).isTrue();
        assertThat(endpoint.baseUrl()).isEqualTo(POD_URL);
        assertThat(endpoint.register(POD_URL)).isFalse();
    }

    @Test
    @DisplayName("다시 알리지 않으면 TTL 뒤에 만료되어 설정값으로 돌아가고, 재등록하면 만료 시간이 새로 시작된다")
    void registrationExpires() {
        InferenceEndpoint endpoint = endpoint(OLD_URL, true);
        endpoint.register(POD_URL);
        clock.advance(InferenceEndpoint.REGISTRATION_TTL.minusSeconds(10));
        endpoint.register(POD_URL);
        clock.advance(InferenceEndpoint.REGISTRATION_TTL.minusSeconds(10));
        assertThat(endpoint.baseUrl()).isEqualTo(POD_URL);
        clock.advance(Duration.ofSeconds(11));
        assertThat(endpoint.baseUrl()).isEqualTo(OLD_URL);
        assertThat(endpoint.register(POD_URL)).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "http://abc123xyz-8000.proxy.runpod.net",
            "https://abc123xyz-8000.proxy.runpod.net/v1",
            "https://evil.example.com",
            "https://abc123xyz-8000.proxy.runpod.net.evil.com",
            "https://user@abc123xyz-8000.proxy.runpod.net",
            "https://169.254.169.254",
            ""})
    @DisplayName("RunPod 프록시 주소 형태가 아니면 거절하고 기존 주소를 유지한다")
    void rejectsNonRunPodUrls(String url) {
        InferenceEndpoint endpoint = endpoint("", true);
        endpoint.register(POD_URL);
        assertThatThrownBy(() -> endpoint.register(url)).isInstanceOf(IllegalArgumentException.class);
        assertThat(endpoint.baseUrl()).isEqualTo(POD_URL);
    }

    @Test
    @DisplayName("등록 기능이 꺼져 있으면 등록할 수 없다")
    void registrationDisabled() {
        InferenceEndpoint endpoint = endpoint("", false);
        assertThat(endpoint.registrationEnabled()).isFalse();
        assertThatThrownBy(() -> endpoint.register(POD_URL)).isInstanceOf(IllegalStateException.class);
    }
}
