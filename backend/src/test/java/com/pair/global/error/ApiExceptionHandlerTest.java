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

        @GetMapping("/missing")
        void missing() {
            throw new java.util.NoSuchElementException("없는 응시입니다: 7");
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

        @GetMapping("/biz/bad")
        void bizBad() {
            throw new BadRequestException("입력이 잘못됐습니다.");
        }

        @GetMapping("/biz/notfound")
        void bizNotFound() {
            throw new NotFoundException("TASK_NOT_FOUND", "과제를 찾을 수 없습니다.");
        }

        @GetMapping("/biz/conflict")
        void bizConflict() {
            throw new ConflictException("이미 있습니다.");
        }

        @GetMapping("/biz/forbidden")
        void bizForbidden() {
            throw new ForbiddenException("권한이 없습니다.");
        }

        @GetMapping("/biz/unauthorized")
        void bizUnauthorized() {
            throw new UnauthorizedException("로그인이 필요합니다.");
        }

        @GetMapping("/biz/coded")
        void bizCoded() {
            throw new CodedException(org.springframework.http.HttpStatus.UNPROCESSABLE_ENTITY, "LIMIT_REACHED", "한도를 넘었습니다.");
        }

        @GetMapping("/biz/credit")
        void bizCredit() {
            throw new com.pair.domain.credit.exception.InsufficientCreditException("크레딧이 모자랍니다.");
        }

        @GetMapping("/biz/limit")
        void bizLimit() {
            throw new TooManyRequestsException(90);
        }

        @GetMapping("/biz/chats")
        void bizChats() {
            throw new com.pair.domain.attempt.exception.TooManyChatsException("채팅이 너무 많습니다.", 41);
        }

        @GetMapping("/biz/runs")
        void bizRuns() {
            throw new com.pair.domain.attempt.exception.TooManyRunsException("너무 자주 실행했습니다.");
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
    @DisplayName("업무 예외: 상태는 예외가 정하고 본문은 {message, code}")
    void businessExceptionsShareOneFormat() throws Exception {
        record Case(String path, int status, String code, String message) {
        }
        for (Case c : new Case[] {
                new Case("/biz/bad", 400, "BAD_REQUEST", "입력이 잘못됐습니다."),
                new Case("/biz/notfound", 404, "TASK_NOT_FOUND", "과제를 찾을 수 없습니다."),
                new Case("/biz/conflict", 409, "CONFLICT", "이미 있습니다."),
                new Case("/biz/forbidden", 403, "FORBIDDEN", "권한이 없습니다."),
                new Case("/biz/unauthorized", 401, "UNAUTHORIZED", "로그인이 필요합니다."),
                new Case("/biz/coded", 422, "LIMIT_REACHED", "한도를 넘었습니다."),
                new Case("/biz/credit", 402, "INSUFFICIENT_CREDIT", "크레딧이 모자랍니다."),
                new Case("/biz/runs", 429, "TOO_MANY_RUNS", "너무 자주 실행했습니다.")}) {
            mvc.perform(get(c.path())).andExpect(status().is(c.status()))
                    .andExpect(jsonPath("$.code").value(c.code()))
                    .andExpect(jsonPath("$.message").value(c.message()))
                    .andExpect(jsonPath("$.errorId").doesNotExist())
                    .andExpect(header().doesNotExist("Retry-After"));
        }
    }

    @Test
    @DisplayName("429: 기다릴 시간을 아는 예외는 Retry-After 헤더를 붙인다")
    void retryAfterHeader() throws Exception {
        mvc.perform(get("/biz/limit")).andExpect(status().isTooManyRequests())
                .andExpect(header().string("Retry-After", "90"))
                .andExpect(jsonPath("$.code").value("TOO_MANY_REQUESTS"))
                .andExpect(jsonPath("$.message").value("요청이 너무 많습니다. 2분 뒤에 다시 시도해 주세요."));
        mvc.perform(get("/biz/chats")).andExpect(status().isTooManyRequests())
                .andExpect(header().string("Retry-After", "41"))
                .andExpect(jsonPath("$.code").value("TOO_MANY_CHATS"));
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
    @DisplayName("JDK 예외(IllegalState·IllegalArgument·NoSuchElement)는 내부 버그라서 500, 메시지는 숨기고 오류 번호만")
    void jdkExceptionsAreInternalErrors() throws Exception {
        for (String path : new String[] {"/closed", "/docker", "/library", "/missing"}) {
            var body = mvc.perform(get(path)).andExpect(status().isInternalServerError())
                    .andExpect(jsonPath("$.errorId").isString())
                    .andExpect(jsonPath("$.code").doesNotExist())
                    .andReturn().getResponse().getContentAsString();
            assertThat(body).contains("서버 오류가 발생했습니다")
                    .doesNotContain("응시가 끝났습니다", "docker", "/usr/bin", "UUID", "not-a-uuid", "없는 응시");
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
    @DisplayName("채팅 스트림 오류: 업무 예외는 메시지와 code, 처리하지 못한 오류(JDK 예외 포함)는 숨긴다")
    void streamErrorKeepsKnownMessagesOnly() {
        assertThat(ApiExceptionHandler.streamError(new ForbiddenException("권한이 없습니다.")))
                .containsEntry("message", "권한이 없습니다.").containsEntry("code", "FORBIDDEN").doesNotContainKey("errorId");
        assertThat(ApiExceptionHandler.streamError(new IllegalStateException("응시가 끝났습니다.")))
                .doesNotContainEntry("message", "응시가 끝났습니다.").containsKey("errorId");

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
