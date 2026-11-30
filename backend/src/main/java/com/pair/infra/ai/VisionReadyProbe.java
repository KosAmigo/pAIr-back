package com.pair.infra.ai;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

import org.springframework.stereotype.Component;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pair.global.config.VisionProperties;

/** 추론 서버 /readyz 를 한 번 확인한다: 200 이고 modelsLoaded·gpu 가 모두 true 일 때만 준비됨. 키는 헤더로만 보낸다 */
@Component
public class VisionReadyProbe {
    private static final Duration TIMEOUT = Duration.ofSeconds(3);

    private final VisionProperties props;
    private final ObjectMapper json;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(TIMEOUT).build();

    public VisionReadyProbe(VisionProperties props, ObjectMapper json) {
        this.props = props;
        this.json = json;
    }

    public boolean isReady(String baseUrl) {
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl.replaceAll("/+$", "") + "/readyz")).timeout(TIMEOUT)
                    .header("Authorization", "Bearer " + props.inferenceKey()).GET().build();
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) return false;
            JsonNode body = json.readTree(response.body());
            return body.path("modelsLoaded").asBoolean(false) && body.path("gpu").asBoolean(false);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        } catch (Exception e) {
            return false;
        }
    }
}
