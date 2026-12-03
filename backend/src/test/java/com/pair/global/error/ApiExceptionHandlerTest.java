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
    }
}
