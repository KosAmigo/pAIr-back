package com.pair.domain.attempt;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.pair.domain.attempt.dto.AttemptStateDto;
import com.pair.domain.attempt.entity.Attempt;
import com.pair.domain.attempt.repository.AttemptStateRepository;
import com.pair.domain.attempt.service.AttemptRegistryService;
import com.pair.domain.attempt.service.AttemptService;
import com.pair.domain.auth.AuthTestSupport;
import com.pair.domain.auth.dto.AuthResponse;
import com.pair.domain.auth.service.AuthService;
import com.pair.domain.task.TestTasks;
import com.pair.domain.task.entity.Task;
import com.pair.domain.task.entity.TaskFile;
import com.pair.domain.task.repository.TaskFileRepository;
import com.pair.domain.task.repository.TaskQuestionRepository;
import com.pair.domain.task.repository.TaskRepository;
import com.pair.domain.task.service.TaskCatalogService;
import com.pair.global.config.BearerIntegrationTest;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

/** 풀이 중 언어 전환: 파일 초기화, 응시가 쓰는 내용 과제 교체, 실전 복사본, 거절 */
class AttemptLanguageTest extends BearerIntegrationTest {

    private static final String PY = TestTasks.SELF_DEV + "-py";
    private static final String PY_TEST = "def test_order():\n    assert True\n";

    @Autowired MockMvc mvc;
    @Autowired AuthService auth;
    @Autowired AttemptService attempts;
    @Autowired AttemptRegistryService registry;
    @Autowired AttemptStateRepository store;
    @Autowired TaskRepository tasks;
    @Autowired TaskFileRepository files;
    @Autowired TaskQuestionRepository questions;
    @Autowired TaskCatalogService catalog;

    AuthResponse owner;
    String id;

    @BeforeEach
    void setUp() {
        TestTasks.seed(tasks, files, questions);
        Task py = new Task(92L, PY, "주문 처리 장애 원인 분석", "DEV", 60, Task.Usage.SELF, Task.Status.OPEN, null, 1L, Instant.now());
        py.setContent("설명", "요구사항", "{}");
        py.setBaseTaskId(1L);
        tasks.save(py);
        files.save(new TaskFile(92L, "src/order.py", "# python start\n", "text/plain", 15, TaskFile.VISIBLE, false));
        files.save(new TaskFile(92L, "test/test_order.py", PY_TEST, "text/plain", PY_TEST.length(), TaskFile.VISIBLE, false));
        owner = AuthTestSupport.signup(auth, mail, "Test", UUID.randomUUID() + "@example.com");
        id = attempts.startSelf(TestTasks.SELF_DEV, owner.user().id()).id();
    }

    @AfterEach
    void restore() {
        files.deleteAll(files.findAll().stream().filter(f -> f.getTaskId() == 92L).toList());
        tasks.findByCode(PY).ifPresent(tasks::delete);
        TestTasks.seed(tasks);
    }

    private String bearer() {
        return "Bearer " + owner.token();
    }

    private ResultActions change(String attemptId, String language) throws Exception {
        return mvc.perform(post("/api/attempts/{id}/language", attemptId).header("Authorization", bearer())
                .contentType(MediaType.APPLICATION_JSON).content("{\"language\":\"" + language + "\"}"));
    }

    @Test
    void 조회_응답에_현재_언어와_고를_수_있는_언어가_있다() throws Exception {
        mvc.perform(get("/api/attempts/{id}", id).header("Authorization", bearer())).andExpect(status().isOk())
                .andExpect(jsonPath("$.language").value("java"))
                .andExpect(jsonPath("$.languages[0]").value("java"))
                .andExpect(jsonPath("$.languages[1]").value("python"));
    }

    @Test
    void 언어를_바꾸면_쓰던_코드가_사라지고_그_언어판의_시작_파일로_바뀐다() throws Exception {
        String first = store.readFiles(id).keySet().iterator().next();
        attempts.saveFile(id, first, "// 내가 쓴 코드");

        change(id, "python").andExpect(status().isOk()).andExpect(jsonPath("$.taskId").value(PY))
                .andExpect(jsonPath("$.language").value("python"));

        assertThat(store.readFiles(id)).containsOnlyKeys("src/order.py", "test/test_order.py");
        assertThat(store.readFiles(id).get("src/order.py")).doesNotContain("내가 쓴");
        assertThat(store.load(id).taskId()).isEqualTo(PY);
        assertThat(registry.find(id).orElseThrow().getLanguage()).isEqualTo("python");
        assertThat(store.events(id)).anyMatch(e -> "language".equals(e.path("type").asText()) && "python".equals(e.path("language").asText()));
        mvc.perform(get("/api/attempts/{id}", id).header("Authorization", bearer()))
                .andExpect(jsonPath("$.language").value("python")).andExpect(jsonPath("$.task.id").value(PY));
    }

    @Test
    void 같은_언어를_다시_고르면_코드를_그대로_둔다() throws Exception {
        String first = store.readFiles(id).keySet().iterator().next();
        attempts.saveFile(id, first, "// 내가 쓴 코드");
        change(id, "java").andExpect(status().isOk());
        assertThat(store.readFiles(id).get(first)).isEqualTo("// 내가 쓴 코드");
    }

    @Test
    void 다시_기준_언어로_돌아올_수_있다() throws Exception {
        change(id, "python").andExpect(status().isOk());
        change(id, "java").andExpect(status().isOk()).andExpect(jsonPath("$.taskId").value(TestTasks.SELF_DEV));
        assertThat(store.load(id).taskId()).isEqualTo(TestTasks.SELF_DEV);
    }

    @Test
    void 없는_언어는_400() throws Exception {
        change(id, "cpp").andExpect(status().isBadRequest());
        change(id, "ruby").andExpect(status().isBadRequest());
    }

    @Test
    void 제출한_뒤에는_409() throws Exception {
        attempts.submit(id);
        change(id, "python").andExpect(status().isConflict());
    }

    @Test
    void 비개발_과제는_400() throws Exception {
        String biz = attempts.startSelf(TestTasks.SELF_BIZ, owner.user().id()).id();
        change(biz, "python").andExpect(status().isBadRequest());
    }

    @Test
    void 실전_복사본은_원본의_언어판을_찾는다() {
        // 실전 복사본(3)은 원본(1)을 가리킨다
        Attempt live = registry.save(Attempt.live(null, 3L, "test", Instant.now()));
        String liveId = String.valueOf(live.getId());
        store.create(new AttemptStateDto(liveId, TestTasks.SELF_DEV, "openai", "test", Instant.now(), null, null, null,
                AttemptStateDto.Status.SOLVING, List.of(), null, null), Map.of("src/Order.java", "class Order {}"));

        assertThat(attempts.languages(store.load(liveId))).containsExactly("java", "python");
        attempts.changeLanguage(liveId, "python");

        assertThat(store.load(liveId).taskId()).isEqualTo(PY);
        assertThat(store.readFiles(liveId)).containsOnlyKeys("src/order.py", "test/test_order.py");
        assertThat(registry.find(liveId).orElseThrow().getTaskId()).isEqualTo(3L);
        assertThat(catalog.definitionCode(catalog.require(3L), "python")).isEqualTo(PY);
    }
}
