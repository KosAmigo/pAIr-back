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

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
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
public class RunPodClient {
    private static final Logger log = LoggerFactory.getLogger(RunPodClient.class);
    private static final int DETAIL_MAX = 200;
    /** 추론 서버 코드 저장소(공개, 토큰 불필요). 켤 때마다 최신을 받는다 */
    static final String CODE_REPO_URL = "https://github.com/KosAmigo/pAIr-vision";
    /** 코드를 받거나 갱신한 뒤 pod_entry.sh 를 실행한다. 설치는 pod_entry→start→bootstrap 이 볼륨(VISION_VOLUME)에 한다 */
    static final String START_SCRIPT = "D=$HOME/pAIr-vision; git clone -q --depth 1 " + CODE_REPO_URL
            + " \"$D\" 2>/dev/null || git -C \"$D\" pull -q --ff-only; exec bash \"$D/tools/runpod/pod_entry.sh\"";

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
                log.warn("RunPod Pod 생성 거절 (gpu={}): {}", gpu, e.getMessage());
                last = e;
            }
        }
        if (last == null) throw new RunPodException("설정된 GPU 종류가 없습니다", 0);
        throw new RunPodException("모든 GPU 종류로 Pod 를 만들지 못했습니다. 마지막 사유: " + last.getMessage(), last.status());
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
        env.put("VISION_VOLUME", props.volumeMountPath());
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", props.podName());
        body.put("image", props.image());
        body.put("gpu", Map.of("id", gpuId, "count", 1));
        body.put("cloud", props.cloud());
        body.put("ports", List.of("8000/http"));
        body.put("disk", props.containerDiskGb());
        body.put("env", env);
        body.put("entrypoint", List.of("/bin/bash", "-c"));
        body.put("cmd", List.of(START_SCRIPT));
        body.put("mounts", Map.of("global", List.of(Map.of("volumeId", props.globalVolumeId(), "path", props.volumeMountPath()))));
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
            throw new RunPodException(what + " 실패 (HTTP " + status + ")" + detail(e.getResponseBodyAsString()), status);
        } catch (RestClientException e) {
            throw new RunPodException(what + " 중 RunPod 에 연결하지 못했습니다", 0);
        }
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
