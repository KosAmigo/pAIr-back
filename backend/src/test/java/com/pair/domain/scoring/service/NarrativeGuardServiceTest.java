package com.pair.domain.scoring.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;

import com.pair.domain.scoring.service.NarrativeGuardService.Contradiction;
import com.pair.domain.scoring.service.NarrativeGuardService.GuardOutput;
import com.pair.domain.scoring.service.NarrativeGuardService.Sentence;
import com.pair.domain.scoring.service.ReportNarrativeService.CoachItem;
import com.pair.domain.scoring.service.ReportNarrativeService.CoachOutput;
import com.pair.domain.scoring.service.ScoringService.CheckOutcome;
import com.pair.domain.scoring.service.ScoringService.ItemResult;
import com.pair.infra.ai.ModelClient;

class NarrativeGuardServiceTest {

    final ModelClient models = mock(ModelClient.class);

    private void guardSays(String id) {
        when(models.json(anyString(), contains("검수자"), any(), anyString(), eq(GuardOutput.class), anyInt(), any(), any()))
                .thenReturn(new ModelClient.Result<>(new GuardOutput(List.of(new Contradiction(id, "C1 은 받았음"))), 10, 5, 0));
    }

    @Test
    void 어긋난_문장이_없으면_다시_만들지_않는다() {
        when(models.json(anyString(), contains("검수자"), any(), anyString(), eq(GuardOutput.class), anyInt(), any(), any()))
                .thenReturn(new ModelClient.Result<>(new GuardOutput(List.of()), 10, 5, 0));
        List<String> calls = new ArrayList<>();
        var checked = NarrativeGuardService.generate(models, "m", "사실", extra -> {
            calls.add(extra);
            return new ModelClient.Result<>("문장", 100, 20, 0);
        }, v -> List.of(new Sentence("a", v)));
        assertThat(calls).hasSize(1);
        assertThat(checked.regenerated()).isFalse();
        assertThat(checked.remaining()).isEmpty();
    }

    @Test
    void 어긋난_문장이_있으면_이유를_붙여_한_번만_다시_만들고_그래도_어긋나면_남긴다() {
        guardSays("a");
        List<String> calls = new ArrayList<>();
        var checked = NarrativeGuardService.generate(models, "m", "사실", extra -> {
            calls.add(extra);
            return new ModelClient.Result<>("문장" + calls.size(), 100, 20, 0);
        }, v -> List.of(new Sentence("a", v)));
        assertThat(calls).hasSize(2);
        assertThat(calls.get(1)).contains("문장1").contains("C1 은 받았음");
        assertThat(checked.regenerated()).isTrue();
        assertThat(checked.result().value()).isEqualTo("문장2");
        assertThat(checked.remaining()).extracting(Contradiction::id).containsExactly("a");
        assertThat(checked.tokens()).containsExactly(200L, 40L, 0L);
    }

    @Test
    void 검수_호출이_실패하면_문장을_그대로_둔다() {
        when(models.json(anyString(), contains("검수자"), any(), anyString(), eq(GuardOutput.class), anyInt(), any(), any()))
                .thenThrow(new IllegalStateException("모델 오류"));
        assertThat(NarrativeGuardService.find(models, "m", "사실", List.of(new Sentence("a", "문장")))).isEmpty();
    }

    @Test
    void 모르는_id_는_무시한다() {
        guardSays("zzz");
        assertThat(NarrativeGuardService.find(models, "m", "사실", List.of(new Sentence("a", "문장")))).isEmpty();
    }

    @Test
    void 코칭_문장에서_어긋난_연습_행동만_빼고_다른_칸이_어긋나면_그_역량을_뺀다() {
        CoachOutput out = new CoachOutput(List.of(
                new CoachItem("control", "했어요.", "중요해요.", "해 보세요.", "이유예요.", List.of("하나", "둘", "셋")),
                new CoachItem("usage", "했어요.", "중요해요.", "해 보세요.", "이유예요.", List.of("가", "나"))));
        Map<String, Object> text = ReportNarrativeService.coachingText(out, Set.of("control", "usage"));
        assertThat(ReportNarrativeService.coachingSentences(text)).extracting(Sentence::id)
                .contains("control.did", "control.practice.2", "usage.practice.1");

        List<String> dropped = ReportNarrativeService.dropContradicted(text, List.of(
                new Contradiction("control.practice.0", "x"), new Contradiction("control.practice.2", "x"), new Contradiction("usage.did", "x")));

        assertThat(dropped).hasSize(3);
        assertThat(text).containsOnlyKeys("control");
        @SuppressWarnings("unchecked") Map<String, Object> control = (Map<String, Object>) text.get("control");
        assertThat(control.get("practice")).isEqualTo(List.of("둘"));
    }

    @Test
    void 연습_행동이_모두_어긋나면_그_역량을_뺀다() {
        CoachOutput out = new CoachOutput(List.of(new CoachItem("control", "했어요.", "중요해요.", "해 보세요.", "이유예요.", List.of("하나"))));
        Map<String, Object> text = ReportNarrativeService.coachingText(out, Set.of("control"));
        ReportNarrativeService.dropContradicted(text, List.of(new Contradiction("control.practice.0", "x")));
        assertThat(text).isEmpty();
    }

    @Test
    void 사실_입력에는_체크별_상태와_받은_점수와_근거가_들어간다() {
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("scheme", "additive");
        report.put("result", Map.of("known", true, "ratio", 0.8, "g", 0.9));
        report.put("items", List.of(new ItemResult("control", "통제", 20, 14, List.of(
                new CheckOutcome("C1", "AI 코드를 실행해 확인함", "JUDGE", 6, 0, "AWARDED", List.of("#T05"), "테스트를 돌려 확인함"),
                new CheckOutcome("C2", "반론함", "JUDGE", 4, 4, "NOT_SHOWN", List.of(), "반론이 없음"),
                new CheckOutcome("S1", "틀린 값 제출", "JUDGE", 8, 0, "PASSED", List.of(), "해당 없음"),
                new CheckOutcome("Gc", "g(R) 줄임", "AUTO", 0, 1, "DEDUCTED", List.of(), "계산용")))));
        String facts = ReportFactsService.facts(report);
        assertThat(facts).contains("가산식").contains("결과 R: 0.8 (g=0.9)")
                .contains("[C1] AI 코드를 실행해 확인함 / 상태 AWARDED(받음) / 받은 점수 6/6 / 이유: 테스트를 돌려 확인함 / 근거: #T05")
                .contains("[C2]").contains("NOT_SHOWN(보이지 않음) / 받은 점수 0/4")
                .contains("[S1]").contains("PASSED")
                .doesNotContain("[Gc]");
        assertThat(ReportFactsService.STATUS_RULES).contains("AWARDED").contains("PASSED");
    }

    @Test
    void 감점식_사실_입력은_감점_점수를_적는다() {
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("items", List.of(new ItemResult("control", "통제", 20, 16, List.of(
                new CheckOutcome("C1", "검증함", "JUDGE", 4, 4, "DEDUCTED", List.of("#T02"), "검증 흔적이 없음"),
                new CheckOutcome("C2", "반론함", "JUDGE", 4, 0, "PASSED", List.of(), "반론함")))));
        assertThat(ReportFactsService.facts(report)).contains("감점식").contains("상태 DEDUCTED(감점) / 감점 4점").contains("PASSED(통과(감점 없음)) / 감점 0점");
    }
}
