package com.pair.domain.attempt;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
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
import com.pair.global.error.BadRequestException;
import com.pair.global.error.ConflictException;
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

/** 풀이 중 언어 전환(실전만): 파일 초기화, 응시가 쓰는 내용 과제 교체, 실전 복사본, 거절. 자가진단은 시작할 때 고른 언어로 간다 */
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

    /** 실전 응시: 복사본(3)이 원본(1)을 가리킨다. 기준 언어(Java) 시작 파일 하나 */
    private String live() {
        Attempt live = registry.save(Attempt.live(null, 3L, "test", Instant.now()));
        String liveId = String.valueOf(live.getId());
        store.create(new AttemptStateDto(liveId, TestTasks.SELF_DEV, "openai", "test", Instant.now(), null, null, null,
                AttemptStateDto.Status.SOLVING, List.of(), null, null), Map.of("src/Order.java", "class Order {}"));
        return liveId;
    }

    @Test
    void 자가진단_조회는_현재_언어_하나만_주고_전환은_거절한다() throws Exception {
        mvc.perform(get("/api/attempts/{id}", id).header("Authorization", bearer())).andExpect(status().isOk())
                .andExpect(jsonPath("$.language").value("java"))
                .andExpect(jsonPath("$.languages.length()").value(1));
        change(id, "python").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("자가진단은 시작할 때 고른 언어로 풉니다."));
        assertThat(store.load(id).taskId()).isEqualTo(TestTasks.SELF_DEV);
    }

    @Test
    void 실전은_언어판_전체를_고를_수_있다() {
        assertThat(attempts.languages(store.load(live()))).containsExactly("java", "python");
    }

    @Test
    void 언어를_바꾸면_쓰던_코드가_사라지고_그_언어판의_시작_파일로_바뀐다() {
        String liveId = live();
        attempts.saveFile(liveId, "src/Order.java", "// 내가 쓴 코드");

        attempts.changeLanguage(liveId, "python");

        assertThat(store.readFiles(liveId)).containsOnlyKeys("src/order.py", "test/test_order.py");
        assertThat(store.readFiles(liveId).get("src/order.py")).doesNotContain("내가 쓴");
        assertThat(store.load(liveId).taskId()).isEqualTo(PY);
        assertThat(attempts.language(store.load(liveId))).isEqualTo("python");
        assertThat(registry.find(liveId).orElseThrow().getLanguage()).isEqualTo("python");
        // 응시의 과제 행은 그대로(회차 순서·제출 상태가 이것으로 정해진다)
        assertThat(registry.find(liveId).orElseThrow().getTaskId()).isEqualTo(3L);
        assertThat(catalog.definitionCode(catalog.require(3L), "python")).isEqualTo(PY);
        assertThat(store.events(liveId)).anyMatch(e -> "language".equals(e.path("type").asText()) && "python".equals(e.path("language").asText()));
    }

    @Test
    void 같은_언어를_다시_고르면_코드를_그대로_둔다() {
        String liveId = live();
        attempts.saveFile(liveId, "src/Order.java", "// 내가 쓴 코드");
        attempts.changeLanguage(liveId, "java");
        assertThat(store.readFiles(liveId).get("src/Order.java")).isEqualTo("// 내가 쓴 코드");
    }

    @Test
    void 다시_기준_언어로_돌아올_수_있다() {
        String liveId = live();
        attempts.changeLanguage(liveId, "python");
        attempts.changeLanguage(liveId, "java");
        assertThat(store.load(liveId).taskId()).isEqualTo(TestTasks.SELF_DEV);
    }

    @Test
    void 없는_언어는_400() {
        String liveId = live();
        assertThatThrownBy(() -> attempts.changeLanguage(liveId, "cpp")).isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> attempts.changeLanguage(liveId, "ruby")).isInstanceOf(BadRequestException.class);
    }

    @Test
    void 제출한_뒤에는_409() {
        String liveId = live();
        attempts.submit(liveId);
        assertThatThrownBy(() -> attempts.changeLanguage(liveId, "python")).isInstanceOf(ConflictException.class);
    }

    @Test
    void 비개발_과제는_400() {
        Attempt biz = registry.save(Attempt.live(null, 4L, "test", Instant.now()));
        String bizId = String.valueOf(biz.getId());
        store.create(new AttemptStateDto(bizId, TestTasks.SELF_BIZ, "openai", "test", Instant.now(), null, null, null,
                AttemptStateDto.Status.SOLVING, List.of(), null, null), Map.of("작업.md", "# 기획"));
        assertThatThrownBy(() -> attempts.changeLanguage(bizId, "python")).isInstanceOf(BadRequestException.class);
    }
}
