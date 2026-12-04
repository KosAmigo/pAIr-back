package com.pair.domain.grader.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pair.domain.attempt.repository.AttemptStateRepository;
import com.pair.domain.grader.repository.PromptVersionStateRepository;
import com.pair.domain.scoring.service.ScoringService;
import com.pair.domain.task.repository.TaskDefRepository;
import com.pair.global.config.PairProperties;
import com.pair.infra.ai.BatchClient;

/** 채점 툴의 채점 방식(scheme) 선택과 사람 정답 키 읽기 */
class GraderSchemeTest {

    @TempDir
    Path dir;

    private GraderService grader;

    @BeforeEach
    void setUp() throws IOException {
        Files.createDirectories(dir.resolve("samples"));
        Files.writeString(dir.resolve("samples").resolve("expected.json"), """
                {"expected": {"att-old": {"U1": true}},
                 "expectedNew": {"att-dev": {"A1": true, "S1": false}},
                 "expectedBonus": {"att-biz": {"V1": true}}}
                """, StandardCharsets.UTF_8);
        PairProperties props = new PairProperties(null, null, null, null, null, new PairProperties.Grader(dir.toString(), 1), null);
        grader = new GraderService(mock(ScoringService.class), mock(PromptVersionStateRepository.class), mock(TaskDefRepository.class),
                mock(AttemptStateRepository.class), props, new ObjectMapper(), mock(BatchClient.class));
    }

    @AfterEach
    void tearDown() {
        grader.shutdown();
    }

    @Test
    void 가산식은_개발과_비개발_정답_키를_하나로_합쳐_읽는다() {
        assertThat(grader.loadExpected("additive").keySet()).containsExactly("att-dev", "att-biz");
        assertThat(grader.loadExpected("additive").get("att-biz").path("V1").asBoolean()).isTrue();
    }

    @Test
    void 감점식은_expected_키만_읽는다() {
        assertThat(grader.loadExpected("deduct").keySet()).containsExactly("att-old");
        assertThat(grader.loadExpected(null).keySet()).containsExactly("att-old");
    }

    @Test
    void 알_수_없는_채점_방식은_막는다() {
        var req = new GraderService.RunRequest(List.of(new GraderService.AttemptRef("sample", "x")), "v", 1, 1, "api", 10, false, null, "plus");
        assertThatThrownBy(() -> grader.start(req)).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("deduct");
    }

    @Test
    void 채점_에이전트는_가산식과_함께_쓸_수_없다() {
        var req = new GraderService.RunRequest(List.of(new GraderService.AttemptRef("sample", "x")), "v", 1, 1, "api", 10, true, null, "additive");
        assertThatThrownBy(() -> grader.start(req)).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("가산식");
    }
}
