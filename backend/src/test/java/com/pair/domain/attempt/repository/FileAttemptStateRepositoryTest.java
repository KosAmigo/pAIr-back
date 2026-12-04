package com.pair.domain.attempt.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.entry;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.fasterxml.jackson.databind.ObjectMapper;

/** 채점 툴 샘플 응시의 문항 답 읽기 (eval-biz-answers.json) */
class FileAttemptStateRepositoryTest {

    @TempDir
    Path root;

    @Test
    void 비개발_샘플의_문항_답을_순번별로_읽는다() throws IOException {
        Files.writeString(root.resolve("eval-biz-answers.json"), """
                {"note": "x", "answers": {
                  "att-a": {"Q1": "4. 다온 지역", "Q2": "35", "Q3": null, "result": "절반", "correct": [true, true, false]},
                  "att-b": {"Q1": null, "Q2": null}
                }}
                """, StandardCharsets.UTF_8);
        FileAttemptStateRepository repo = new FileAttemptStateRepository(root, new ObjectMapper());
        assertThat(repo.questionAnswers("att-a")).containsExactly(entry(1, "4. 다온 지역"), entry(2, "35"));
        assertThat(repo.questionAnswers("att-b")).isEmpty();
        assertThat(repo.questionAnswers("att-none")).isEmpty();
    }

    @Test
    void 답_파일이_없으면_빈_맵이다() {
        assertThat(new FileAttemptStateRepository(root, new ObjectMapper()).questionAnswers("att-a")).isEmpty();
    }
}
