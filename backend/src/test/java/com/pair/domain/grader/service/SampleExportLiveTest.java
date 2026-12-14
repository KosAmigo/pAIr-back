package com.pair.domain.grader.service;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.pair.domain.attempt.repository.AttemptStateRepository;

/**
 * 팀 RDS 의 실제 응시 하나를 채점 툴 샘플 폴더(grader/samples/{샘플 ID}/)로 복사한다. RDS 는 읽기만 한다.
 * PAIR_SAMPLE_EXPORT=응시ID:샘플ID (예: 141:att-261130-141-postal) 일 때만 돈다. 키·DB 비밀번호는 application-secret.yml 에서 읽는다.
 * 원격 DB 에 붙는 유일한 테스트라 테스트의 운영 DB 가드(TestDatabaseGuardConfig)를 PAIR_TEST_ALLOW_REMOTE_DB=true 로 열어야 돈다.
 * 사람 정답(expected.json)과 목록(index.json)은 사람이 직접 고친다.
 */
@SpringBootTest(properties = {"spring.main.lazy-initialization=true", "pair.scoring.recovery-enabled=false"})
@EnabledIfEnvironmentVariable(named = "PAIR_SAMPLE_EXPORT", matches = ".+:.+")
@Tag("slow")
class SampleExportLiveTest {

    @MockitoBean JavaMailSender mail;
    @Autowired AttemptStateRepository db;
    @Autowired ObjectMapper json;

    @Test
    void export() throws Exception {
        String[] spec = System.getenv("PAIR_SAMPLE_EXPORT").split(":");
        String id = spec[0];
        String sample = spec[1];
        Path dir = Path.of("..", "grader", "samples", sample).toAbsolutePath().normalize();
        Files.createDirectories(dir);
        ObjectMapper pretty = json.copy().enable(SerializationFeature.INDENT_OUTPUT);
        var a = db.load(id);
        Files.writeString(dir.resolve("attempt.json"), pretty.writeValueAsString(new com.pair.domain.attempt.dto.AttemptStateDto(
                sample, a.taskId(), a.provider(), a.model(), a.startedAt(), a.submittedAt(), a.followupsDoneAt(), a.firstValidAt(),
                a.status(), a.followUpAnswers(), null, a.followUpQuestions())), StandardCharsets.UTF_8);
        StringBuilder turns = new StringBuilder();
        for (var t : db.turns(id)) turns.append(json.writeValueAsString(t)).append('\n');
        Files.writeString(dir.resolve("turns.jsonl"), turns, StandardCharsets.UTF_8);
        StringBuilder events = new StringBuilder();
        for (JsonNode e : db.events(id)) events.append(json.writeValueAsString(e)).append('\n');
        Files.writeString(dir.resolve("events.jsonl"), events, StandardCharsets.UTF_8);
        for (Map.Entry<String, String> f : db.readFiles(id).entrySet()) {
            Path p = dir.resolve("workspace").resolve(f.getKey()).normalize();
            Files.createDirectories(p.getParent());
            Files.writeString(p, f.getValue(), StandardCharsets.UTF_8);
        }
        System.out.println("[sample-export] " + id + " -> " + dir + " (turns " + db.turns(id).size() + ", events " + db.events(id).size() + ", files " + db.readFiles(id).size() + ")");
    }
}
