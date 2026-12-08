package com.pair.domain.taskissue;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import com.jayway.jsonpath.JsonPath;

import com.pair.domain.auth.AuthTestSupport;
import com.pair.domain.auth.dto.AuthResponse;
import com.pair.domain.auth.service.AuthService;
import com.pair.domain.task.TestTasks;
import com.pair.domain.task.repository.TaskRepository;
import com.pair.global.config.BearerIntegrationTest;

class TaskIssueIntegrationTest extends BearerIntegrationTest {
    @Autowired MockMvc mvc;
    @Autowired AuthService auth;
    @Autowired JdbcTemplate jdbc;
    @Autowired TaskRepository tasks;

    private AuthResponse member;

    @BeforeEach
    void setUp() {
        TestTasks.seed(tasks);
        member = AuthTestSupport.signup(auth, mail, "건의 회원", UUID.randomUUID() + "@example.com");
    }

    @AfterEach
    void cleanUp() {
        jdbc.update("delete from task_issue_reports where user_id = ?", member.user().id());
    }

    @Test
    void 회원이_건의를_저장하고_관리자가_조회해_상태를_변경한다() throws Exception {
        mvc.perform(post("/api/task-issues")
                        .header("Authorization", "Bearer " + member.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(("{\"taskId\":\"%s\",\"category\":\"QUESTION_ERROR\",\"questionNumber\":\"2번\",\"message\":\"문제의 입력 조건이 서로 맞지 않습니다.\"}").formatted(TestTasks.SELF_DEV)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("NEW"));

        mvc.perform(get("/api/admin/task-issues").header("Authorization", "Bearer " + member.token()))
                .andExpect(status().isForbidden());

        jdbc.update("update users set role = 'ADMIN' where user_id = ?", member.user().id());
        MvcResult list = mvc.perform(get("/api/admin/task-issues").header("Authorization", "Bearer " + member.token())
                        .param("taskId", TestTasks.SELF_DEV).param("category", "QUESTION_ERROR"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.items[0].message").value("문제의 입력 조건이 서로 맞지 않습니다."))
                .andExpect(jsonPath("$.items[0].submitterEmail").exists()).andReturn();
        int issueId = JsonPath.read(list.getResponse().getContentAsString(), "$.items[0].id");

        mvc.perform(patch("/api/admin/task-issues/{issueId}/status", issueId)
                        .header("Authorization", "Bearer " + member.token())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"IN_REVIEW\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("IN_REVIEW"));
    }

    @Test
    void 언어판에서_낸_건의는_기준_과제로_모이고_언어가_표시된다() throws Exception {
        String variant = TestTasks.SELF_DEV + "-py";
        var v = new com.pair.domain.task.entity.Task(9301L, variant, "언어판", "DEV", 60, com.pair.domain.task.entity.Task.Usage.SELF,
                com.pair.domain.task.entity.Task.Status.OPEN, null, 1L, java.time.Instant.now());
        v.setContent("설명", "요구사항", "{}");
        v.setBaseTaskId(1L);
        tasks.save(v);
        try {
            mvc.perform(post("/api/task-issues").header("Authorization", "Bearer " + member.token())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(("{\"taskId\":\"%s\",\"category\":\"QUESTION_ERROR\",\"message\":\"Python 판 시작 코드가 이상합니다.\"}").formatted(variant)))
                    .andExpect(status().isOk());
            jdbc.update("update users set role = 'ADMIN' where user_id = ?", member.user().id());
            mvc.perform(get("/api/admin/task-issues").header("Authorization", "Bearer " + member.token()).param("taskId", TestTasks.SELF_DEV))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.totalElements").value(1))
                    .andExpect(jsonPath("$.items[0].taskId").value(TestTasks.SELF_DEV))
                    .andExpect(jsonPath("$.items[0].language").isNotEmpty());
        } finally {
            jdbc.update("delete from task_issue_reports where task_id = 9301");
            tasks.findByCode(variant).ifPresent(tasks::delete);
        }
    }

    private String body(String taskId, String category, String message) {
        return "{\"taskId\":\"%s\",\"category\":\"%s\",\"message\":\"%s\"}".formatted(taskId, category, message);
    }

    private int submitIssue(String category, String message) throws Exception {
        MvcResult r = mvc.perform(post("/api/task-issues").header("Authorization", "Bearer " + member.token())
                        .contentType(MediaType.APPLICATION_JSON).content(body(TestTasks.SELF_DEV, category, message)))
                .andExpect(status().isOk()).andReturn();
        return JsonPath.read(r.getResponse().getContentAsString(), "$.id");
    }

    private void makeAdmin() {
        jdbc.update("update users set role = 'ADMIN' where user_id = ?", member.user().id());
    }

    private int totalOf(String... params) throws Exception {
        var req = get("/api/admin/task-issues").header("Authorization", "Bearer " + member.token());
        for (int i = 0; i < params.length; i += 2) req.param(params[i], params[i + 1]);
        MvcResult r = mvc.perform(req).andExpect(status().isOk()).andReturn();
        return ((Number) JsonPath.read(r.getResponse().getContentAsString(), "$.totalElements")).intValue();
    }

    @Test
    void 요청_검증에_실패하면_400이다() throws Exception {
        String auth = "Bearer " + member.token();
        String[] bad = {
                body(TestTasks.SELF_DEV, "QUESTION_ERROR", ""),
                body(TestTasks.SELF_DEV, "QUESTION_ERROR", "짧음"),
                body(TestTasks.SELF_DEV, "QUESTION_ERROR", "가".repeat(2001)),
                body(TestTasks.SELF_DEV, "NO_SUCH_CATEGORY", "내용이 충분히 깁니다."),
                body("", "QUESTION_ERROR", "내용이 충분히 깁니다."),
        };
        for (String content : bad) {
            mvc.perform(post("/api/task-issues").header("Authorization", auth)
                            .contentType(MediaType.APPLICATION_JSON).content(content))
                    .andExpect(status().isBadRequest());
        }
    }

    @Test
    void 없는_과제_코드로_건의하면_404이다() throws Exception {
        mvc.perform(post("/api/task-issues").header("Authorization", "Bearer " + member.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body("no-such-task", "OTHER", "존재하지 않는 과제입니다.")))
                .andExpect(status().isNotFound());
    }

    @Test
    void 로그인하지_않으면_401이고_일반_회원은_관리자_API가_403이다() throws Exception {
        mvc.perform(post("/api/task-issues").contentType(MediaType.APPLICATION_JSON)
                        .content(body(TestTasks.SELF_DEV, "OTHER", "로그인 없이 보냅니다.")))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/admin/task-issues")).andExpect(status().isUnauthorized());

        int id = submitIssue("OTHER", "일반 회원이 낸 건의입니다.");
        mvc.perform(patch("/api/admin/task-issues/{id}/status", id)
                        .header("Authorization", "Bearer " + member.token())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"RESOLVED\"}"))
                .andExpect(status().isForbidden());
    }

    @Test
    void 관리자_목록은_분류와_상태로_거르고_내_건의만_센다() throws Exception {
        makeAdmin();
        int allBefore = totalOf("taskId", TestTasks.SELF_DEV);
        int diffBefore = totalOf("taskId", TestTasks.SELF_DEV, "category", "DIFFICULTY");
        int closedBefore = totalOf("taskId", TestTasks.SELF_DEV, "category", "DIFFICULTY", "status", "CLOSED");
        jdbc.update("update users set role = 'USER' where user_id = ?", member.user().id());

        int first = submitIssue("DIFFICULTY", "너무 어렵습니다 첫째.");
        submitIssue("DIFFICULTY", "너무 어렵습니다 둘째.");
        submitIssue("OTHER", "기타 의견입니다.");
        makeAdmin();
        mvc.perform(patch("/api/admin/task-issues/{id}/status", first)
                        .header("Authorization", "Bearer " + member.token())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"CLOSED\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CLOSED"));

        org.junit.jupiter.api.Assertions.assertEquals(allBefore + 3, totalOf("taskId", TestTasks.SELF_DEV));
        org.junit.jupiter.api.Assertions.assertEquals(diffBefore + 2, totalOf("taskId", TestTasks.SELF_DEV, "category", "DIFFICULTY"));
        org.junit.jupiter.api.Assertions.assertEquals(closedBefore + 1,
                totalOf("taskId", TestTasks.SELF_DEV, "category", "DIFFICULTY", "status", "CLOSED"));
    }

    @Test
    void 관리자_목록은_페이지로_나뉘고_최신순이며_없는_과제_코드는_빈_목록이다() throws Exception {
        submitIssue("OTHER", "페이지 테스트 첫째.");
        submitIssue("OTHER", "페이지 테스트 둘째.");
        makeAdmin();
        int total = totalOf("taskId", TestTasks.SELF_DEV);

        mvc.perform(get("/api/admin/task-issues").header("Authorization", "Bearer " + member.token())
                        .param("taskId", TestTasks.SELF_DEV).param("size", "1").param("page", "0"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].message").value("페이지 테스트 둘째."))
                .andExpect(jsonPath("$.size").value(1))
                .andExpect(jsonPath("$.totalElements").value(total))
                .andExpect(jsonPath("$.totalPages").value(total));

        mvc.perform(get("/api/admin/task-issues").header("Authorization", "Bearer " + member.token())
                        .param("taskId", "no-such-task"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(0))
                .andExpect(jsonPath("$.items.length()").value(0));

        mvc.perform(get("/api/admin/task-issues").header("Authorization", "Bearer " + member.token()).param("size", "101"))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/admin/task-issues").header("Authorization", "Bearer " + member.token()).param("page", "-1"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void 없는_건의_id의_상태를_바꾸거나_잘못된_상태를_보내면_실패한다() throws Exception {
        int id = submitIssue("OTHER", "상태 검증용 건의입니다.");
        makeAdmin();
        mvc.perform(patch("/api/admin/task-issues/{id}/status", 987654321L)
                        .header("Authorization", "Bearer " + member.token())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"RESOLVED\"}"))
                .andExpect(status().isNotFound());

        mvc.perform(patch("/api/admin/task-issues/{id}/status", id)
                        .header("Authorization", "Bearer " + member.token())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"BOGUS\"}"))
                .andExpect(status().isBadRequest());
    }
}
