package com.pair.domain.compose;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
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
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.pair.domain.exam.entity.ExamSession;
import com.pair.domain.exam.repository.ExamSessionRepository;
import com.pair.domain.task.TestTasks;
import com.pair.domain.task.entity.Task;
import com.pair.domain.task.repository.TaskFileRepository;
import com.pair.domain.task.repository.TaskQuestionRepository;
import com.pair.domain.task.repository.TaskRepository;
import com.pair.global.config.ExamIntegrationTest;
import com.pair.global.security.HeaderCurrentUserResolver;

/**
 * 빠른 구성 API. 시드 과제는 모두 60분이라, 여기서는 시드와 겹치지 않는 20분(CODE20, DOC20)과 40분(DOC40) 과제를 직접 만들어 쓴다.
 * 내 회사는 601, 다른 회사는 602·603.
 */
class SessionComposeIntegrationTest extends ExamIntegrationTest {

    private static final long BASE_ID = 9100L;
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

    private static MockHttpServletRequestBuilder manager(MockHttpServletRequestBuilder b) {
        return as(b, "MANAGER", 601);
    }

    private Task task(long n, String code, String track, int minutes, String settings) {
        Task t = new Task(BASE_ID + n, code, code + " 제목", track, minutes, Task.Usage.LIVE, Task.Status.OPEN, null, 1L, AT);
        t.setContent("설명", "요구사항", settings);
        madeTasks.add(t.getId());
        return taskRecords.save(t);
    }

    private Task code20(long n, String code, String... competencies) {
        return task(n, code, "DEV", 20, "{\"competencies\":" + json(competencies) + "}");
    }

    private Task doc20(long n, String code, String... competencies) {
        return task(n, code, "BIZ", 20, "{\"editableFile\":null,\"competencies\":" + json(competencies) + "}");
    }

    private Task doc40(long n, String code, String... competencies) {
        return task(n, code, "BIZ", 40, "{\"editableFile\":\"기획안.md\",\"competencies\":" + json(competencies) + "}");
    }

    private static String json(String[] values) {
        return "[" + String.join(",", java.util.Arrays.stream(values).map(v -> "\"" + v + "\"").toList()) + "]";
    }

    private void used(long company, String title, Task... tasks) {
        List<Long> ids = java.util.Arrays.stream(tasks).map(Task::getId).toList();
        ExamSession s = sessions.save(new ExamSession(company, title, AT.plusSeconds(86400), AT.plusSeconds(90000), false, ids, 1L, AT));
        madeSessions.add(s.getId());
    }

    private String suggest(String job, int total, String focus) {
        return "{\"job\":\"%s\",\"totalMinutes\":%d,\"focus\":\"%s\"}".formatted(job, total, focus);
    }

    private String next(String focus, int index, String... exclude) {
        return "{\"job\":\"MIX\",\"totalMinutes\":40,\"focus\":\"%s\",\"index\":%d,\"excludeTaskIds\":%s}".formatted(focus, index, json(exclude));
    }

    private org.springframework.test.web.servlet.ResultActions nextOf(MockHttpServletRequestBuilder who, String focus, int index, String... exclude)
            throws Exception {
        return mvc.perform(who.contentType(MediaType.APPLICATION_JSON).content(next(focus, index, exclude)));
    }

