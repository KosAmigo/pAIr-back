package com.pair.global.error;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import com.pair.global.security.RequestIdFilter;
import com.pair.infra.ai.AiUnavailableException;

class ApiExceptionHandlerTest {

    @RestController
    @SuppressWarnings("EmptyMethod")
    static class SampleController {
        @GetMapping("/sample")
        void get() {
        }

        @GetMapping("/broken")
        void broken() {
            throw new NullPointerException("Cannot invoke \"com.pair.domain.Secret.value()\" because jdbc:postgresql://db/pair is null");
        }

        @GetMapping("/closed")
        void closed() {
            throw new IllegalStateException("응시가 끝났습니다.");
        }

        @GetMapping("/docker")
        void docker() {
            throw new IllegalStateException("docker 를 실행하지 못했습니다 (/usr/bin/docker): Cannot run program", new java.io.IOException("x"));
        }

        @GetMapping("/library")
        void library() {
            java.util.UUID.fromString("not-a-uuid");
        }

        @GetMapping("/ai-key")
        void aiKey() {
            throw new AiUnavailableException("OpenAI API 키(spring.ai.openai.api-key, 환경 변수 OPENAI_API_KEY)가 없어 AI 어시스턴트를 호출할 수 없습니다.");
        }

        @GetMapping("/ai-user")
        void aiUser() {
            throw AiUnavailableException.forUser("AI가 답변을 끝내지 못했습니다(length). 질문을 조금 나누거나 범위를 좁혀 다시 보내 주세요.");
        }

        @PostMapping(value = "/sample", consumes = MediaType.APPLICATION_JSON_VALUE)
        void post(@SuppressWarnings("unused") @RequestBody Map<String, String> body) {
        }
    }

    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.standaloneSetup(new SampleController()).setControllerAdvice(new ApiExceptionHandler())
                .addFilters(new RequestIdFilter()).build();
    }

    @Test
    @DisplayName("없는 메서드로 부르면 500 이 아니라 405 와 Allow 헤더")
    void methodNotAllowed() throws Exception {
        mvc.perform(delete("/sample"))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(header().string("Allow", org.hamcrest.Matchers.containsString("GET")))
                .andExpect(jsonPath("$.message").value("지원하지 않는 요청 방식입니다: DELETE"));
    }

    @Test
    @DisplayName("본문 형식이 다르면 415")
    void unsupportedMediaType() throws Exception {
        mvc.perform(post("/sample").contentType(MediaType.TEXT_PLAIN).content("x"))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(jsonPath("$.message").value("요청 본문 형식이 올바르지 않습니다."));
    }

    @Test
    @DisplayName("처리하지 못한 오류(500)는 예외 메시지 대신 일반 문구와 오류 번호만")
    void unexpectedErrorHidesDetail() throws Exception {
        var body = mvc.perform(get("/broken"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.errorId").isString())
                .andReturn().getResponse().getContentAsString();
        assertThat(body).contains("서버 오류가 발생했습니다").doesNotContain("Secret", "jdbc", "NullPointer");
    }

    @Test
    @DisplayName("400: 우리 코드가 사용자에게 쓴 문구는 그대로")
    void badRequestKeepsUserMessage() throws Exception {
        mvc.perform(get("/closed")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("응시가 끝났습니다."))
                .andExpect(jsonPath("$.errorId").doesNotExist());
    }

    @Test
    @DisplayName("400: 내부 실패를 감싼 메시지(docker 경로 등)와 라이브러리 메시지는 숨기고 오류 번호만")
    void badRequestHidesInternalMessages() throws Exception {
        for (String path : new String[] {"/docker", "/library"}) {
            var body = mvc.perform(get(path)).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.errorId").isString())
                    .andReturn().getResponse().getContentAsString();
            assertThat(body).contains("요청을 처리하지 못했습니다").doesNotContain("docker", "/usr/bin", "UUID", "not-a-uuid");
        }
    }

    @Test
    @DisplayName("503: AI 실패의 내부 내용(키 이름)은 숨기고, 응시자용 안내(forUser)는 그대로")
    void aiUnavailableHidesInternals() throws Exception {
        var body = mvc.perform(get("/ai-key")).andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.errorId").isString())
                .andReturn().getResponse().getContentAsString();
        assertThat(body).contains("AI 서비스를 잠시 쓸 수 없습니다").doesNotContain("OPENAI_API_KEY", "spring.ai", "API 키");

        mvc.perform(get("/ai-user")).andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.startsWith("AI가 답변을 끝내지 못했습니다")));
    }

    @Test
    @DisplayName("오류 번호는 요청 ID 와 같아서, 그 번호로 이 요청의 로그를 모두 찾을 수 있다")
    void errorIdIsRequestId() throws Exception {
        mvc.perform(get("/broken").header(RequestIdFilter.HEADER, "nginx0request0id0000000000000001"))
                .andExpect(status().isInternalServerError())
                .andExpect(header().string(RequestIdFilter.HEADER, "nginx0request0id0000000000000001"))
                .andExpect(jsonPath("$.errorId").value("nginx0request0id0000000000000001"));
    }

    @Test
    @DisplayName("채팅 스트림 오류: 따로 처리하는 오류는 메시지를 그대로, 처리하지 못한 오류는 숨긴다")
    void streamErrorKeepsKnownMessagesOnly() {
        assertThat(ApiExceptionHandler.streamError(new IllegalStateException("응시가 끝났습니다.")))
                .containsEntry("message", "응시가 끝났습니다.").doesNotContainKey("errorId");
        assertThat(ApiExceptionHandler.streamError(new ForbiddenException("권한이 없습니다.")))
                .containsEntry("message", "권한이 없습니다.");

        var hidden = ApiExceptionHandler.streamError(new RuntimeException("connect to 10.0.0.5:8181 refused"));
        assertThat(hidden.get("message")).contains("서버 오류가 발생했습니다").doesNotContain("10.0.0.5");
        assertThat(hidden).containsKey("errorId");

        // 채팅 스트림도 HTTP 응답과 같은 기준: AI 내부 내용과 감싼 내부 실패는 숨긴다
        assertThat(ApiExceptionHandler.streamError(new AiUnavailableException("OpenAI 호출 실패: 500 Internal Server Error from api.openai.com")).get("message"))
                .contains("AI 서비스를 잠시 쓸 수 없습니다").doesNotContain("openai.com");
        assertThat(ApiExceptionHandler.streamError(AiUnavailableException.forUser("AI가 답변을 끝내지 못했습니다(length).")).get("message"))
                .startsWith("AI가 답변을 끝내지 못했습니다");
        assertThat(ApiExceptionHandler.streamError(new IllegalStateException("저장된 JSON 을 읽지 못했습니다", new RuntimeException("x"))))
                .containsKey("errorId");
    }
}
