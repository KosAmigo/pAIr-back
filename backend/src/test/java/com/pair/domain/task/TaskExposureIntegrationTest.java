package com.pair.domain.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.pair.domain.exam.entity.ExamSession;
import com.pair.domain.exam.repository.ExamSessionRepository;
import com.pair.domain.task.entity.Task;
import com.pair.domain.task.repository.TaskFileRepository;
import com.pair.domain.task.repository.TaskQuestionRepository;
import com.pair.domain.task.repository.TaskRepository;
import com.pair.global.config.ExamIntegrationTest;
import com.pair.global.security.HeaderCurrentUserResolver;

/** 과제 노출 단계와 관리자 교체 목록, 빠른 구성의 HIGH 제외. 내 회사는 601, 다른 회사는 611~615 */
class TaskExposureIntegrationTest extends ExamIntegrationTest {

    private static final long BASE_ID = 9300L;
    private static final Instant AT = Instant.parse("2026-11-19T00:00:00Z");

    @Autowired MockMvc mvc;
    @Autowired TaskRepository taskRecords;
    @Autowired TaskFileRepository taskFiles;
    @Autowired TaskQuestionRepository taskQuestions;
    @Autowired ExamSessionRepository sessions;

    private final List<Long> madeTasks = new ArrayList<>();
    private final List<Long> madeSessions = new ArrayList<>();

    @BeforeEach
    void seed() {
        TestTasks.seed(taskRecords, taskFiles, taskQuestions);
    }

    @AfterEach
    void clean() {
        sessions.deleteAllById(madeSessions);
        taskRecords.deleteAllById(madeTasks);
        madeSessions.clear();
        madeTasks.clear();
    }

    private static MockHttpServletRequestBuilder as(MockHttpServletRequestBuilder b, String role, long company) {
        MockHttpServletRequestBuilder r = b.header(HeaderCurrentUserResolver.USER_ID, 4).header(HeaderCurrentUserResolver.ROLE, role);
        return company == 0 ? r : r.header(HeaderCurrentUserResolver.COMPANY_ID, company);
    }

    private Task code20(long n, String code) {
        Task t = new Task(BASE_ID + n, code, code + " 제목", "DEV", 20, Task.Usage.LIVE, Task.Status.OPEN, null, 1L, AT);
        t.setContent("설명", "요구사항", "{\"competencies\":[]}");
        madeTasks.add(t.getId());
        return taskRecords.save(t);
    }

    /** 회사 company 가 task 를 회차에 넣는다 */
    private void used(long company, Task task) {
        ExamSession s = sessions.save(new ExamSession(company, "회차 " + company, AT.plusSeconds(86400), AT.plusSeconds(90000), false,
                List.of(task.getId()), 1L, AT));
        madeSessions.add(s.getId());
    }

    private void usedBy(int companies, Task task) {
        for (int i = 1; i <= companies; i++) used(610 + i, task);
    }

    private ResultActions next(long company) throws Exception {
        return mvc.perform(as(post("/api/console/session-compose/next"), "MANAGER", company).contentType(MediaType.APPLICATION_JSON)
                .content("{\"job\":\"MIX\",\"totalMinutes\":40,\"focus\":\"BALANCE\",\"index\":0,\"excludeTaskIds\":[]}"));
    }

