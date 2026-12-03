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
import com.pair.domain.task.service.TaskExposureAutoService;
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
    @Autowired TaskExposureAutoService autoService;

    private final List<Long> madeTasks = new ArrayList<>();
    private final List<Long> madeSessions = new ArrayList<>();

    @BeforeEach
    void seed() {
        TestTasks.seed(taskRecords, taskFiles, taskQuestions);
    }

    @AfterEach
    void clean() {
        sessions.deleteAllById(madeSessions);
        List<Task> copies = taskRecords.findByParentTaskIdIn(madeTasks);
        taskRecords.deleteAll(copies.stream().filter(c -> c.getBaseTaskId() != null).toList());  // 언어판 복사본이 먼저
        taskRecords.deleteAll(copies.stream().filter(c -> c.getBaseTaskId() == null).toList());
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

    private Task reload(Task t) {
        return taskRecords.findById(t.getId()).orElseThrow();
    }

    @Test
    @DisplayName("자동 은퇴: 닫힌 회차의 5곳 이상 공개 과제만 언어판과 함께 숨기고 자가진단 복사본을 연다. 지난 회차 참조는 그대로")
    void retiresHighOfClosedSession() {
        Task high = code20(1, "exp-auto-high");
        Task variant = code20(2, "exp-auto-high-py");
        variant.setBaseTaskId(high.getId());
        taskRecords.save(variant);
        usedBy(5, high);
        Task warn = code20(3, "exp-auto-warn");
        usedBy(3, warn);
        Task other = code20(4, "exp-auto-other-high");  // 이 회차에는 없는 HIGH 과제: 검사하지 않는다
        usedBy(5, other);
        // 닫힌 회차에 warn 도 넣는다(여기까지 4곳이라 은퇴 아님)
        sessions.save(new ExamSession(699L, "닫힌 회차", AT.plusSeconds(86400), AT.plusSeconds(90000), false,
                List.of(high.getId(), warn.getId()), 1L, AT));

        List<Long> sessionIds = sessions.findAll().stream().filter(s -> "닫힌 회차".equals(s.getTitle())).map(ExamSession::getId).toList();
        madeSessions.addAll(sessionIds);
        assertThat(autoService.retireForSession(sessionIds.getFirst())).containsExactly("exp-auto-high");

        assertThat(reload(high).getStatus()).isEqualTo(Task.Status.HIDDEN);
        assertThat(reload(high).getUsage()).isEqualTo(Task.Usage.LIVE);
        assertThat(reload(variant).getStatus()).isEqualTo(Task.Status.HIDDEN);
        assertThat(reload(warn).getStatus()).isEqualTo(Task.Status.OPEN);
        assertThat(reload(other).getStatus()).isEqualTo(Task.Status.OPEN);
        assertThat(sessions.findTaskCompanies()).filteredOn(r -> r.getTaskId().equals(high.getId())).hasSize(6);

        Task copy = taskRecords.findByCode("exp-auto-high-self").orElseThrow();
        Task variantCopy = taskRecords.findByCode("exp-auto-high-py-self").orElseThrow();
        assertThat(copy.getUsage()).isEqualTo(Task.Usage.SELF);
        assertThat(copy.getStatus()).isEqualTo(Task.Status.OPEN);
        assertThat(copy.getParentTaskId()).isEqualTo(high.getId());
        assertThat(variantCopy.getBaseTaskId()).isEqualTo(copy.getId());
        assertThat(variantCopy.getParentTaskId()).isEqualTo(variant.getId());
        assertThat(variantCopy.getStatus()).isEqualTo(Task.Status.OPEN);
        assertThat(taskRecords.findByCode("exp-auto-warn-self")).isEmpty();
        assertThat(taskRecords.findByCode("exp-auto-other-high-self")).isEmpty();
    }

    @Test
    @DisplayName("자동 은퇴: 이미 같은 원본의 자가진단 복사본이 있으면 다시 만들지 않는다")
    void retireDoesNotDuplicateCopy() {
        Task high = code20(1, "exp-dup-high");
        usedBy(5, high);
        Task existing = taskRecords.save(new Task(BASE_ID + 50, "exp-dup-high-old", "먼저 만든 복사본", "DEV", 20, Task.Usage.SELF,
                Task.Status.OPEN, high.getId(), 1L, AT));
        madeTasks.add(existing.getId());

        autoService.retireForSession(madeSessions.getLast());

        assertThat(taskRecords.findByParentTaskIdIn(List.of(high.getId()))).extracting(Task::getCode).containsExactly("exp-dup-high-old");
    }

    @Test
    @DisplayName("은퇴한 복사본: 자가진단 목록·상세에 origin, 콘솔에는 originTaskCode, 응시자 응답에는 회사·회차 정보가 없다")
    void originShownOnRetiredCopy() throws Exception {
        Task high = code20(1, "exp-org-high");
        usedBy(5, high);
        autoService.retireForSession(madeSessions.getLast());

        String list = mvc.perform(as(get("/api/tasks"), "USER", 0)).andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.id=='exp-org-high-self')].origin").value("LIVE_RETIRED"))
                .andExpect(jsonPath("$[?(@.id=='exp-org-high')]").isEmpty())
                .andReturn().getResponse().getContentAsString();
        String detail = mvc.perform(as(get("/api/tasks/exp-org-high-self"), "USER", 0)).andExpect(status().isOk())
                .andExpect(jsonPath("$.origin").value("LIVE_RETIRED")).andExpect(jsonPath("$.id").value("exp-org-high-self"))
                .andReturn().getResponse().getContentAsString();
        assertThat(list + detail).doesNotContain("회차 61", "companyId", "\"611\"");
        mvc.perform(as(get("/api/tasks/exp-org-high"), "USER", 0)).andExpect(status().isNotFound());
        mvc.perform(as(get("/api/console/tasks"), "ADMIN", 0)).andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.id=='exp-org-high-self')].origin").value("LIVE_RETIRED"))
                .andExpect(jsonPath("$[?(@.id=='exp-org-high-self')].originTaskCode").value("exp-org-high"))
                .andExpect(jsonPath("$[?(@.id=='exp-org-high')].origin").value((Object) null));
    }

    @Test
    @DisplayName("노출 목록: 은퇴한 과제는 retired, retiredAt, selfTaskCode 가 있고, 곧 빠질(WARN) 공개 과제도 함께 나온다")
    void reportShowsRetired() throws Exception {
        usedBy(5, code20(1, "exp-rep-high"));
        usedBy(3, code20(2, "exp-rep-warn"));
        autoService.retireForSession(madeSessions.get(4));

        mvc.perform(as(get("/api/admin/tasks/exposure"), "ADMIN", 0)).andExpect(status().isOk())
                .andExpect(jsonPath("$.items[?(@.code=='exp-rep-high')].retired").value(true))
                .andExpect(jsonPath("$.items[?(@.code=='exp-rep-high')].selfTaskCode").value("exp-rep-high-self"))
                .andExpect(jsonPath("$.items[?(@.code=='exp-rep-high')].status").value("HIDDEN"))
                .andExpect(jsonPath("$.items[?(@.code=='exp-rep-high')].retiredAt").isNotEmpty())
                .andExpect(jsonPath("$.items[?(@.code=='exp-rep-warn')].retired").value(false))
                .andExpect(jsonPath("$.items[?(@.code=='exp-rep-warn')].exposure").value("WARN"))
                .andExpect(jsonPath("$.items[?(@.code=='exp-rep-warn')].selfTaskCode").value((Object) null));
        mvc.perform(as(get("/api/admin/tasks/exposure"), "MANAGER", 601)).andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("교체: 기존 숨기기로 숨겨도 그 과제가 들어간 회차는 그대로다")
    void hidingKeepsSessions() throws Exception {
        Task t = code20(1, "exp-hide");
        used(611, t);
        mvc.perform(as(post("/api/console/tasks/exp-hide/hide"), "ADMIN", 0)).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("HIDDEN"));

        assertThat(sessions.findTaskCompanies()).anyMatch(r -> r.getTaskId().equals(t.getId()) && r.getCompanyId() == 611L);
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