    @Test
    @DisplayName("옵션: 직무, 총 시간, 중점, 칸 표가 약속대로 나온다")
    void options() throws Exception {
        mvc.perform(manager(get("/api/console/session-compose/options"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.jobs[0].key").value("DEV")).andExpect(jsonPath("$.jobs[0].label").value("개발"))
                .andExpect(jsonPath("$.jobs[1].label").value("비개발")).andExpect(jsonPath("$.jobs[2].label").value("혼합"))
                .andExpect(jsonPath("$.totals[0]").value(40)).andExpect(jsonPath("$.totals[3]").value(120))
                .andExpect(jsonPath("$.focuses.length()").value(5))
                .andExpect(jsonPath("$.focuses[0].key").value("BALANCE"))
                .andExpect(jsonPath("$.focuses[0].description").value("전반적인 AI 협업 능력"))
                .andExpect(jsonPath("$.focuses[1].competencies[0]").value("control"))
                .andExpect(jsonPath("$.focuses[2].competencies[0]").value("decomposition"))
                .andExpect(jsonPath("$.slots.DEV['40'].length()").value(1))
                .andExpect(jsonPath("$.slots.DEV['120'].length()").value(3))
                .andExpect(jsonPath("$.slots.DEV['120'][0].format").value("CODE"))
                .andExpect(jsonPath("$.slots.DEV['120'][0].minutes").value(60))
                .andExpect(jsonPath("$.slots.DEV['120'][2].minutes").value(20))
                .andExpect(jsonPath("$.slots.BIZ['80'][0].format").value("DOC"))
                .andExpect(jsonPath("$.slots.BIZ['80'][1].format").value("DOC"))
                .andExpect(jsonPath("$.slots.BIZ['80'][1].minutes").value(20))
                .andExpect(jsonPath("$.slots.BIZ['120'][2].format").value("DOC"))
                .andExpect(jsonPath("$.slots.MIX['40'][0].format").value("CODE"))
                .andExpect(jsonPath("$.slots.MIX['40'][1].format").value("DOC"))
                .andExpect(jsonPath("$.slots.MIX['80'][1].format").value("DOC"))
                .andExpect(jsonPath("$.slots.MIX['80'][1].minutes").value(40))
                .andExpect(jsonPath("$.slots.MIX['120'][0].minutes").value(60));
    }

    @Test
    @DisplayName("칸마다 직무·형식·시간에 맞는 과제를 고른다. 후보가 없는 칸은 task 가 null")
    void suggestFillsSlotsByFormatAndMinutes() throws Exception {
        code20(1, "cmp-code-a");
        doc20(2, "cmp-doc-b");
        doc40(3, "cmp-doc-a");
        mvc.perform(manager(post("/api/console/session-compose/suggest")).contentType(MediaType.APPLICATION_JSON)
                        .content(suggest("MIX", 40, "BALANCE")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.slots.length()").value(2))
                .andExpect(jsonPath("$.slots[0].index").value(0))
                .andExpect(jsonPath("$.slots[0].format").value("CODE"))
                .andExpect(jsonPath("$.slots[0].task.code").value("cmp-code-a"))
                .andExpect(jsonPath("$.slots[0].task.id").value("cmp-code-a"))
                .andExpect(jsonPath("$.slots[0].task.format").value("CODE"))
                .andExpect(jsonPath("$.slots[0].task.minutes").value(20))
                .andExpect(jsonPath("$.slots[0].candidates").value(1))
                .andExpect(jsonPath("$.slots[1].task.code").value("cmp-doc-b"))
                .andExpect(jsonPath("$.slots[1].task.format").value("DOC"));
        mvc.perform(manager(post("/api/console/session-compose/suggest")).contentType(MediaType.APPLICATION_JSON)
                        .content(suggest("BIZ", 40, "BALANCE")))
                .andExpect(jsonPath("$.slots[0].task.code").value("cmp-doc-a"))
                .andExpect(jsonPath("$.slots[0].task.format").value("DOC"));
        // 80분 개발은 CODE60 + CODE20: 60분 칸은 시드의 order-deadlock-live 이고, 20분 칸은 우리 과제
        mvc.perform(manager(post("/api/console/session-compose/suggest")).contentType(MediaType.APPLICATION_JSON)
                        .content(suggest("DEV", 80, "BALANCE")))
                .andExpect(jsonPath("$.slots[0].task.code").value(TestTasks.LIVE_DEV))
                .andExpect(jsonPath("$.slots[1].task.code").value("cmp-code-a"));
        // 비개발 과제는 모두 DOC: 시드의 60분 비개발 과제가 DOC60 칸에 들어간다
        mvc.perform(manager(post("/api/console/session-compose/suggest")).contentType(MediaType.APPLICATION_JSON)
                        .content(suggest("MIX", 120, "BALANCE")))
                .andExpect(jsonPath("$.slots[0].task.code").value(TestTasks.LIVE_DEV))
                .andExpect(jsonPath("$.slots[1].format").value("DOC"))
                .andExpect(jsonPath("$.slots[1].task.code").value(TestTasks.LIVE_BIZ));
        // 비개발 80분의 두 번째 칸은 DOC20: 여기서 만든 20분 과제만 후보
        mvc.perform(manager(post("/api/console/session-compose/suggest")).contentType(MediaType.APPLICATION_JSON)
                        .content(suggest("BIZ", 80, "BALANCE")))
                .andExpect(jsonPath("$.slots[1].task.code").value("cmp-doc-b"));
    }

    @Test
    @DisplayName("후보 순서 1: 중점 역량과 겹치는 수가 많은 순. 균형은 겹침을 보지 않는다. excludeTaskIds 는 뺀다")
    void orderByCompetencyOverlapAndExclude() throws Exception {
        code20(1, "cmp-c-none");
        code20(2, "cmp-c-one", "control");
        code20(3, "cmp-c-two", "control", "delegation", "delivery");
        String url = "/api/console/session-compose/next";

        nextOf(manager(post(url)), "VERIFY", 0).andExpect(status().isOk())
                .andExpect(jsonPath("$.task.code").value("cmp-c-two")).andExpect(jsonPath("$.candidates").value(3))
                .andExpect(jsonPath("$.task.competencies.length()").value(3));
        nextOf(manager(post(url)), "VERIFY", 0, "cmp-c-two")
                .andExpect(jsonPath("$.task.code").value("cmp-c-one")).andExpect(jsonPath("$.candidates").value(2));
        nextOf(manager(post(url)), "VERIFY", 0, "cmp-c-two", "cmp-c-one")
                .andExpect(jsonPath("$.task.code").value("cmp-c-none")).andExpect(jsonPath("$.candidates").value(1));
        nextOf(manager(post(url)), "VERIFY", 0, "cmp-c-two", "cmp-c-one", "cmp-c-none")
                .andExpect(jsonPath("$.task").doesNotExist()).andExpect(jsonPath("$.candidates").value(0));
        // 분해 중점(decomposition, usage)은 아무도 겹치지 않아 모두 0 이다
        nextOf(manager(post(url)), "DECOMPOSE", 0).andExpect(jsonPath("$.candidates").value(3));
        // 완성 중점(delivery, usage)은 cmp-c-two 만 겹친다
        nextOf(manager(post(url)), "DELIVER", 0).andExpect(jsonPath("$.task.code").value("cmp-c-two"));
    }

    @Test
    @DisplayName("후보 순서 2~3: 겹침이 같으면 다른 회사 사용이 적은 순, 같으면 내 회사가 안 쓴 순")
    void orderByExposureThenMyCompany() throws Exception {
        Task fresh = code20(1, "cmp-e-fresh");
        Task mine = code20(2, "cmp-e-mine");
        Task spread = code20(3, "cmp-e-spread");
        used(601, "내 회사 회차", mine);
        used(602, "다른 회사 회차 1", spread);
        used(603, "다른 회사 회차 2", spread);
        used(603, "다른 회사 회차 3", spread);  // 같은 회사가 또 써도 회사 수는 그대로
        String url = "/api/console/session-compose/next";

        nextOf(manager(post(url)), "BALANCE", 0).andExpect(jsonPath("$.task.code").value(fresh.getCode()));
        nextOf(manager(post(url)), "BALANCE", 0, fresh.getCode())
                .andExpect(jsonPath("$.task.code").value("cmp-e-mine")).andExpect(jsonPath("$.task.usedByMyCompany").value(true))
                .andExpect(jsonPath("$.task.otherCompanyUses").value(0));
        nextOf(manager(post(url)), "BALANCE", 0, fresh.getCode(), mine.getCode())
                .andExpect(jsonPath("$.task.code").value("cmp-e-spread")).andExpect(jsonPath("$.task.otherCompanyUses").value(2))
                .andExpect(jsonPath("$.task.usedByMyCompany").value(false));
        // 겹침이 노출보다 먼저다: spread 만 중점 역량이 있으면 노출이 많아도 앞선다
        taskRecords.deleteAllById(List.of(spread.getId()));
        madeSessions.forEach(sessions::deleteById);
        madeSessions.clear();
        madeTasks.remove(spread.getId());
        Task strong = code20(4, "cmp-e-strong", "control");
        used(602, "다른 회사 회차 4", strong);
        nextOf(manager(post(url)), "VERIFY", 0).andExpect(jsonPath("$.task.code").value("cmp-e-strong"));
    }

    @Test
    @DisplayName("언어판은 기준 과제 하나로 센다: 후보에 안 나오고, 언어판을 쓴 회차도 기준 과제의 노출이다")
    void variantsFoldIntoBaseTask() throws Exception {
        Task base = code20(1, "cmp-v-base");
        Task other = code20(2, "cmp-v-other");
        Task variant = code20(3, "cmp-v-base-py");
        variant.setBaseTaskId(base.getId());
        taskRecords.save(variant);
        used(602, "언어판 회차", variant);
        used(603, "기준 회차", base);
        String url = "/api/console/session-compose/next";

        nextOf(manager(post(url)), "BALANCE", 0).andExpect(jsonPath("$.candidates").value(2))
                .andExpect(jsonPath("$.task.code").value(other.getCode()));
        nextOf(manager(post(url)), "BALANCE", 0, other.getCode())
                .andExpect(jsonPath("$.task.code").value("cmp-v-base")).andExpect(jsonPath("$.task.otherCompanyUses").value(2));
        // 우리 회사가 언어판으로 쓴 것도 기준 과제를 쓴 것이다
        used(601, "내 언어판 회차", variant);
        nextOf(manager(post(url)), "BALANCE", 0, other.getCode())
                .andExpect(jsonPath("$.task.usedByMyCompany").value(true)).andExpect(jsonPath("$.task.otherCompanyUses").value(2));
    }

    @Test
    @DisplayName("같은 seed 면 같은 결과. 칸이 서로 다른 과제를 고른다")
    void sameSeedSameResult() throws Exception {
        code20(1, "cmp-s-a");
        code20(2, "cmp-s-b");
        code20(3, "cmp-s-c");
        String body = "{\"job\":\"DEV\",\"totalMinutes\":80,\"focus\":\"BALANCE\",\"seed\":7}";
        String first = mvc.perform(manager(post("/api/console/session-compose/suggest")).contentType(MediaType.APPLICATION_JSON).content(body))
                .andReturn().getResponse().getContentAsString();
        String second = mvc.perform(manager(post("/api/console/session-compose/suggest")).contentType(MediaType.APPLICATION_JSON).content(body))
                .andReturn().getResponse().getContentAsString();
        org.assertj.core.api.Assertions.assertThat(second).isEqualTo(first);
        // next 도 같은 seed 면 suggest 가 고른 과제와 같은 첫 후보
        String picked = com.jayway.jsonpath.JsonPath.read(first, "$.slots[1].task.code");
        String nextBody = "{\"job\":\"DEV\",\"totalMinutes\":80,\"focus\":\"BALANCE\",\"index\":1,\"excludeTaskIds\":[],\"seed\":7}";
        mvc.perform(manager(post("/api/console/session-compose/next")).contentType(MediaType.APPLICATION_JSON).content(nextBody))
                .andExpect(jsonPath("$.task.code").value(picked));
    }

    @Test
    @DisplayName("회사 분리: 다른 회사 회차의 제목·회사 번호는 나가지 않고 횟수만 나간다. 관리자는 내 회사가 없어 usedByMyCompany 가 false")
    void companyIsolation() throws Exception {
        Task t = code20(1, "cmp-i-a");
        used(602, "비밀 회차 제목", t);
        used(601, "우리 회차 제목", t);
        String url = "/api/console/session-compose/next";

        String body = nextOf(manager(post(url)), "BALANCE", 0).andExpect(jsonPath("$.task.otherCompanyUses").value(1))
                .andExpect(jsonPath("$.task.usedByMyCompany").value(true))
                .andReturn().getResponse().getContentAsString();
        org.assertj.core.api.Assertions.assertThat(body).doesNotContain("비밀 회차 제목", "602", "우리 회차 제목");
        // 다른 회사 매니저(602)에게는 601 이 다른 회사
        nextOf(as(post(url), "MANAGER", 602), "BALANCE", 0).andExpect(jsonPath("$.task.otherCompanyUses").value(1))
                .andExpect(jsonPath("$.task.usedByMyCompany").value(true));
        nextOf(as(post(url), "MANAGER", 605), "BALANCE", 0).andExpect(jsonPath("$.task.otherCompanyUses").value(2))
                .andExpect(jsonPath("$.task.usedByMyCompany").value(false));
        nextOf(as(post(url), "ADMIN", 0), "BALANCE", 0).andExpect(jsonPath("$.task.otherCompanyUses").value(2))
                .andExpect(jsonPath("$.task.usedByMyCompany").value(false));
    }

    @Test
    @DisplayName("과제 목록 응답에 format, competencies, otherCompanyUses, usedByMyCompany 가 더해졌다")
    void taskListExtraFields() throws Exception {
        Task a = doc40(1, "cmp-l-doc", "control");
        doc20(2, "cmp-l-nofile");
        code20(3, "cmp-l-code");
        used(602, "남의 회차", a);
        String list = mvc.perform(manager(get("/api/console/tasks"))).andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.id=='cmp-l-doc')].format").value("DOC"))
                .andExpect(jsonPath("$[?(@.id=='cmp-l-nofile')].format").value("DOC"))
                .andExpect(jsonPath("$[?(@.id=='cmp-l-code')].format").value("CODE"))
                .andExpect(jsonPath("$[?(@.id=='cmp-l-doc')].competencies[0]").value("control"))
                .andExpect(jsonPath("$[?(@.id=='cmp-l-doc')].otherCompanyUses").value(1))
                .andExpect(jsonPath("$[?(@.id=='cmp-l-doc')].usedByMyCompany").value(false))
                .andExpect(jsonPath("$[?(@.id=='cmp-l-code')].otherCompanyUses").value(0))
                .andExpect(jsonPath("$[?(@.id=='cmp-l-doc')].title").value("cmp-l-doc 제목"))
                .andReturn().getResponse().getContentAsString();
        org.assertj.core.api.Assertions.assertThat(list).doesNotContain("남의 회차");
    }

    @Test
    @DisplayName("권한: 매니저와 관리자만. 응시자·감독관은 403, 없는 값은 400")
    void permissions() throws Exception {
        String url = "/api/console/session-compose";
        mvc.perform(as(get(url + "/options"), "ADMIN", 0)).andExpect(status().isOk());
        mvc.perform(as(get(url + "/options"), "USER", 0)).andExpect(status().isForbidden());
        mvc.perform(as(get(url + "/options"), "PROCTOR", 601)).andExpect(status().isForbidden());
        mvc.perform(as(post(url + "/suggest"), "USER", 0).contentType(MediaType.APPLICATION_JSON).content(suggest("DEV", 60, "BALANCE")))
                .andExpect(status().isForbidden());
        mvc.perform(as(post(url + "/next"), "PROCTOR", 601).contentType(MediaType.APPLICATION_JSON).content(next("BALANCE", 0)))
                .andExpect(status().isForbidden());
        mvc.perform(manager(post(url + "/suggest")).contentType(MediaType.APPLICATION_JSON).content(suggest("DEV", 50, "BALANCE")))
                .andExpect(status().isBadRequest());
        mvc.perform(manager(post(url + "/suggest")).contentType(MediaType.APPLICATION_JSON).content(suggest("XXX", 60, "BALANCE")))
                .andExpect(status().isBadRequest());
        mvc.perform(manager(post(url + "/suggest")).contentType(MediaType.APPLICATION_JSON).content(suggest("DEV", 60, "NOPE")))
                .andExpect(status().isBadRequest());
        nextOf(manager(post(url + "/next")), "BALANCE", 5).andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("회차 만들기에 focus 를 받아 저장하고 상세·목록 응답에 돌려준다. 없으면 null, 이상한 값은 400")
    void focusIsSavedOnSession() throws Exception {
        Instant start = Instant.now().plusSeconds(3600);
        String base = "\"title\": \"focus\", \"startsAt\": \"%s\", \"endsAt\": \"%s\", \"proctoring\": false, \"taskIds\": [\"%s\"]"
                .formatted(start, start.plusSeconds(3600), TestTasks.LIVE_BIZ);
        String created = mvc.perform(manager(post("/api/console/sessions")).contentType(MediaType.APPLICATION_JSON)
                        .content("{" + base + ", \"focus\": \"VERIFY\"}"))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.focus").value("VERIFY"))
                .andReturn().getResponse().getContentAsString();
        Number id = com.jayway.jsonpath.JsonPath.read(created, "$.id");
        madeSessions.add(id.longValue());
        mvc.perform(manager(get("/api/console/sessions/" + id))).andExpect(status().isOk())
                .andExpect(jsonPath("$.session.focus").value("VERIFY"));

        String plain = mvc.perform(manager(post("/api/console/sessions")).contentType(MediaType.APPLICATION_JSON).content("{" + base + "}"))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.focus").doesNotExist())
                .andReturn().getResponse().getContentAsString();
        madeSessions.add(((Number) com.jayway.jsonpath.JsonPath.read(plain, "$.id")).longValue());

        mvc.perform(manager(post("/api/console/sessions")).contentType(MediaType.APPLICATION_JSON)
                        .content("{" + base + ", \"focus\": \"NOPE\"}"))
                .andExpect(status().isBadRequest()).andExpect(content().string(containsString("중점")));
        mvc.perform(manager(get("/api/console/sessions"))).andExpect(status().isOk())
                .andExpect(content().string(not(containsString("NOPE"))));
    }
}
