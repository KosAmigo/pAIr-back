package com.pair.infra.ai;

import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pair.global.config.RunPodProperties;

/**
 * RunPod REST API(v2, {@code https://api.runpod.io/v2/openapi.json})로 추론 서버 Pod 를 만들고·조회하고·지운다(Terminate).
 * 인증은 Bearer API 키. 키는 요청 헤더에만 쓰고 로그·예외 메시지·응답에는 절대 남기지 않는다(오류 본문의 detail 도 키를 지워서 쓴다).
 */
@Component
@Slf4j
public class RunPodClient {
    private static final int DETAIL_MAX = 200;
    static final String NO_GPU_MESSAGE = "지금 사용할 수 있는 GPU 가 없습니다. 잠시 후 다시 켜 주세요.";
    /** RunPod Pod 한 대의 필요한 정보. status 는 PROVISIONING, STARTING, RUNNING, EXITED, ERROR, TERMINATED */
    public record Pod(String id, String name, String status, Double costPerHour, String gpuName, Instant createdAt, Instant startedAt) { }

    private final RunPodProperties props;
    private final RestClient http;
    private final ObjectMapper json;

    @Autowired
    public RunPodClient(RunPodProperties props, RestClient.Builder builder, ObjectMapper json) {
        this(props, configure(props, builder, true), json);
    }

    RunPodClient(RunPodProperties props, RestClient http, ObjectMapper json) {
        this.props = props;
        this.http = http;
        this.json = json;
    }

    /** 주소·인증 헤더(키는 여기서만 쓴다)를 붙인 RestClient. 테스트는 가짜 서버에 묶은 빌더를 넘기려고 시간 제한을 끈다 */
    static RestClient configure(RunPodProperties props, RestClient.Builder builder, boolean timeouts) {
        if (timeouts) {
            SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
            factory.setConnectTimeout((int) Duration.ofSeconds(5).toMillis());
            factory.setReadTimeout((int) Duration.ofSeconds(20).toMillis());
            builder.requestFactory(factory);
        }
        return builder.baseUrl(props.baseUrl()).defaultHeader("Authorization", "Bearer " + props.apiKey()).build();
    }

    /**
     * Pod 를 만든다. GPU 종류를 설정 순서대로 시도하고, 여유가 없다는 거절(400)이면 다음 종류로 넘어간다.
     * 모두 거절되면 마지막 사유를 담아 던진다. 400 이 아닌 오류(인증·잔액·한도·연결)는 바로 던진다.
     */
    public Pod create(List<String> gpuIds, String callbackUrl) {
        RunPodException last = null;
        for (String gpu : gpuIds) {
            try {
                JsonNode body = send("Pod 생성", () -> http.post().uri("/v2/pods").contentType(MediaType.APPLICATION_JSON)
                        .body(createBody(gpu, callbackUrl)).retrieve().body(JsonNode.class));
                Pod pod = parse(body);
                log.info("RunPod Pod 생성: id={}, gpu={}", pod.id(), gpu);
                return pod;
            } catch (RunPodException e) {
                if (e.status() != 400) throw e;
                log.warn("RunPod Pod 생성 거절 (gpu={}): {}", gpu, e.logDetail());
                last = e;
            }
        }
        if (last == null) throw new RunPodException("설정된 GPU 종류가 없습니다", 0);
        throw new RunPodException(NO_GPU_MESSAGE, last.status(), "모든 GPU 종류로 Pod 를 만들지 못했습니다. 마지막 사유: " + last.logDetail());
    }

    /** Pod 조회. 없으면(404) 빈 값 */
    public Optional<Pod> get(String podId) {
        try {
            JsonNode body = send("Pod 조회", () -> http.get().uri("/v2/pods/{id}", podId).retrieve().body(JsonNode.class));
            return Optional.of(parse(body));
        } catch (RunPodException e) {
            if (e.status() == 404) return Optional.empty();
            throw e;
        }
    }

    /** 계정의 Pod 목록 (첫 페이지). 백엔드가 다시 시작한 뒤 같은 이름의 Pod 를 다시 찾을 때 쓴다 */
    public List<Pod> list() {
        JsonNode body = send("Pod 목록 조회", () -> http.get().uri("/v2/pods?limit=100").retrieve().body(JsonNode.class));
        List<Pod> pods = new ArrayList<>();
        for (JsonNode node : body.path("pods")) pods.add(parse(node));
        return pods;
    }

