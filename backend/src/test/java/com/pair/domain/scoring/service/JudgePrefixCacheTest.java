package com.pair.domain.scoring.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.pair.domain.task.dto.TaskDefDto;
import com.pair.domain.task.repository.TaskDefRepository;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;

/** 채점 판정의 캐시 앞부분은 같은 과제면 체크 목록(응시마다 걸러짐)과 상관없이 바이트까지 같아야 프롬프트 캐시를 읽는다 */
class JudgePrefixCacheTest {

    private static ScoringService service() {
        TaskDefRepository tasks = Mockito.mock(TaskDefRepository.class);
        Mockito.when(tasks.hiddenFiles("t-1")).thenReturn(Map.of("answer.md", "핵심 원인은 잠금 순서다."));
        ScoringService svc = Mockito.mock(ScoringService.class, Mockito.CALLS_REAL_METHODS);
        ReflectionTestUtils.setField(svc, "tasks", tasks);
        return svc;
    }

    private static TaskDefDto task() {
        return new TaskDefDto("t-1", "dev", "주문 교착", 40, List.of("설명"), List.of("요구"), List.of(), List.of(), null, List.of(), List.of(), null, null);
    }

    @Test
    @DisplayName("체크 목록이 달라도 캐시 앞부분은 같고, 체크 목록은 뒷부분 글에만 있다")
    void sharedPrefixIgnoresChecks() {
        ScoringService svc = service();
        var all = AdditiveRubricService.checksFor(true).stream().filter(c -> c.judgeHint() != null).toList();
        var some = all.subList(0, 3);

        String a = svc.judgeSharedPrefix(task(), null);
        String b = svc.judgeSharedPrefix(task(), null);

        assertThat(a).isEqualTo(b);
        assertThat(a).contains("잠금 순서").doesNotContain("# 판정할 체크 항목");
        String hint = all.getFirst().judgeHint();
        assertThat(ScoringService.checksText(all)).contains("# 판정할 체크 항목").contains(hint);
        assertThat(ScoringService.checksText(some)).isNotEqualTo(ScoringService.checksText(all));
        // 예전 모양(분할 판정 에이전트가 쓰는 앞부분)은 공유 앞부분 + 체크 목록 그대로다
        assertThat(svc.judgePrefix(task(), some, null)).isEqualTo(a + ScoringService.checksText(some));
    }

    @Test
    @DisplayName("제공 자료를 앞부분에 넣어도 과제가 같으면 체크 목록과 상관없이 앞부분이 같다")
    void referenceStaysInSharedPrefix() {
        ScoringService svc = service();

        String with = svc.judgeSharedPrefix(task(), "자료 본문");

        assertThat(with).startsWith(svc.judgeSharedPrefix(task(), null)).contains("# 제공 자료").contains("자료 본문");
    }
}
