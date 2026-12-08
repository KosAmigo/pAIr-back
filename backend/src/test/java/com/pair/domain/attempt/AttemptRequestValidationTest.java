package com.pair.domain.attempt;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import com.pair.domain.attempt.service.AttemptService;
import com.pair.domain.auth.AuthTestSupport;
import com.pair.domain.auth.dto.AuthResponse;
import com.pair.domain.auth.service.AuthService;
import com.pair.domain.task.TestTasks;
import com.pair.domain.task.repository.TaskRepository;
import com.pair.global.config.BearerIntegrationTest;
import com.pair.infra.ai.AssistantClient;

/** 응시자 화면이 보내는 요청 본문 검증: 잘못된 값은 서비스에 닿기 전에 400(입력값이 올바르지 않습니다)으로 막힌다 */
class AttemptRequestValidationTest extends BearerIntegrationTest {

    private static final String INVALID = "입력값이 올바르지 않습니다";

    @Autowired MockMvc mvc;
    @Autowired AuthService auth;
    @Autowired AttemptService attempts;
    @Autowired TaskRepository tasks;

    AuthResponse owner;
    String id;

    @BeforeEach
    void setUp() {
        TestTasks.seed(tasks);
        owner = AuthTestSupport.signup(auth, mail, "Test", UUID.randomUUID() + "@example.com");
        id = attempts.startSelf(TestTasks.SELF_DEV, owner.user().id()).id();
        org.mockito.Mockito.when(assistant.send(org.mockito.ArgumentMatchers.any()))
                .thenReturn(new AssistantClient.Reply("답", "test", 10, 20, 0, "stop", 1));
    }

    private ResultActions send(org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder req, String json) throws Exception {
        return mvc.perform(req.header("Authorization", "Bearer " + owner.token()).contentType(MediaType.APPLICATION_JSON).content(json));
    }

    private void assertInvalid(ResultActions result) throws Exception {
        result.andExpect(status().isBadRequest()).andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.startsWith(INVALID)));
    }

    @Test
    void 응시_시작은_과제_코드가_비거나_너무_길면_400이고_정상_값은_통과한다() throws Exception {
        assertInvalid(send(post("/api/attempts"), "{\"taskId\":\"  \"}"));
        assertInvalid(send(post("/api/attempts"), "{\"taskId\":\"" + "a".repeat(51) + "\"}"));
        send(post("/api/attempts"), "{\"taskId\":\"" + TestTasks.SELF_DEV + "\"}").andExpect(status().isOk());
    }

    @Test
    void 질문은_비었거나_너무_길거나_첨부가_너무_많으면_400이고_정상_질문은_통과한다() throws Exception {
        assertInvalid(send(post("/api/attempts/{id}/chat", id), "{\"message\":\"   \"}"));
        assertInvalid(send(post("/api/attempts/{id}/chat", id), "{\"message\":\"" + "가".repeat(10_001) + "\"}"));
        String refs = "{\"source\":\"ATTEMPT_FILE\",\"path\":\"a\"},".repeat(50) + "{\"source\":\"ATTEMPT_FILE\",\"path\":\"b\"}";
        assertInvalid(send(post("/api/attempts/{id}/chat", id), "{\"message\":\"질문\",\"attachments\":[" + refs + "]}"));
        assertInvalid(send(post("/api/attempts/{id}/chat", id),
                "{\"message\":\"질문\",\"attachments\":[{\"source\":\"ATTEMPT_FILE\",\"path\":\"" + "p".repeat(301) + "\"}]}"));
        assertInvalid(send(post("/api/attempts/{id}/chat/stream", id), "{\"message\":\"\"}"));
        send(post("/api/attempts/{id}/chat", id), "{\"message\":\"질문입니다\"}").andExpect(status().isOk());
    }

    @Test
    void 파일_저장은_내용이_빠지면_400이고_빈_문자열은_저장된다() throws Exception {
        assertInvalid(send(put("/api/attempts/{id}/file", id).param("path", "src/Main.java"), "{}"));
        send(put("/api/attempts/{id}/file", id).param("path", "NOTES.md"), "{\"content\":\"\"}").andExpect(status().isOk());
    }

    @Test
    void 파일_저장은_내용이_한도를_넘으면_400이다() throws Exception {
        assertInvalid(send(put("/api/attempts/{id}/file", id).param("path", "src/Main.java"),
                "{\"content\":\"" + "a".repeat(1_000_001) + "\"}"));
    }

    @Test
    void 언어_변경은_정해진_언어가_아니면_400이다() throws Exception {
        assertInvalid(send(post("/api/attempts/{id}/language", id), "{\"language\":\"ruby\"}"));
        assertInvalid(send(post("/api/attempts/{id}/language", id), "{\"language\":\"\"}"));
    }

    @Test
    void 오류_진단과_자동완성은_파일_개수_경로_위치가_틀리면_400이다() throws Exception {
        StringBuilder many = new StringBuilder("{\"files\":{");
        for (int i = 0; i <= 100; i++) many.append(i == 0 ? "" : ",").append("\"f").append(i).append(".java\":\"x\"");
        many.append("}}");
        assertInvalid(send(post("/api/attempts/{id}/diagnostics", id), many.toString()));
        assertInvalid(send(post("/api/attempts/{id}/complete", id), "{\"files\":{},\"path\":\"a.java\",\"offset\":-1}"));
        assertInvalid(send(post("/api/attempts/{id}/definition", id), "{\"files\":{},\"path\":\"" + "p".repeat(301) + "\",\"offset\":0}"));
    }

    @Test
    void 실행은_사례_이름이_비었으면_400이다() throws Exception {
        assertInvalid(send(post("/api/attempts/{id}/run", id), "{\"cases\":[\"\"]}"));
    }

    @Test
    void AI_수정_제안_결정은_action_이나_번호가_틀리면_400이다() throws Exception {
        assertInvalid(send(post("/api/attempts/{id}/edits", id), "{\"turn\":1,\"index\":0,\"action\":\"delete\"}"));
        assertInvalid(send(post("/api/attempts/{id}/edits", id), "{\"turn\":-1,\"index\":0,\"action\":\"apply\"}"));
    }

    @Test
    void 체크포인트_이름은_너무_길면_400이다() throws Exception {
        assertInvalid(send(patch("/api/checkpoints/{id}", 1), "{\"label\":\"" + "a".repeat(201) + "\"}"));
    }

    @Test
    void 후속_질문_답은_개수와_길이가_넘으면_400이다() throws Exception {
        assertInvalid(send(post("/api/attempts/{id}/followups", id), "{\"answers\":[\"" + "a".repeat(20_001) + "\"]}"));
        assertInvalid(send(post("/api/attempts/{id}/followups", id), "{\"answers\":[" + "\"a\",".repeat(20) + "\"a\"]}"));
        assertInvalid(send(post("/api/attempts/{id}/followups", id), "{\"answers\":[null]}"));
    }

    @Test
    void 문항_답은_글자가_너무_많으면_400이다() throws Exception {
        assertInvalid(send(put("/api/attempts/{id}/questions/{qid}/answer", id, 1), "{\"text\":\"" + "a".repeat(1_001) + "\"}"));
    }

    @Test
    void 별점은_1에서_5_밖이면_400이다() throws Exception {
        assertInvalid(send(post("/api/attempts/{id}/stars", id), "{\"stars\":0}"));
        assertInvalid(send(post("/api/attempts/{id}/stars", id), "{\"stars\":6}"));
    }
}