    /** Pod 를 완전히 지운다(Terminate). 이미 없으면(404) 성공으로 본다 */
    public void terminate(String podId) {
        try {
            send("Pod 종료", () -> {
                http.delete().uri("/v2/pods/{id}", podId).retrieve().toBodilessEntity();
                return Boolean.TRUE;
            });
            log.info("RunPod Pod 종료 요청: id={}", podId);
        } catch (RunPodException e) {
            if (e.status() != 404) throw e;
        }
    }

    private Map<String, Object> createBody(String gpuId, String callbackUrl) {
        Map<String, String> env = new LinkedHashMap<>();
        env.put("VISION_API_KEY", secretRef(props.apiKeySecretName()));
        env.put("VISION_CALLBACK_SECRET", secretRef(props.callbackSecretName()));
        env.put("VISION_CALLBACK_URL", callbackUrl);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", props.podName());
        body.put("image", props.image());
        body.put("gpu", Map.of("id", gpuId, "count", 1));
        body.put("cloud", props.cloud());
        body.put("ports", List.of("8000/http"));
        body.put("disk", props.containerDiskGb());
        // 시작 명령은 보내지 않는다: 이미지의 기본(CMD)이 pod_entry.sh 로 설치 없이 바로 서버를 띄운다
        if (!props.globalVolumeId().isEmpty()) {  // 선택: 볼륨은 모델·캐시를 둘 때만. 붙이면 Pod 가 볼륨의 데이터센터에 묶인다
            env.put("VISION_VOLUME", props.volumeMountPath());
            body.put("mounts", Map.of("global", List.of(Map.of("volumeId", props.globalVolumeId(), "path", props.volumeMountPath()))));
        }
        body.put("env", env);
        if (!props.registryAuthId().isEmpty()) body.put("registry", props.registryAuthId());
        return body;
    }

    /** RunPod Secrets 참조. 값은 RunPod 가 Pod 안에서 채우므로 백엔드는 값을 모른다 */
    static String secretRef(String name) {
        return "{{ RUNPOD_SECRET_" + name + " }}";
    }

    /** 요청 하나를 보내고 실패는 비밀 없는 RunPodException 으로 바꾼다 */
    private <T> T send(String what, Supplier<T> call) {
        try {
            T result = call.get();
            if (result == null) throw new RunPodException(what + " 응답이 비어 있습니다", 0);
            return result;
        } catch (RestClientResponseException e) {
            int status = e.getStatusCode().value();
            throw new RunPodException(screenMessage(status), status, what + " 실패 (HTTP " + status + ")" + detail(e.getResponseBodyAsString()));
        } catch (RestClientException e) {
            throw new RunPodException("RunPod 에 연결하지 못했습니다. 잠시 후 다시 시도해 주세요.", 0, what + " 중 RunPod 에 연결하지 못했습니다");
        }
    }

    /** 화면에 보일 짧은 한국어 사유. HTTP 코드와 RunPod 원문은 넣지 않는다 */
    private static String screenMessage(int status) {
        return switch (status) {
            case 400 -> "RunPod 가 요청을 받아들이지 않았습니다. 잠시 후 다시 시도해 주세요.";
            case 401, 403 -> "RunPod 인증에 실패했습니다. API 키를 확인해 주세요.";
            case 402 -> "RunPod 잔액이 부족합니다. 충전한 뒤 다시 켜 주세요.";
            case 429 -> "RunPod 요청 한도를 넘었습니다. 잠시 후 다시 시도해 주세요.";
            default -> status >= 500 ? "RunPod 서버에 문제가 있습니다. 잠시 후 다시 시도해 주세요."
                    : "RunPod 요청에 실패했습니다. 잠시 후 다시 시도해 주세요.";
        };
    }

    /** 오류 본문의 detail 만 짧게 쓴다. 키가 섞여 있으면 지운다 */
    private String detail(String body) {
        try {
            String detail = json.readTree(body).path("detail").asText("");
            if (detail.isBlank()) return "";
            if (!props.apiKey().isEmpty()) detail = detail.replace(props.apiKey(), "***");
            return ": " + (detail.length() > DETAIL_MAX ? detail.substring(0, DETAIL_MAX) : detail);
        } catch (Exception e) {
            return "";
        }
    }

    private static Pod parse(JsonNode n) {
        return new Pod(n.path("id").asText(""), n.path("name").asText(""), n.path("status").asText(""),
                n.hasNonNull("cost") ? n.path("cost").asDouble() : null,
                n.path("gpu").hasNonNull("id") ? n.path("gpu").path("id").asText() : null,
                instant(n.path("createdAt")), instant(n.path("startedAt")));
    }

    private static Instant instant(JsonNode n) {
        if (n.isMissingNode() || n.isNull()) return null;
        try {
            return Instant.parse(n.asText());
        } catch (DateTimeParseException e) {
            return null;
        }
    }
}
