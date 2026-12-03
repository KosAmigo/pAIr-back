package com.pair.domain.scoring.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.junit.jupiter.api.Test;

import com.pair.domain.attempt.entity.Attempt;
import com.pair.domain.attempt.repository.AttemptRepository;
import com.pair.domain.scoring.service.ReportNarrativeService.CoachItem;
import com.pair.domain.scoring.service.ReportNarrativeService.CoachOutput;
import com.pair.domain.scoring.service.ScoringService.ItemResult;
import com.pair.infra.ai.ModelClient;

class ReportNarrativeServiceTest {

    final ModelClient models = mock(ModelClient.class);
    final AttemptRepository attempts = mock(AttemptRepository.class);
    final ReportNarrativeService service = new ReportNarrativeService(models, attempts, true, "claude-haiku-5-5");

    Map<String, Object> report() {
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("taskTitle", "과제");
        r.put("taskType", "DEV");
        r.put("items", List.of(new ItemResult("control", "통제", 20, 10, List.of())));
        return r;
    }

    @Test
    void 문장이_모두_있는_역량만_남기고_모르는_역량과_빈_칸은_버린다() {
        CoachOutput out = new CoachOutput(List.of(
                new CoachItem("control", " 했어요. ", "중요해요.", "해 보세요.", "이유예요.", List.of("하나", " ", "둘", "셋", "넷")),
                new CoachItem("unknown", "a", "b", "c", "d", List.of("x")),
                new CoachItem("usage", "a", "b", "c", "d", List.of())));
        Map<String, Object> text = ReportNarrativeService.coachingText(out, Set.of("control", "usage"));
        assertThat(text).containsOnlyKeys("control");
        @SuppressWarnings("unchecked") Map<String, Object> control = (Map<String, Object>) text.get("control");
        assertThat(control.get("did")).isEqualTo("했어요.");
        assertThat(control.get("practice")).isEqualTo(List.of("하나", "둘", "셋"));
    }

    @Test
    void 모델이_실패하면_예외_없이_리포트를_그대로_둔다() {
        Attempt self = mock(Attempt.class);
        when(self.getMode()).thenReturn(Attempt.Mode.SELF);
        when(attempts.findById(7L)).thenReturn(Optional.of(self));
        when(models.json(any(), any(), any(), any(), eq(CoachOutput.class), anyInt(), any(), any())).thenThrow(new IllegalStateException("모델 오류"));
        Map<String, Object> report = report();
        service.attach(report, 7L);
        assertThat(report).doesNotContainKeys("coachingText", "evaluationText", "narrativeUsage");
    }

    @Test
    void 꺼져_있으면_모델을_부르지_않는다() {
        Map<String, Object> report = report();
        new ReportNarrativeService(models, attempts, false, "m").attach(report, 7L);
        assertThat(report).doesNotContainKey("coachingText");
    }
}
