package com.pair.domain.task;

import com.pair.global.config.ExamIntegrationTest;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MockMvc;

import com.pair.domain.attempt.service.AttemptService;
import com.pair.domain.task.entity.TaskFile;
import com.pair.domain.task.repository.TaskFileRepository;
import com.pair.domain.task.repository.TaskQuestionRepository;
import com.pair.domain.task.entity.Task;
import com.pair.domain.task.repository.TaskRepository;

/** 응시자용 과제 목록과 상세: 자가진단(SELF)이고 숨김(HIDDEN)이 아닌 과제만 보인다 */
// 테스트 속도: 컨텍스트를 같이 쓰려고 공통 설정(ExamIntegrationTest)을 상속하도록 바꿈. 설정만 옮겼고 테스트 내용은 그대로
class TaskListApiTest extends ExamIntegrationTest {

    @Autowired MockMvc mvc;
    @Autowired TaskRepository records;
    @Autowired TaskFileRepository files;
    @Autowired TaskQuestionRepository questions;
    @Autowired AttemptService attempts;

    @BeforeEach
    void setUp() {
        // 시드는 모든 과제를 OPEN 으로 되돌린다 (다른 테스트가 상태를 바꿔 두었을 수 있다)
        TestTasks.seed(records, files, questions);
    }

    @AfterEach
    void restore() {
        records.findByCode(PYTHON_VARIANT).ifPresent(v -> {
            files.deleteAll(files.findAll().stream().filter(f -> f.getTaskId().equals(v.getId())).toList());
            records.delete(v);
        });
        TestTasks.seed(records);
    }

    private static final String PYTHON_VARIANT = TestTasks.SELF_DEV + "-python";

    /** SELF_DEV(Java)의 Python 판을 만든다 */
    private Task addPythonVariant() {
        Task v = new Task(90L, PYTHON_VARIANT, "주문 처리 장애 원인 분석", "DEV", 60, Task.Usage.SELF, Task.Status.OPEN, null, 1L, Instant.now());
        v.setContent("설명", "요구사항", "{}");
        v.setBaseTaskId(1L);
        records.save(v);
        files.save(new TaskFile(90L, "src/shop/order.py", "pass\n", "text/plain", 5, TaskFile.VISIBLE, false));
        return v;
    }

    @Test
    void 다른_언어판은_목록에서_빼고_기준_과제에_고를_언어로_담는다() throws Exception {
        addPythonVariant();
        mvc.perform(get("/api/tasks"))
                .andExpect(jsonPath("$", hasSize(2)))
                .andExpect(jsonPath("$[0].id").value(TestTasks.SELF_DEV))
                .andExpect(jsonPath("$[0].variants", hasSize(2)))
                .andExpect(jsonPath("$[0].variants[0].id").value(TestTasks.SELF_DEV))
                .andExpect(jsonPath("$[0].variants[0].language").value("java"))
                .andExpect(jsonPath("$[0].variants[1].id").value(PYTHON_VARIANT))
                .andExpect(jsonPath("$[0].variants[1].language").value("python"))
                .andExpect(jsonPath("$[1].variants", hasSize(0)));
    }

    @Test
    void 숨긴_언어판은_고를_수_없다() throws Exception {
        addPythonVariant();
        setStatus(PYTHON_VARIANT, Task.Status.HIDDEN);
        mvc.perform(get("/api/tasks")).andExpect(jsonPath("$[0].variants", hasSize(0)));
    }

    @Test
    void 기준_과제가_닫히면_언어판으로도_시작할_수_없다() {
        addPythonVariant();
        setStatus(TestTasks.SELF_DEV, Task.Status.CLOSED);
        assertThatThrownBy(() -> attempts.startSelf(PYTHON_VARIANT, 1L))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("응시할 수 없는");
    }

    private void setStatus(String code, Task.Status status) {
        Task t = records.findByCode(code).orElseThrow();
        t.changeStatus(status, Instant.now());
        records.save(t);
    }

    @Test
    void 목록은_자가진단_과제만_보여_주고_실전_복사본은_뺀다() throws Exception {
        mvc.perform(get("/api/tasks"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(2)))
                .andExpect(jsonPath("$[0].id").value(TestTasks.SELF_DEV))
                .andExpect(jsonPath("$[0].type").value("dev"))
                .andExpect(jsonPath("$[0].minutes").value(60))
                .andExpect(jsonPath("$[0].status").value("OPEN"))
                .andExpect(jsonPath("$[1].id").value(TestTasks.SELF_BIZ))
                .andExpect(content().string(not(containsString(TestTasks.LIVE_DEV))));
    }

    @Test
    void 직군으로_거를_수_있다() throws Exception {
        mvc.perform(get("/api/tasks").param("track", "biz"))
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].id").value(TestTasks.SELF_BIZ));
        mvc.perform(get("/api/tasks").param("track", "DEV"))
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].id").value(TestTasks.SELF_DEV));
    }

    @Test
    void 닫힌_과제는_목록에_보이고_숨김_과제는_뺀다() throws Exception {
        setStatus(TestTasks.SELF_BIZ, Task.Status.CLOSED);
        setStatus(TestTasks.SELF_DEV, Task.Status.HIDDEN);
        mvc.perform(get("/api/tasks"))
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].id").value(TestTasks.SELF_BIZ))
                .andExpect(jsonPath("$[0].status").value("CLOSED"));
    }

    @Test
    void 상세는_공개_과제만_주고_숨은_파일은_담지_않는다() throws Exception {
        mvc.perform(get("/api/tasks/{id}", TestTasks.SELF_DEV))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(TestTasks.SELF_DEV))
                .andExpect(jsonPath("$.title").exists())
                .andExpect(content().string(not(containsString("HiddenOrderTest"))));
    }

    @Test
    void 숨김_과제와_실전_복사본의_상세는_없는_과제로_본다() throws Exception {
        setStatus(TestTasks.SELF_DEV, Task.Status.HIDDEN);
        mvc.perform(get("/api/tasks/{id}", TestTasks.SELF_DEV)).andExpect(status().isNotFound());
        mvc.perform(get("/api/tasks/{id}", TestTasks.LIVE_DEV)).andExpect(status().isNotFound());
        mvc.perform(get("/api/tasks/{id}", "no-such-task")).andExpect(status().isNotFound());
    }
}
