package com.pair.domain.scoring.service;

import com.pair.domain.task.dto.TaskDefDto;
import com.pair.domain.task.repository.TaskDefRepository;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** D4(개발) 판정 기준은 과제 일반 글이고, 판정 프롬프트에 그 과제의 answer.md 가 들어간다. */
class RubricD4PromptTest {

    @Test
    void d4DevHintHasNoTaskSpecificWords() {
        var d4 = RubricService.CHECKS.stream()
                .filter(c -> c.code().equals("D4") && c.track() == RubricService.Track.DEV).findFirst().orElseThrow();
        for (String w : List.of("잠금 순서", "교착", "재고", "order-deadlock")) {
            assertFalse(d4.judgeHint().contains(w), w);
            assertFalse(d4.label().contains(w), w);
        }
        assertTrue(d4.judgeHint().contains("answer.md"));
    }

    @Test
    void judgePrefixCarriesAnswerMdAndD4HintForExistingTask() throws Exception {
        String answer = Files.readString(Path.of("src/test/resources/task-fixtures/order-deadlock/hidden/answer.md"));
        TaskDefRepository tasks = Mockito.mock(TaskDefRepository.class);
        Mockito.when(tasks.hiddenFiles("order-deadlock")).thenReturn(Map.of("answer.md", answer));
        ScoringService svc = Mockito.mock(ScoringService.class, Mockito.CALLS_REAL_METHODS);
        ReflectionTestUtils.setField(svc, "tasks", tasks);
        TaskDefDto task = new TaskDefDto("order-deadlock", "dev", "주문 교착", 40, List.of("설명"), List.of("요구"),
                List.of(), List.of(), null, List.of(), List.of(), null, null);
        var d4 = RubricService.checksFor(true).stream().filter(c -> c.code().equals("D4")).toList();

        String prefix = svc.judgePrefix(task, d4, null);

        assertTrue(prefix.contains("잠금 순서 불일치로 인한 교착"), "answer.md 의 핵심 원인이 프롬프트에 들어간다");
        assertTrue(prefix.contains("NOTES.md가 있을 때만"), "일반 D4 기준");
        assertFalse(prefix.contains("핵심 원인(가장 중요하다고"), "옛 핵심 원인 가정이 없다");
    }
}
