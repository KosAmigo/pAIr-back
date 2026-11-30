package com.pair.domain.agent.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pair.domain.agent.dto.AgentToolDto;
import com.pair.domain.attempt.dto.AttemptStateDto;
import com.pair.domain.attempt.dto.ChatTurnStateDto;
import com.pair.domain.attempt.repository.DbAttemptStateRepository;
import com.pair.domain.attempt.repository.FileAttemptStateRepository;
import com.pair.domain.task.repository.TaskDefRepository;
import com.pair.global.config.PairProperties;

/** 응시 도구는 attemptId 앞에 sample: 이 붙으면 채점 툴 샘플 응시(grader/samples 파일)를 읽는다 */
class AttemptToolSampleTest {

    static final ObjectMapper JSON = new ObjectMapper().findAndRegisterModules();

    @Test
    @DisplayName("sample: 응시 ID 는 샘플 폴더의 파일 응시를 읽고, DB 저장소는 건드리지 않는다")
    void readsSampleAttempt(@TempDir Path grader) {
        Path samples = grader.resolve("samples");
        var files = new FileAttemptStateRepository(samples, JSON);
        Instant t = Instant.parse("2026-11-30T09:00:00Z");
        files.create(new AttemptStateDto("att-1", "order-deadlock", "openai", "gpt", t, null, null, null, AttemptStateDto.Status.DONE, List.of(), null, null),
                Map.of("src/A.java", "class A {}"));
        files.appendTurn("att-1", new ChatTurnStateDto(1, "user", t, "샘플 질문", null, null, null, null, null, null));
        files.appendEvent("att-1", "save", Map.of("path", "src/A.java", "length", 10));

        DbAttemptStateRepository db = mock(DbAttemptStateRepository.class);
        var props = new PairProperties(null, null, null, null, null, new PairProperties.Grader(grader.toString(), 1), Map.of());
        var tools = new AttemptToolService(db, mock(TaskDefRepository.class), JSON, props);

        assertThat(call(tools, "read_transcript", "{\"attemptId\":\"sample:att-1\"}")).contains("#T01 user").contains("샘플 질문");
        assertThat(call(tools, "list_events", "{\"attemptId\":\"sample:att-1\"}")).contains("[0]").contains("save");
        assertThat(call(tools, "read_final_file", "{\"attemptId\":\"sample:att-1\",\"path\":\"src/A.java\"}")).contains("class A {}");
        org.mockito.Mockito.verifyNoInteractions(db);
    }

    private static String call(AttemptToolService tools, String name, String args) {
        AgentToolDto t = tools.tools().stream().filter(x -> x.name().equals(name)).findFirst().orElseThrow();
        try {
            return t.handler().apply(JSON.readTree(args));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
