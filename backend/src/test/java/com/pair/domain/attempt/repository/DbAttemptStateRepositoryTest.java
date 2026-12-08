package com.pair.domain.attempt.repository;

import com.pair.global.config.ExamIntegrationTest;

import com.pair.domain.attempt.entity.Attempt;
import com.pair.domain.attempt.exception.AttemptNotFoundException;
import com.pair.domain.attempt.exception.FileNotEditableException;
import com.pair.domain.attempt.dto.AttemptStateDto;
import com.pair.domain.attempt.service.AttemptRegistryService;
import com.pair.domain.attempt.dto.ChatTurnStateDto;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pair.domain.task.repository.TaskRepository;
import com.pair.domain.task.repository.TaskFileRepository;
import com.pair.domain.task.repository.TaskQuestionRepository;
import com.pair.domain.task.TestTasks;

class DbAttemptStateRepositoryTest extends ExamIntegrationTest {

    @Autowired AttemptStateRepository store;
    @Autowired AttemptRegistryService registry;
    @Autowired TaskRepository taskRecords;
    @Autowired TaskFileRepository taskFiles;
    @Autowired TaskQuestionRepository taskQuestions;
    @Autowired ObjectMapper json;

    String id;
    Instant start = Instant.now().truncatedTo(ChronoUnit.MILLIS);

    @BeforeEach
    void setUp() {
        TestTasks.seed(taskRecords, taskFiles, taskQuestions);
        Attempt r = registry.save(Attempt.self(1L, 1L, "gpt-test", start));
        id = String.valueOf(r.getId());
        store.create(new AttemptStateDto(id, TestTasks.SELF_DEV, "openai", "gpt-test", start, null, null, null,
                AttemptStateDto.Status.SOLVING, List.of(), null, null), Map.of("src/A.java", "class A {}", "README.md", "# 읽기"));
    }

    @Test
    void 후속_질문_부가_정보도_같은_순서로_저장하고_읽는다() {
        AttemptStateDto a = store.load(id);
        assertThat(a.followUpMeta()).isNull();

        var meta = List.of(new com.pair.domain.attempt.dto.FollowUpMetaDto("DECISION", 5, "AI 제안 한 문장", true),
                com.pair.domain.attempt.dto.FollowUpMetaDto.fixed("LIMIT"));
        store.save(a.withSubmitted(start.plusSeconds(1)));
        store.save(store.load(id).withFollowUps(List.of(), List.of("질문1", "질문2"), meta, start.plusSeconds(2)));

        AttemptStateDto b = store.load(id);
        assertThat(b.followUpQuestions()).containsExactly("질문1", "질문2");
        assertThat(b.followUpMeta()).isEqualTo(meta);
    }

    @Test
    void 실제_응시는_DB_저장소를_쓴다() {
        assertThat(store).isInstanceOf(DbAttemptStateRepository.class);
    }

    @Test
    void 응시_상태를_저장하고_읽는다() {
        AttemptStateDto a = store.load(id);
        assertThat(a.taskId()).isEqualTo(TestTasks.SELF_DEV);
        assertThat(a.provider()).isEqualTo("openai");
        assertThat(a.status()).isEqualTo(AttemptStateDto.Status.SOLVING);
        assertThat(a.followUpAnswers()).isEmpty();
        assertThat(a.followUpQuestions()).isNull();

        Instant t = start.plusSeconds(60);
        store.save(a.withFirstValid(t).withSubmitted(t.plusSeconds(1)));
        store.save(store.load(id).withFollowUps(List.of("답1", "답2"), List.of("질문1", "질문2"), t.plusSeconds(2)));

        AttemptStateDto b = store.load(id);
        assertThat(b.status()).isEqualTo(AttemptStateDto.Status.SCORING);
        assertThat(b.firstValidAt()).isEqualTo(t);
        assertThat(b.followUpAnswers()).containsExactly("답1", "답2");
        assertThat(b.followUpQuestions()).containsExactly("질문1", "질문2");
        assertThat(store.ids()).contains(id);

        store.save(b.withError("API 키 없음"));
        assertThat(store.load(id).error()).isEqualTo("API 키 없음");
        assertThat(store.load(id).status()).isEqualTo(AttemptStateDto.Status.ERROR);
    }

