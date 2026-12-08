package com.pair.domain.attempt;

import com.pair.global.config.BearerIntegrationTest;

import com.pair.domain.attempt.repository.AttemptStateRepository;
import com.pair.domain.attempt.service.AttemptService;
import com.pair.domain.attempt.service.EditProposalService;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.pair.domain.attempt.exception.AttemptStateException;
import com.pair.domain.attempt.exception.FileNotEditableException;
import com.pair.global.error.BadRequestException;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MockMvc;

import com.pair.infra.ai.AssistantClient;
import com.pair.infra.sandbox.CodeRunner;
import com.pair.infra.sandbox.SandboxRunner;
import com.pair.domain.credit.exception.InsufficientCreditException;
import com.pair.domain.task.entity.TaskFile;
import com.pair.domain.task.repository.TaskFileRepository;
import com.pair.domain.task.repository.TaskQuestionRepository;
import com.pair.domain.task.repository.TaskRepository;
import com.pair.domain.task.TestTasks;
import com.pair.domain.auth.service.AuthService;
import com.pair.domain.auth.AuthTestSupport;

/** 응시 쪽 방어: 읽기 전용 파일은 저장·AI 적용 모두 막고, 실행 대기열이 꽉 차면 503 */
class AttemptGuardsTest extends BearerIntegrationTest {

    @Autowired AttemptService attempts;
    @Autowired AttemptStateRepository store;
    @Autowired AuthService auth;
    @Autowired TaskRepository taskRecords;
    @Autowired TaskFileRepository taskFiles;
    @Autowired TaskQuestionRepository taskQuestions;
    @Autowired MockMvc mvc;

    String token;
    String devId;
    long userId;

    @BeforeEach
    void setUp() {
        TestTasks.seed(taskRecords, taskFiles, taskQuestions);
        var signup = AuthTestSupport.signup(auth, mail, "응시자", UUID.randomUUID() + "@pair.test");
        token = signup.token();
        userId = signup.user().id();
        devId = attempts.startSelf(TestTasks.SELF_DEV, userId).id();
    }

    private org.springframework.test.web.servlet.ResultActions save(String path, String content) throws Exception {
        return mvc.perform(put("/api/attempts/{id}/file", devId).param("path", path).header("Authorization", "Bearer " + token)
                .contentType("application/json").content("{\"content\":\"" + content + "\"}"));
    }

