package com.pair.infra.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pair.global.config.RunPodProperties;

/** RunPod REST 클라이언트: 요청 본문·인증·GPU 순서 시도·오류 정리. 가짜 서버만 쓰고 실제 RunPod 는 부르지 않는다 */
class RunPodClientTest {

    static final String KEY = "rp_SECRET_api_key_value";
    static final String POD_JSON = """
            {"id":"abc123","name":"pair-vision","status":"PROVISIONING","cost":0.69,"createdAt":"2026-12-01T00:00:00Z",
             "startedAt":null,"gpu":{"id":"NVIDIA L4","count":1}}""";

    MockRestServiceServer server;
    RunPodClient client;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        RunPodProperties props = new RunPodProperties(KEY, "https://runpod.test", "reg-auth-id", "vol-123", "/vol", List.of("GPU-A", "GPU-B"),
                null, 0, null, null, "https://cb.test/internal/vision/events", null, null, true, 60, 30_000, 10);
        client = new RunPodClient(props, RunPodClient.configure(props, builder, false), new ObjectMapper());
    }

    @Test
    @DisplayName("볼륨 ID 가 없으면 볼륨을 붙이지 않고 VISION_VOLUME 도 보내지 않는다. 시작 명령도 보내지 않는다(이미지 기본 사용)")
    void createBodyWithoutVolume() {
        RunPodProperties props = new RunPodProperties(KEY, "https://runpod.test", "", "", null, List.of("GPU-A"),
                null, 0, null, null, "https://cb.test/internal/vision/events", null, null, true, 60, 30_000, 10);
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer noVolumeServer = MockRestServiceServer.bindTo(builder).build();
        RunPodClient noVolumeClient = new RunPodClient(props, RunPodClient.configure(props, builder, false), new ObjectMapper());
        noVolumeServer.expect(requestTo("https://runpod.test/v2/pods")).andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.image").value("ghcr.io/kosamigo/pair-vision:gpu"))
                .andExpect(jsonPath("$.mounts").doesNotExist())
                .andExpect(jsonPath("$.env.VISION_VOLUME").doesNotExist())
                .andExpect(jsonPath("$.entrypoint").doesNotExist())
                .andExpect(jsonPath("$.cmd").doesNotExist())
                .andExpect(jsonPath("$.registry").doesNotExist())
                .andRespond(withStatus(HttpStatus.CREATED).contentType(MediaType.APPLICATION_JSON).body(POD_JSON));

        noVolumeClient.create(List.of("GPU-A"), "https://cb.test/internal/vision/events");

        noVolumeServer.verify();
    }

    @Test
    @DisplayName("Pod 생성 요청: 기본 이미지·GPU 1장·8000/http·디스크·Global 볼륨(있을 때)·Secrets 참조 환경 변수, 키는 헤더로만")
    void createBody() {
        server.expect(requestTo("https://runpod.test/v2/pods")).andExpect(method(HttpMethod.POST))
                .andExpect(header("Authorization", "Bearer " + KEY))
                .andExpect(jsonPath("$.image").value(RunPodProperties.DEFAULT_IMAGE))
                .andExpect(jsonPath("$.mounts.global[0].volumeId").value("vol-123"))
                .andExpect(jsonPath("$.mounts.global[0].path").value("/vol"))
                .andExpect(jsonPath("$.env.VISION_VOLUME").value("/vol"))
                .andExpect(jsonPath("$.entrypoint").doesNotExist()).andExpect(jsonPath("$.cmd").doesNotExist())
                .andExpect(jsonPath("$.gpu.id").value("GPU-A")).andExpect(jsonPath("$.gpu.count").value(1))
                .andExpect(jsonPath("$.ports[0]").value("8000/http")).andExpect(jsonPath("$.disk").value(40))
                .andExpect(jsonPath("$.registry").value("reg-auth-id"))
                .andExpect(jsonPath("$.env.VISION_API_KEY").value("{{ RUNPOD_SECRET_vision_api_key }}"))
                .andExpect(jsonPath("$.env.VISION_CALLBACK_SECRET").value("{{ RUNPOD_SECRET_vision_callback_secret }}"))
                .andExpect(jsonPath("$.env.VISION_CALLBACK_URL").value("https://cb.test/internal/vision/events"))
                .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString(KEY))))
                .andRespond(withStatus(HttpStatus.CREATED).contentType(MediaType.APPLICATION_JSON).body(POD_JSON));

        RunPodClient.Pod pod = client.create(List.of("GPU-A", "GPU-B"), "https://cb.test/internal/vision/events");

        assertThat(pod.id()).isEqualTo("abc123");
        assertThat(pod.costPerHour()).isEqualTo(0.69);
        assertThat(pod.gpuName()).isEqualTo("NVIDIA L4");
        assertThat(pod.startedAt()).isNull();
        server.verify();
    }

    @Test
    @DisplayName("GPU 는 설정 순서대로: 첫 GPU 가 거절(400)되면 다음 GPU 로 만든다")
    void fallsBackToNextGpu() {
        server.expect(requestTo("https://runpod.test/v2/pods")).andExpect(jsonPath("$.gpu.id").value("GPU-A"))
                .andRespond(withStatus(HttpStatus.BAD_REQUEST).contentType(MediaType.APPLICATION_PROBLEM_JSON)
                        .body("{\"title\":\"Bad Request\",\"status\":400,\"detail\":\"no capacity\"}"));
        server.expect(requestTo("https://runpod.test/v2/pods")).andExpect(jsonPath("$.gpu.id").value("GPU-B"))
                .andRespond(withStatus(HttpStatus.CREATED).contentType(MediaType.APPLICATION_JSON).body(POD_JSON));

        assertThat(client.create(List.of("GPU-A", "GPU-B"), "https://cb")).extracting(RunPodClient.Pod::id).isEqualTo("abc123");
        server.verify();
    }

    @Test
    @DisplayName("모든 GPU 가 거절되면 마지막 사유와 함께 실패, 인증 오류(401)는 다음 GPU 를 시도하지 않는다")
    void allRejectedAndAuthAbort() {
        server.expect(requestTo("https://runpod.test/v2/pods")).andRespond(withStatus(HttpStatus.BAD_REQUEST)
                .contentType(MediaType.APPLICATION_PROBLEM_JSON).body("{\"detail\":\"no capacity\"}"));
        server.expect(requestTo("https://runpod.test/v2/pods")).andRespond(withStatus(HttpStatus.BAD_REQUEST)
                .contentType(MediaType.APPLICATION_PROBLEM_JSON).body("{\"detail\":\"no capacity either\"}"));
        assertThatThrownBy(() -> client.create(List.of("GPU-A", "GPU-B"), "https://cb"))
                .isInstanceOf(RunPodException.class)
                .hasMessage("지금 사용할 수 있는 GPU 가 없습니다. 잠시 후 다시 켜 주세요.")
                .satisfies(e -> {
                    assertThat(e.getMessage()).doesNotContain("400").doesNotContain("no capacity");
                    assertThat(((RunPodException) e).logDetail()).contains("모든 GPU").contains("HTTP 400").contains("no capacity either");
                });

        server.reset();
        server.expect(requestTo("https://runpod.test/v2/pods")).andRespond(withStatus(HttpStatus.UNAUTHORIZED));
        assertThatThrownBy(() -> client.create(List.of("GPU-A", "GPU-B"), "https://cb"))
                .isInstanceOf(RunPodException.class).hasMessage("RunPod 인증에 실패했습니다. API 키를 확인해 주세요.")
                .satisfies(e -> assertThat(((RunPodException) e).logDetail()).contains("HTTP 401"));
        server.verify();
    }

    @Test
    @DisplayName("그 밖의 실패(잔액·한도·서버 오류)도 화면 메시지에는 HTTP 코드와 영어 원문이 없고 원문은 logDetail 에만 있다")
    void otherFailuresHaveShortKoreanMessage() {
        server.expect(requestTo("https://runpod.test/v2/pods")).andRespond(withStatus(HttpStatus.PAYMENT_REQUIRED)
                .contentType(MediaType.APPLICATION_PROBLEM_JSON).body("{\"detail\":\"insufficient balance\"}"));
        assertThatThrownBy(() -> client.create(List.of("GPU-A"), "https://cb")).isInstanceOf(RunPodException.class)
                .hasMessage("RunPod 잔액이 부족합니다. 충전한 뒤 다시 켜 주세요.")
                .satisfies(e -> assertThat(((RunPodException) e).logDetail()).contains("HTTP 402").contains("insufficient balance"));

        server.reset();
        server.expect(requestTo("https://runpod.test/v2/pods")).andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS));
        assertThatThrownBy(() -> client.create(List.of("GPU-A"), "https://cb")).isInstanceOf(RunPodException.class)
                .hasMessage("RunPod 요청 한도를 넘었습니다. 잠시 후 다시 시도해 주세요.");

        server.reset();
        server.expect(requestTo("https://runpod.test/v2/pods/abc123")).andRespond(withStatus(HttpStatus.BAD_GATEWAY)
                .contentType(MediaType.APPLICATION_PROBLEM_JSON).body("{\"detail\":\"upstream down\"}"));
        assertThatThrownBy(() -> client.get("abc123")).isInstanceOf(RunPodException.class)
                .hasMessage("RunPod 서버에 문제가 있습니다. 잠시 후 다시 시도해 주세요.")
                .satisfies(e -> assertThat(e.getMessage()).doesNotContain("502").doesNotContain("upstream"));
    }

    @Test
    @DisplayName("오류 본문에 API 키가 섞여 돌아와도 예외 메시지에는 지워진다")
    void errorDetailRedactsKey() {
        server.expect(requestTo("https://runpod.test/v2/pods/abc123")).andRespond(withStatus(HttpStatus.FORBIDDEN)
                .contentType(MediaType.APPLICATION_PROBLEM_JSON).body("{\"detail\":\"bad token " + KEY + "\"}"));
        assertThatThrownBy(() -> client.get("abc123")).isInstanceOf(RunPodException.class)
                .satisfies(e -> {
                    assertThat(e.getMessage()).doesNotContain(KEY);
                    assertThat(((RunPodException) e).logDetail()).doesNotContain(KEY).contains("***");
                });
    }

    @Test
    @DisplayName("조회: 404 는 빈 값, 목록은 pods 배열, 종료: DELETE 이고 404 도 성공")
    void getListTerminate() {
        server.expect(requestTo("https://runpod.test/v2/pods/gone")).andRespond(withStatus(HttpStatus.NOT_FOUND));
        server.expect(requestTo("https://runpod.test/v2/pods?limit=100"))
                .andRespond(withSuccess("{\"pods\":[" + POD_JSON + "],\"pagination\":{\"hasNextPage\":false}}", MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://runpod.test/v2/pods/abc123")).andExpect(method(HttpMethod.DELETE)).andRespond(withStatus(HttpStatus.NO_CONTENT));
        server.expect(requestTo("https://runpod.test/v2/pods/abc123")).andExpect(method(HttpMethod.DELETE)).andRespond(withStatus(HttpStatus.NOT_FOUND));

        assertThat(client.get("gone")).isEmpty();
        assertThat(client.list()).hasSize(1);
        client.terminate("abc123");
        client.terminate("abc123");
        server.verify();
    }
}
