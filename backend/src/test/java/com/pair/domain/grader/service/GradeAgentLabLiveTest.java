package com.pair.domain.grader.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.pair.domain.grader.repository.PromptVersionStateRepository;
import com.pair.domain.task.TestTasks;
import com.pair.domain.task.repository.TaskFileRepository;
import com.pair.domain.task.repository.TaskQuestionRepository;
import com.pair.domain.task.repository.TaskRepository;

/**
 * 채점 에이전트(그림자) 실측: 채점 툴 샘플 응시를 실제 채점 모델 + 에이전트로 N번씩 채점하고 항목별 일치·흔들림·비용을 출력한다(비용 발생).
 * 환경 변수 PAIR_AGENT_LAB=1 일 때만 돈다. 키는 OPENAI_API_KEY, ANTHROPIC_API_KEY 환경 변수에서 읽는다.
 * 팀 공용 RDS 에는 쓰지 않는다(examtest 프로필의 H2 + 테스트 과제). 결과는 grader/runs/{실험 ID}/ 와 build/agent-lab-{모델}.json 에 남는다.
 * PAIR_AGENT_LAB_MODEL(에이전트 모델, 기본 설정값), PAIR_AGENT_LAB_COUNT(응시당 횟수, 기본 1),
 * PAIR_AGENT_LAB_SAMPLES(샘플 응시 ID 목록을 쉼표로, 기본 전부).
 */
@SpringBootTest
@ActiveProfiles("examtest")
@EnabledIfEnvironmentVariable(named = "PAIR_AGENT_LAB", matches = "1")
@Tag("slow")
class GradeAgentLabLiveTest {

    @TempDir
    static Path dataDir;

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("pair.data-dir", () -> dataDir.toString());
        r.add("spring.ai.openai.api-key", () -> "${OPENAI_API_KEY:}");
        r.add("spring.ai.anthropic.api-key", () -> "${ANTHROPIC_API_KEY:}");
    }

    @MockitoBean JavaMailSender mail;
    @Autowired GraderService grader;
    @Autowired PromptVersionStateRepository prompts;
    @Autowired TaskRepository taskRecords;
    @Autowired TaskFileRepository taskFiles;
    @Autowired TaskQuestionRepository taskQuestions;
    @Autowired ObjectMapper json;

    @Test
    @SuppressWarnings("BusyWait") // 채점 실험이 끝날 때까지 5초 간격으로 확인한다
    void measure() throws Exception {
        TestTasks.seed(taskRecords, taskFiles, taskQuestions);
        String model = System.getenv("PAIR_AGENT_LAB_MODEL");
        int count = Integer.parseInt(System.getenv().getOrDefault("PAIR_AGENT_LAB_COUNT", "1"));
        String only = System.getenv("PAIR_AGENT_LAB_SAMPLES");
        List<String> wanted = only == null || only.isBlank() ? null : Arrays.asList(only.split(","));
        List<GraderService.AttemptRef> refs = grader.attempts().stream()
                .filter(a -> GraderService.SAMPLE.equals(a.source()))
                .filter(a -> wanted == null || wanted.contains(a.id()))
                .map(a -> new GraderService.AttemptRef(a.source(), a.id())).toList();
        assertThat(refs).as("샘플 응시").isNotEmpty();
        String versionId = prompts.activeId();

        var meta = grader.start(new GraderService.RunRequest(refs, versionId, count, 1, "api", 10, true, model));
        System.out.println("[agent-lab] 시작 " + meta.id() + " 응시 " + refs.size() + "개 × " + count + "번, 에이전트 모델 " + (model == null ? "(설정값)" : model));
        long deadline = System.currentTimeMillis() + 50 * 60_000L;
        while (System.currentTimeMillis() < deadline) {
            var m = grader.meta(meta.id());
            if (!"RUNNING".equals(m.status())) break;
            Thread.sleep(5000);
        }
        var done = grader.meta(meta.id());
        var summary = grader.agentSummary(meta.id());
        String out = json.copy().enable(SerializationFeature.INDENT_OUTPUT).writeValueAsString(summary);
        System.out.println("[agent-lab] " + done.status() + " 성공 " + done.done() + " 실패 " + done.failed() + " 비용(판정+에이전트) $" + done.actualUsd() + "\n" + out);
        Path file = Path.of("build", "agent-lab-" + (summary.model() == null ? "none" : summary.model()) + ".json");
        Files.createDirectories(file.getParent());
        Files.writeString(file, out);
        done.errors().forEach(e -> System.out.println("[agent-lab] 오류 " + e));
    }
}
