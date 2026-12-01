package com.pair.domain.exam.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Objects;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pair.domain.exam.dto.VisionRegisterResponse;
import com.pair.domain.exam.service.VisionSignatureService;
import com.pair.global.config.VisionProperties;
import com.pair.global.error.CodedException;
import com.pair.infra.ai.InferenceEndpoint;

/** 추론 서버 주소 등록(/internal/vision/register). 스프링 없이 컨트롤러를 직접 부른다 */
class VisionInternalControllerTest {

    static final String SECRET = "test-callback-secret";
    static final String POD_URL = "https://abc123xyz-8000.proxy.runpod.net";
    static final Instant NOW = Instant.parse("2026-11-30T03:00:00Z");
    static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    final VisionProperties props = new VisionProperties(true, "", "key", SECRET, "", 0, 0, 0, 0, 0, 0, 0, 0, true, 0, 0, 0, 0);
    final VisionSignatureService signatures = new VisionSignatureService(props, CLOCK);

    private VisionInternalController controller(InferenceEndpoint endpoint) {
        return new VisionInternalController(props, signatures, null, endpoint, new ObjectMapper());
    }

    private static String ts() {
        return Long.toString(NOW.getEpochSecond());
    }

    private static byte[] body(String url) {
        return ("{\"url\":\"" + url + "\"}").getBytes(StandardCharsets.UTF_8);
    }

    private static String sig(String secret, byte[] body) {
        return VisionSignatureService.sign(secret, ts(), body);
    }

    @Test
    @DisplayName("서명이 맞으면 주소를 바꾸고 changed 로 알린다")
    void registers() {
        InferenceEndpoint endpoint = new InferenceEndpoint(props, true, CLOCK);
        byte[] b = body(POD_URL);
        VisionRegisterResponse res = controller(endpoint).register("k1", ts(), sig(SECRET, b), b).getBody();
        assertThat(res).isEqualTo(new VisionRegisterResponse(POD_URL, true));
        assertThat(endpoint.baseUrl()).isEqualTo(POD_URL);
        assertThat(Objects.requireNonNull(controller(endpoint).register("k1", ts(), sig(SECRET, b), b).getBody()).changed()).isFalse();
    }

    @Test
    @DisplayName("서명이 틀리면 403 이고 주소는 그대로")
    void badSignature() {
        InferenceEndpoint endpoint = new InferenceEndpoint(props, true, CLOCK);
        byte[] b = body(POD_URL);
        assertCoded(() -> controller(endpoint).register("k1", ts(), sig("wrong", b), b), HttpStatus.FORBIDDEN, "BAD_SIGNATURE");
        assertThat(endpoint.baseUrl()).isEmpty();
    }

    @Test
    @DisplayName("RunPod 프록시 주소가 아니면 400 INVALID_URL, 본문을 못 읽으면 400 INVALID_REGISTRATION")
    void invalidBody() {
        InferenceEndpoint endpoint = new InferenceEndpoint(props, true, CLOCK);
        byte[] evil = body("https://evil.example.com");
        assertCoded(() -> controller(endpoint).register("k1", ts(), sig(SECRET, evil), evil), HttpStatus.BAD_REQUEST, "INVALID_URL");
        byte[] broken = "not json".getBytes(StandardCharsets.UTF_8);
        assertCoded(() -> controller(endpoint).register("k1", ts(), sig(SECRET, broken), broken), HttpStatus.BAD_REQUEST, "INVALID_REGISTRATION");
    }

    @Test
    @DisplayName("등록 기능이 꺼져 있으면 서명과 상관없이 404 REGISTRATION_DISABLED")
    void disabled() {
        InferenceEndpoint endpoint = new InferenceEndpoint(props, false, CLOCK);
        byte[] b = body(POD_URL);
        assertCoded(() -> controller(endpoint).register("k1", ts(), sig(SECRET, b), b), HttpStatus.NOT_FOUND, "REGISTRATION_DISABLED");
    }

    private static void assertCoded(Runnable call, HttpStatus status, String code) {
        assertThatThrownBy(call::run).isInstanceOfSatisfying(CodedException.class, e -> {
            assertThat(e.status()).isEqualTo(status);
            assertThat(e.code()).isEqualTo(code);
        });
    }
}
