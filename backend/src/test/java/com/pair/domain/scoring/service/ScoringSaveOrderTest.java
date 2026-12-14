package com.pair.domain.scoring.service;

import com.pair.global.config.ExamIntegrationTest;

import com.pair.domain.scoring.repository.ScoringResultRepository;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import com.pair.domain.attempt.dto.AttemptStateDto;
import com.pair.domain.attempt.entity.Attempt;
import com.pair.domain.attempt.service.AttemptRegistryService;
import com.pair.domain.attempt.repository.AttemptStateRepository;
import com.pair.domain.grader.dto.PromptVersionStateDto;
import com.pair.domain.scoring.service.ScoringService.CheckOutcome;
import com.pair.domain.scoring.service.ScoringService.ItemResult;
import com.pair.domain.scoring.service.ScoringService.JudgeUsage;
import com.pair.domain.scoring.repository.CheckResultRepository;
import com.pair.domain.scoring.repository.ScoringRepository;
import com.pair.domain.task.repository.TaskRepository;
import com.pair.domain.task.TestTasks;

/** 채점 결과 저장 순서: 리포트 JSON → 채점 표 DONE → 응시 DONE. 중간에 실패하면 채점은 ERROR (모델 호출 없음) */
class ScoringSaveOrderTest extends ExamIntegrationTest {

    @Autowired ScoringService scoring;
    @Autowired ScoringResultRepository records;
    @Autowired AttemptStateRepository store;
    @Autowired AttemptRegistryService registry;
    @Autowired TaskRepository taskRecords;
    @Autowired com.pair.domain.scoring.repository.PromptVersionRepository promptVersions;
    @Autowired ScoringRepository scorings;
    @Autowired CheckResultRepository results;

    final Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
    final PromptVersionStateDto version = new PromptVersionStateDto("20261120-1000_order-test", "order", null, now, null, "규칙", Map.of());
    String id;

    @BeforeEach
    void setUp() {
        TestTasks.seed(taskRecords);
        TestPromptVersions.ensure(promptVersions, version);
        Attempt r = registry.save(Attempt.self(1L, 1L, "gpt-test", now));
        id = String.valueOf(r.getId());
        store.create(new AttemptStateDto(id, TestTasks.SELF_DEV, "openai", "gpt-test", now, null, null, null,
                AttemptStateDto.Status.SCORING, List.of(), null, null), Map.of("src/A.java", "class A {}"));
        store.save(store.load(id).withSubmitted(now.plusSeconds(1)));
        store.save(store.load(id).withFollowUps(List.of("답"), List.of("질문"), now.plusSeconds(2)));
    }

    private Map<String, Object> report(Object extra) {
        CheckOutcome u0 = new CheckOutcome("A1", "라벨", "JUDGE", 4, 0, "AWARDED", List.of(), null);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("version", 2);
        m.put("total", 100);
        m.put("items", List.of(new ItemResult("usage", "AI 활용력", 20, 20, List.of(u0))));
        m.put("judgeCalls", List.<JudgeUsage>of());
        if (extra != null) m.put("bad", extra);
        return m;
    }

    @Test
    void 리포트_저장이_실패하면_채점은_ERROR고_결과가_남지_않는다() {
        long sid = records.start(Long.parseLong(id), version);
        // JSON 으로 바꿀 수 없는 값을 넣어 리포트 저장을 실패시킨다
        assertThatThrownBy(() -> scoring.saveResult(sid, id, report(new Object()))).isInstanceOf(IllegalStateException.class);

        assertThat(scorings.findById(sid).orElseThrow().getStatus()).isEqualTo("ERROR");
        assertThat(results.findByScoringId(sid)).isEmpty();
        assertThat(store.load(id).status()).isNotEqualTo(AttemptStateDto.Status.DONE);
    }

    @Test
    void 끊김_처리된_늦은_워커는_리포트_파일을_덮어쓰지_못한다() {
        long sid = records.start(Long.parseLong(id), version);
        Map<String, Object> first = report(null);
        first.put("marker", "새 주인");
        scoring.saveResult(sid, id, first);
        assertThat(store.readReport(id).path("marker").asText()).isEqualTo("새 주인");

        // 같은 채점 번호로 늦게 도착한 저장(이미 DONE 이라 소유권이 없다)
        Map<String, Object> late = report(null);
        late.put("marker", "늦은 서버");
        scoring.saveResult(sid, id, late);

        assertThat(store.readReport(id).path("marker").asText()).isEqualTo("새 주인");
        assertThat(results.findByScoringId(sid)).hasSize(1);
    }

    @Test
    void 저장이_끝나면_채점과_응시가_DONE_이다() {
        long sid = records.start(Long.parseLong(id), version);
        scoring.saveResult(sid, id, report(null));

        assertThat(scorings.findById(sid).orElseThrow().getStatus()).isEqualTo("DONE");
        assertThat(results.findByScoringId(sid)).hasSize(1);
        assertThat(store.load(id).status()).isEqualTo(AttemptStateDto.Status.DONE);
    }

    @Test
    void 요약이_만들어지면_리포트_JSON에_summary가_저장된다() {
        ReportSummaryService fake = org.mockito.Mockito.mock(ReportSummaryService.class);
        org.mockito.Mockito.doAnswer(inv -> {
            Map<String, Object> rep = inv.getArgument(0);
            rep.put("summary", Map.of("strength", "잘했어요.", "weakness", "아쉬워요.", "next", "해 보세요."));
            return null;
        }).when(fake).attach(org.mockito.ArgumentMatchers.anyMap());
        Object original = org.springframework.test.util.ReflectionTestUtils.getField(scoring, "summaries");
        org.springframework.test.util.ReflectionTestUtils.setField(scoring, "summaries", fake);
        try {
            long sid = records.start(Long.parseLong(id), version);
            scoring.saveResult(sid, id, report(null));
        } finally {
            org.springframework.test.util.ReflectionTestUtils.setField(scoring, "summaries", original);
        }

        assertThat(store.readReport(id).path("summary").path("strength").asText()).isEqualTo("잘했어요.");
    }
}
