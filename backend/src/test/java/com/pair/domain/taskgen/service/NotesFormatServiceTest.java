package com.pair.domain.taskgen.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashSet;
import java.util.Random;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class NotesFormatServiceTest {

    @Test
    @DisplayName("NOTES 기록 형식은 6개이고, 무작위 선택은 목록 안에서 여러 가지가 나온다")
    void picksFromList() {
        assertThat(NotesFormatService.FORMATS).hasSize(6).doesNotHaveDuplicates();
        Set<String> seen = new HashSet<>();
        Random random = new Random(1);
        for (int i = 0; i < 100; i++) seen.add(NotesFormatService.pick(random));
        assertThat(NotesFormatService.FORMATS).containsAll(seen);
        assertThat(seen).hasSizeGreaterThan(3);
    }

    @Test
    @DisplayName("같은 씨앗이면 같은 형식, 고른 형식이 설계도·작성 입력에 들어간다")
    void formatGoesIntoInputs() {
        String a = NotesFormatService.pick(new Random(7));
        assertThat(NotesFormatService.pick(new Random(7))).isEqualTo(a);
        assertThat(NotesFormatService.blueprintLine(a)).contains(a).contains("NOTES.md");
        assertThat(NotesFormatService.writingLine(a)).contains(a);
    }

    @Test
    @DisplayName("설계도 입력(첫 호출·재시도 피드백 포함)과 작성 입력에 같은 형식 줄이 들어간다")
    void blueprintAndWritingGetSameFormat() throws Exception {
        String f = NotesFormatService.FORMATS.get(2);
        var form = new com.pair.domain.taskgen.dto.TaskGenRequest("DEV", "주문 적립금", "R3", "TEST", 20);
        String first = DevPipelineService.blueprintInput(form, f, "");
        String retry = DevPipelineService.blueprintInput(form, f, "설계도가 아래 문제로 걸렸습니다");
        assertThat(first).contains(NotesFormatService.blueprintLine(f)).contains("주문 적립금");
        assertThat(retry).contains(NotesFormatService.blueprintLine(f)).contains("설계도가 아래 문제로 걸렸습니다");
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper().configure(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
        var bp = mapper.readValue(TaskPromptService.DEV_EXAMPLE, com.pair.domain.taskgen.dto.DevBlueprintDto.class).toBlueprint();
        assertThat(DevPipelineService.writingInput(bp, 20, f, "")).contains(NotesFormatService.writingLine(f)).contains("사실 목록 [place=notes]");
    }
}