    @Test
    @DisplayName("단계: 회사 2곳 LOW, 3곳 WARN, 4곳 WARN, 5곳 HIGH. 같은 회사가 여러 번 써도 1곳")
    void levelsInTaskList() throws Exception {
        usedBy(2, code20(1, "exp-two"));
        usedBy(3, code20(2, "exp-three"));
        usedBy(4, code20(3, "exp-four"));
        usedBy(5, code20(4, "exp-five"));
        Task same = code20(5, "exp-same");
        for (int i = 0; i < 6; i++) used(611, same);
        String list = "/api/console/tasks";

        mvc.perform(as(get(list), "MANAGER", 601)).andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.id=='exp-two')].exposure").value("LOW"))
                .andExpect(jsonPath("$[?(@.id=='exp-two')].exposureCompanies").value(2))
                .andExpect(jsonPath("$[?(@.id=='exp-three')].exposure").value("WARN"))
                .andExpect(jsonPath("$[?(@.id=='exp-four')].exposure").value("WARN"))
                .andExpect(jsonPath("$[?(@.id=='exp-five')].exposure").value("HIGH"))
                .andExpect(jsonPath("$[?(@.id=='exp-five')].exposureCompanies").value(5))
                .andExpect(jsonPath("$[?(@.id=='exp-same')].exposure").value("LOW"))
                .andExpect(jsonPath("$[?(@.id=='exp-same')].exposureCompanies").value(1));
    }

    @Test
    @DisplayName("내 회사가 쓴 것도 회사 수에 들어가고, 언어판은 기준 과제 하나로 합쳐 센다")
    void countsMyCompanyAndFoldsVariants() throws Exception {
        Task base = code20(1, "exp-base");
        Task variant = code20(2, "exp-base-py");
        variant.setBaseTaskId(base.getId());
        taskRecords.save(variant);
        used(611, base);
        used(612, variant);
        used(601, variant);

        mvc.perform(as(get("/api/console/tasks"), "MANAGER", 601))
                .andExpect(jsonPath("$[?(@.id=='exp-base')].exposure").value("WARN"))
                .andExpect(jsonPath("$[?(@.id=='exp-base')].exposureCompanies").value(3))
                .andExpect(jsonPath("$[?(@.id=='exp-base')].otherCompanyUses").value(2))
                .andExpect(jsonPath("$[?(@.id=='exp-base-py')]").isEmpty());
    }

    @Test
    @DisplayName("빠른 구성: HIGH 는 다른 후보가 있으면 고르지 않는다")
    void composeSkipsHigh() throws Exception {
        usedBy(5, code20(1, "exp-high"));
        code20(2, "exp-fresh");
        usedBy(3, code20(3, "exp-warn"));

        next(601).andExpect(status().isOk()).andExpect(jsonPath("$.task.code").value("exp-fresh"))
                .andExpect(jsonPath("$.task.exposure").value("LOW")).andExpect(jsonPath("$.task.exposureCompanies").value(0));
    }

    @Test
    @DisplayName("빠른 구성: 그 칸에 HIGH 밖에 없으면 HIGH 를 넣고 exposure 를 HIGH 로 보낸다")
    void composeFallsBackToHigh() throws Exception {
        usedBy(5, code20(1, "exp-only-high"));

        next(601).andExpect(jsonPath("$.task.code").value("exp-only-high")).andExpect(jsonPath("$.task.exposure").value("HIGH"))
                .andExpect(jsonPath("$.task.exposureCompanies").value(5)).andExpect(jsonPath("$.candidates").value(1));
        mvc.perform(as(post("/api/console/session-compose/suggest"), "MANAGER", 601).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"job\":\"DEV\",\"totalMinutes\":80,\"focus\":\"BALANCE\"}"))
                .andExpect(jsonPath("$.slots[1].task.code").value("exp-only-high")).andExpect(jsonPath("$.slots[1].task.exposure").value("HIGH"));
    }

    @Test
    @DisplayName("교체 목록: ADMIN 만(MANAGER 403). WARN·HIGH 만 회사 수 많은 순이고 freshInSlot 은 같은 칸의 LOW 공개 과제 수")
    void adminReport() throws Exception {
        usedBy(3, code20(1, "exp-r-warn"));
        usedBy(5, code20(2, "exp-r-high"));
        code20(3, "exp-r-fresh-a");
        usedBy(1, code20(4, "exp-r-fresh-b"));
        Task hiddenFresh = code20(5, "exp-r-hidden");
        hiddenFresh.changeStatus(Task.Status.HIDDEN, AT);  // 숨긴 과제는 풀에 안 센다
        taskRecords.save(hiddenFresh);
        String url = "/api/admin/tasks/exposure";

        mvc.perform(as(get(url), "MANAGER", 601)).andExpect(status().isForbidden());
        mvc.perform(as(get(url), "USER", 0)).andExpect(status().isForbidden());
        String body = mvc.perform(as(get(url), "ADMIN", 0)).andExpect(status().isOk())
                .andExpect(jsonPath("$.warnCompanies").value(3)).andExpect(jsonPath("$.highCompanies").value(5))
                .andExpect(jsonPath("$.items[?(@.code=='exp-r-high')].exposure").value("HIGH"))
                .andExpect(jsonPath("$.items[?(@.code=='exp-r-high')].exposureCompanies").value(5))
                .andExpect(jsonPath("$.items[?(@.code=='exp-r-high')].freshInSlot").value(2))
                .andExpect(jsonPath("$.items[?(@.code=='exp-r-high')].minutes").value(20))
                .andExpect(jsonPath("$.items[?(@.code=='exp-r-high')].track").value("DEV"))
                .andExpect(jsonPath("$.items[?(@.code=='exp-r-high')].format").value("CODE"))
                .andExpect(jsonPath("$.items[?(@.code=='exp-r-high')].status").value("OPEN"))
                .andExpect(jsonPath("$.items[?(@.code=='exp-r-high')].lastUsedAt").value("2026-11-19T00:00:00Z"))
                .andExpect(jsonPath("$.items[?(@.code=='exp-r-warn')].exposure").value("WARN"))
                .andExpect(jsonPath("$.items[?(@.code=='exp-r-fresh-a')]").isEmpty())
                .andReturn().getResponse().getContentAsString();
        assertThat(body.indexOf("exp-r-high")).isLessThan(body.indexOf("exp-r-warn"));
        assertThat(body).doesNotContain("회차 61", "\"companyId\"");
    }

    @Test
    @DisplayName("교체: 기존 숨기기로 숨겨도 그 과제가 들어간 회차는 그대로다")
    void hidingKeepsSessions() throws Exception {
        Task t = code20(1, "exp-hide");
        used(611, t);
        mvc.perform(as(post("/api/console/tasks/exp-hide/hide"), "ADMIN", 0)).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("HIDDEN"));

        assertThat(sessions.findTaskCompanies()).anyMatch(r -> r.getTaskId().equals(t.getId()) && r.getCompanyId() == 611L);
        mvc.perform(as(get("/api/admin/tasks/exposure"), "ADMIN", 0)).andExpect(status().isOk());
    }

    @Test
    @DisplayName("회사 관리자 응답에는 회사 수만 있고 회사 번호·회차 제목이 없다")
    void managerSeesOnlyCount() throws Exception {
        usedBy(3, code20(1, "exp-priv"));
        String body = next(601).andExpect(jsonPath("$.task.exposureCompanies").value(3)).andReturn().getResponse().getContentAsString();
        assertThat(body).doesNotContain("611", "612", "613", "회차 61");
        String list = mvc.perform(as(get("/api/console/tasks"), "MANAGER", 601)).andReturn().getResponse().getContentAsString();
        assertThat(list).doesNotContain("회차 61");
    }
}