    @Test
    void 로그와_자료_경로는_저장할_수_없고_내용도_그대로다() throws Exception {
        String before = store.readFiles(devId).get("logs/app.log");
        assertThat(before).isNotNull();
        save("logs/app.log", "지움").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("FILE_NOT_EDITABLE"));
        assertThat(store.readFiles(devId).get("logs/app.log")).isEqualTo(before);
        // 다른 파일은 그대로 저장된다
        save("NOTES.md", "원인 메모").andExpect(status().isOk());
        assertThat(store.readFiles(devId).get("NOTES.md")).isEqualTo("원인 메모");
    }

    @Test
    void 읽기_전용_파일_목록은_규칙_경로와_과제_지정을_모두_담는다() {
        assertThat(attempts.readOnlyFiles(devId)).contains("logs/app.log").doesNotContain("NOTES.md");
        String path = "src/shop/Db.java";
        TaskFile original = taskFiles.findByTaskIdAndPath(1L, path).orElseThrow();
        taskFiles.delete(original);
        taskFiles.save(new TaskFile(1L, path, original.getContent(), original.getMimeType(), original.getSizeBytes(),
                original.getVisibility(), true));
        try {
            assertThat(attempts.readOnlyFiles(devId)).contains(path);
        } finally {
            taskFiles.delete(taskFiles.findByTaskIdAndPath(1L, path).orElseThrow());
            taskFiles.save(new TaskFile(1L, path, original.getContent(), original.getMimeType(), original.getSizeBytes(),
                    original.getVisibility(), false));
        }
    }

    @Test
    void 과제에서_읽기_전용으로_정한_파일은_저장할_수_없다() throws Exception {
        String path = "src/shop/Db.java";
        TaskFile original = taskFiles.findByTaskIdAndPath(1L, path).orElseThrow();
        taskFiles.delete(original);
        taskFiles.save(new TaskFile(1L, path, original.getContent(), original.getMimeType(), original.getSizeBytes(),
                original.getVisibility(), true));
        try {
            String before = store.readFiles(devId).get(path);
            save(path, "class Db {}").andExpect(status().isBadRequest());
            assertThat(store.readFiles(devId).get(path)).isEqualTo(before);
        } finally {
            taskFiles.delete(taskFiles.findByTaskIdAndPath(1L, path).orElseThrow());
            taskFiles.save(new TaskFile(1L, path, original.getContent(), original.getMimeType(), original.getSizeBytes(),
                    original.getVisibility(), false));
        }
    }

    @Test
    void AI_수정_제안도_읽기_전용_파일에는_적용되지_않고_적용_기록도_남지_않는다() {
        String before = store.readFiles(devId).get("logs/app.log");
        String firstLine = before.lines().findFirst().orElseThrow();
        // 실제로 적용 가능한 제안(로그 첫 줄 바꾸기)이어야 읽기 전용 검사가 막는지 확인할 수 있다
        String reply = "로그를 고쳐 보세요.\n```edit path=logs/app.log\n<<<<<<< SEARCH\n" + firstLine + "\n=======\n지운 로그\n>>>>>>> REPLACE\n```";
        assertThat(EditProposalService.apply(EditProposalService.parse(reply).getFirst(), before)).isPresent();
        when(assistant.send(any())).thenReturn(new AssistantClient.Reply(reply, "test", 10, 20, 0, "stop", 1));
        attempts.chat(devId, "로그 정리해 줘", List.of(), null);
        int aiTurn = store.turns(devId).stream().filter(t -> "ai".equals(t.role())).findFirst().orElseThrow().turn();
        int index = EditProposalService.parse(reply).getFirst().index();

        // 화면이 버튼을 막을 수 있게 적용 불가로 내려간다
        assertThat(attempts.edits(devId).get(aiTurn)).singleElement().satisfies(v -> assertThat(v.applicable()).isFalse());
        assertThatThrownBy(() -> attempts.decideEdit(devId, aiTurn, index, true)).isInstanceOf(FileNotEditableException.class)
                .hasMessageContaining("읽기 전용");
        assertThat(store.readFiles(devId).get("logs/app.log")).isEqualTo(before);
        assertThat(store.events(devId)).noneMatch(e -> "aiEdit".equals(e.path("type").asText()));
    }

    @Test
    void 사례를_골라_실행하면_고른_입력만_실행기에_가고_일부_실행은_첫_유효_결과로_세지_않는다() {
        List<TaskFile> added = new java.util.ArrayList<>();
        for (var e : java.util.Map.of("cases/sample_1.in", "1", "cases/sample_1.out", "1", "cases/sample_2.in", "2",
                "cases/sample_2.out", "2", "cases/my_1.in", "").entrySet()) {
            added.add(taskFiles.save(new TaskFile(1L, e.getKey(), e.getValue(), "text/plain", e.getValue().length(), TaskFile.VISIBLE, false)));
        }
        try {
            String id = attempts.startSelf(TestTasks.SELF_DEV, userId).id();
            store.writeWorkspaceFile(id, "cases/my_1.in", "3");
            when(runner.run(any())).thenReturn(new CodeRunner.RunResult(true, List.of(), 0, 0, List.of(), List.of(), 1));

            attempts.run(id, List.of("sample_2", "my_1"));
            var sent = org.mockito.ArgumentCaptor.forClass(java.util.Map.class);
            verify(runner).run(sent.capture());
            assertThat(new java.util.HashSet<Object>(((java.util.Map<?, ?>) sent.getValue()).keySet())).filteredOn(k -> k.toString().startsWith("cases/")).containsExactlyInAnyOrder("cases/sample_2.in", "cases/my_1.in")
                    .doesNotContain("cases/sample_1.in");
            assertThatThrownBy(() -> attempts.run(id, List.of("my_2"))).isInstanceOf(BadRequestException.class)
                    .hasMessageContaining("실행할 사례");
        } finally {
            taskFiles.deleteAll(added);
        }
    }

    @Test
    void AI가_새로_만들_수_있는_파일은_소스와_루트_md와_내_입력으로_한정된다() {
        List<String> paths = List.of("src/shop/Helper.java", "src/shop/Helper.py", "메모.md", "docs/메모.md", "cases/my_2.in",
                "cases/sample_9.in", "cases/my_2/x.in", "test/ExtraTest.java", "src/../cases/sample_9.in");
        StringBuilder reply = new StringBuilder("새 파일을 만들어 보세요.\n");
        for (String path : paths) reply.append("```edit path=").append(path).append("\n<<<<<<< SEARCH\n=======\n내용\n>>>>>>> REPLACE\n```\n");
        when(assistant.send(any())).thenReturn(new AssistantClient.Reply(reply.toString(), "test", 10, 20, 0, "stop", 1));
        attempts.chat(devId, "새 파일 만들어 줘", List.of(), null);
        int aiTurn = store.turns(devId).stream().filter(t -> "ai".equals(t.role())).findFirst().orElseThrow().turn();

        var views = attempts.edits(devId).get(aiTurn);
        assertThat(views).extracting(AttemptService.EditView::path, AttemptService.EditView::applicable).containsExactly(
                org.assertj.core.groups.Tuple.tuple("src/shop/Helper.java", true), org.assertj.core.groups.Tuple.tuple("src/shop/Helper.py", false),
                org.assertj.core.groups.Tuple.tuple("메모.md", true), org.assertj.core.groups.Tuple.tuple("docs/메모.md", false),
                org.assertj.core.groups.Tuple.tuple("cases/my_2.in", true), org.assertj.core.groups.Tuple.tuple("cases/sample_9.in", false),
                org.assertj.core.groups.Tuple.tuple("cases/my_2/x.in", false), org.assertj.core.groups.Tuple.tuple("test/ExtraTest.java", false),
                org.assertj.core.groups.Tuple.tuple("src/../cases/sample_9.in", false));
        int blocked = views.stream().filter(v -> v.path().equals("cases/sample_9.in")).findFirst().orElseThrow().index();
        assertThatThrownBy(() -> attempts.decideEdit(devId, aiTurn, blocked, true)).isInstanceOf(FileNotEditableException.class)
                .hasMessageContaining("새 파일");
        assertThat(store.readFiles(devId)).doesNotContainKey("cases/sample_9.in");
    }

    @Test
    void 빌드와_실행을_너무_자주_누르면_429이고_다른_응시자는_영향이_없다() throws Exception {
        when(runner.build(any())).thenReturn(new CodeRunner.BuildResult(true, List.of(), List.of(), 1));
        // 빌드와 실행을 합쳐 1분에 10번(기본값)까지
        for (int i = 0; i < 10; i++) {
            mvc.perform(post("/api/attempts/{id}/build", devId).header("Authorization", "Bearer " + token)).andExpect(status().isOk());
        }
        mvc.perform(post("/api/attempts/{id}/build", devId).header("Authorization", "Bearer " + token))
                .andExpect(status().isTooManyRequests());
        mvc.perform(post("/api/attempts/{id}/run", devId).header("Authorization", "Bearer " + token))
                .andExpect(status().isTooManyRequests());
        // 다른 회원은 자기 횟수가 따로다
        var other = AuthTestSupport.signup(auth, mail, "다른 응시자", UUID.randomUUID() + "@pair.test");
        String otherAttempt = attempts.startSelf(TestTasks.SELF_DEV, other.user().id()).id();
        mvc.perform(post("/api/attempts/{id}/build", otherAttempt).header("Authorization", "Bearer " + other.token()))
                .andExpect(status().isOk());
    }

    @Test
    void 실행_대기열이_꽉_차면_503() throws Exception {
        when(runner.build(any())).thenThrow(SandboxRunner.BusyException.class);
        when(runner.run(any())).thenThrow(SandboxRunner.BusyException.class);
        mvc.perform(post("/api/attempts/{id}/build", devId).header("Authorization", "Bearer " + token)).andExpect(status().isServiceUnavailable());
        mvc.perform(post("/api/attempts/{id}/run", devId).header("Authorization", "Bearer " + token)).andExpect(status().isServiceUnavailable());
    }

    @Test
    void 제출한_뒤에는_파일_저장과_채팅이_거부되고_내용도_그대로다() throws Exception {
        String before = store.readFiles(devId).get("NOTES.md");
        attempts.submit(devId);

        save("NOTES.md", "제출 뒤 메모").andExpect(status().isBadRequest());
        assertThat(store.readFiles(devId).get("NOTES.md")).isEqualTo(before);
        assertThatThrownBy(() -> attempts.chat(devId, "더 물어볼게요")).isInstanceOf(AttemptStateException.class);
        verify(assistant, never()).send(any());
        assertThat(store.turns(devId)).isEmpty();
    }

    @Test
    void 크레딧이_0이어도_저장과_제출은_되고_채팅만_막힌다() {
        while (true) {
            try {
                attempts.startSelf(TestTasks.SELF_DEV, userId);
            } catch (InsufficientCreditException e) {
                break;
            }
        }

        assertThatThrownBy(() -> attempts.chat(devId, "질문")).isInstanceOf(InsufficientCreditException.class);
        verify(assistant, never()).send(any());
        attempts.saveFile(devId, "NOTES.md", "잔액 0 메모");
        assertThat(store.readFiles(devId).get("NOTES.md")).isEqualTo("잔액 0 메모");
        assertThat(attempts.submit(devId).status()).isEqualTo(com.pair.domain.attempt.dto.AttemptStateDto.Status.FOLLOWUP);
    }

    @Test
    void 같은_응시에서_앞_질문의_답을_받는_중이면_다음_질문은_기다리지_않고_거절된다() throws Exception {
        var inAiCall = new java.util.concurrent.CountDownLatch(1);
        var releaseAi = new java.util.concurrent.CountDownLatch(1);
        when(assistant.send(any())).thenAnswer(invocation -> {
            inAiCall.countDown();
            if (!releaseAi.await(30, java.util.concurrent.TimeUnit.SECONDS)) throw new IllegalStateException("timed out");
            return new AssistantClient.Reply("답", "test", 10, 20, 0, "stop", 1);
        });
        try (var executor = java.util.concurrent.Executors.newFixedThreadPool(1)) {
            var first = executor.submit(() -> attempts.chat(devId, "첫 질문"));
            assertThat(inAiCall.await(10, java.util.concurrent.TimeUnit.SECONDS)).isTrue();

            assertThatThrownBy(() -> attempts.chat(devId, "두 번째 질문")).isInstanceOf(com.pair.global.error.ConflictException.class);

            releaseAi.countDown();
            assertThat(first.get(30, java.util.concurrent.TimeUnit.SECONDS)).hasSize(2);
        }
        // 끝난 뒤에는 다시 질문할 수 있다
        assertThat(attempts.chat(devId, "세 번째 질문")).hasSize(2);
        assertThat(store.turns(devId)).hasSize(4);
    }

    @Test
    void OpenAI가_글자를_보내기_전에_실패하면_대체_모델로_답을_받는다() {
        when(assistant.hasFallback()).thenReturn(true);
        when(assistant.send(any())).thenThrow(new com.pair.infra.ai.AiUnavailableException("OpenAI 연결 실패"));
        when(assistant.sendFallback(any())).thenReturn(new AssistantClient.Reply("대체 답", "claude-test", 10, 20, 0, "stop", 1));

        var turns = attempts.chat(devId, "질문");

        assertThat(turns).hasSize(2);
        assertThat(turns.getLast().text()).isEqualTo("대체 답");
        verify(assistant).sendFallback(any());
    }

    @Test
    void 대체_모델이_없거나_글자를_이미_보냈다면_대체하지_않고_실패한다() {
        when(assistant.send(any())).thenThrow(new com.pair.infra.ai.AiUnavailableException("OpenAI 연결 실패"));
        assertThatThrownBy(() -> attempts.chat(devId, "질문")).isInstanceOf(com.pair.infra.ai.AiUnavailableException.class);

        when(assistant.hasFallback()).thenReturn(true);
        when(assistant.stream(any(), any())).thenAnswer(invocation -> {
            java.util.function.Consumer<String> onDelta = invocation.getArgument(1);
            onDelta.accept("부분 답");
            throw new com.pair.infra.ai.AiUnavailableException("스트림 끊김");
        });
        assertThatThrownBy(() -> attempts.chat(devId, "질문", s -> { })).isInstanceOf(com.pair.infra.ai.AiUnavailableException.class);

        verify(assistant, never()).sendFallback(any());
        verify(assistant, never()).streamFallback(any(), any());
        assertThat(store.turns(devId)).isEmpty();
    }
}