    @Test
    void 작업_파일은_있는_것만_고치고_새_파일은_규칙대로_만든다() {
        store.writeWorkspaceFile(id, "src/A.java", "class A { int x; }");
        assertThat(store.readFiles(id)).containsEntry("src/A.java", "class A { int x; }").containsKey("README.md");

        assertThatThrownBy(() -> store.writeWorkspaceFile(id, "src/없음.java", "x")).isInstanceOf(FileNotEditableException.class);
        assertThatThrownBy(() -> store.createWorkspaceFile(id, "logs/a.java")).isInstanceOf(FileNotEditableException.class);
        assertThatThrownBy(() -> store.createWorkspaceFile(id, "../a.java")).isInstanceOf(FileNotEditableException.class);

        store.createWorkspaceFile(id, "src/B.java");
        store.createWorkspaceFile(id, "src/B.java");
        assertThat(store.readFiles(id)).containsEntry("src/B.java", "");
    }

    @Test
    void 대화_턴을_요청_원문까지_저장한다() {
        Instant at = start.plusSeconds(5);
        var req = new ChatTurnStateDto.AssistantRequest("gpt-test", 1000, "low", "시스템", List.of(new ChatTurnStateDto.Message("user", "안녕")));
        store.appendTurn(id, new ChatTurnStateDto(1, "user", at, "안녕", null, null, null, null, null, null));
        store.appendTurn(id, new ChatTurnStateDto(2, "ai", at, "반가워요", "openai", "gpt-test", req, 10L, 20L, 300L));

        List<ChatTurnStateDto> turns = store.turns(id);
        assertThat(turns).hasSize(2);
        assertThat(turns.get(0).role()).isEqualTo("user");
        ChatTurnStateDto ai = turns.get(1);
        assertThat(ai.role()).isEqualTo("ai");
        assertThat(ai.text()).isEqualTo("반가워요");
        assertThat(ai.request()).isEqualTo(req);
        assertThat(ai.inputTokens()).isEqualTo(10L);
        assertThat(ai.latencyMs()).isEqualTo(300L);
    }

    @Test
    void 이벤트는_기록_순서와_이름을_그대로_돌려준다() {
        store.appendEvent(id, "start", Map.of("taskId", TestTasks.SELF_DEV));
        store.appendEvent(id, "aiEdit", Map.of("turn", 2, "index", 0, "action", "apply"));
        store.appendEvent(id, "chatEmpty", Map.of());

        List<JsonNode> events = store.events(id);
        assertThat(events).extracting(e -> e.path("type").asText()).containsExactly("start", "aiEdit", "chatEmpty");
        assertThat(events.get(1).path("turn").asInt()).isEqualTo(2);
        assertThat(events.get(0).path("at").asText()).isNotBlank();
    }

    @Test
    void 리포트는_응시당_최신_한_건() {
        assertThat(store.readReport(id)).isNull();
        store.writeReport(id, json.createObjectNode().put("total", 70));
        store.writeReport(id, json.createObjectNode().put("total", 80));
        assertThat(store.readReport(id).path("total").asInt()).isEqualTo(80);
    }

    @Test
    void 없는_응시는_AttemptNotFound() {
        assertThatThrownBy(() -> store.load("999999")).isInstanceOf(AttemptNotFoundException.class);
        assertThatThrownBy(() -> store.load("abc")).isInstanceOf(AttemptNotFoundException.class);
    }

    @Test
    void 이벤트_이름_변환() {
        assertThat(DbAttemptStateRepository.dbType("firstValid")).isEqualTo("FIRST_VALID");
        assertThat(DbAttemptStateRepository.appType("FIRST_VALID")).isEqualTo("firstValid");
        assertThat(DbAttemptStateRepository.appType(DbAttemptStateRepository.dbType("followups"))).isEqualTo("followups");
    }
}
