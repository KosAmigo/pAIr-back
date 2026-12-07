package com.pair.global.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MockMvc;

/**
 * API 명세(/v3/api-docs)가 인증 없이 열리고, 내부 API 는 빠져 있는지 본다.
 * 시스템 속성 openapi.out 이 있으면 그 경로에 openapi.json 을 쓴다 (build.gradle 의 -PopenapiOut 참고).
 */
class OpenApiIntegrationTest extends ExamIntegrationTest {

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;

    @Test
    void specIsPublicAndExcludesInternalApis() throws Exception {
        String body = mvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);

        JsonNode spec = json.readTree(body);
        JsonNode paths = spec.get("paths");
        assertThat(paths).isNotNull();
        assertThat(paths.size()).isPositive();
        paths.fieldNames().forEachRemaining(p -> assertThat(p).doesNotStartWith("/internal"));
        assertThat(spec.at("/info/title").asText()).isEqualTo("pAIr API");

        String out = System.getProperty("openapi.out");
        if (out != null && !out.isBlank()) {
            Path file = Path.of(out);
            Files.createDirectories(file.toAbsolutePath().getParent());
            Files.writeString(file, json.writerWithDefaultPrettyPrinter().writeValueAsString(spec), StandardCharsets.UTF_8);
        }
    }

    @Test
    void swaggerUiIsReachableWithoutLogin() throws Exception {
        mvc.perform(get("/swagger-ui/index.html")).andExpect(status().isOk());
    }
}
