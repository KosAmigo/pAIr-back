package com.pair.domain.scoring.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.pair.domain.scoring.service.ReportSummaryService.SummaryOutput;
import com.pair.domain.scoring.service.ScoringService.CheckOutcome;
import com.pair.domain.scoring.service.ScoringService.ItemResult;
import com.pair.infra.ai.AiUnavailableException;
import com.pair.infra.ai.ModelClient;

class ReportSummaryServiceTest {

    final ModelClient models = mock(ModelClient.class);
    final ReportSummaryService service = new ReportSummaryService(models, true, "claude-haiku-5-5");

    private Map<String, Object> report(boolean deducted) {
        CheckOutcome c = new CheckOutcome("C1", "AI 코드를 실행 없이 넣음", "JUDGE", 5, deducted ? 5 : 0,
                deducted ? "DEDUCTED" : "PASSED", deducted ? List.of("#T03") : List.of(), deducted ? "테스트를 돌리지 않았다" : null);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("taskTitle", "주문 교착 고치기");
        m.put("taskType", "DEV");
        m.put("items", List.of(new ItemResult("control", "AI 통제력", 15, deducted ? 10 : 15, List.of(c))));
        return m;
    }

    private void answer(SummaryOutput out) {
        when(models.json(eq("claude-haiku-5-5"), anyString(), isNull(), anyString(), eq(SummaryOutput.class), anyInt(), isNull(), eq(ModelClient.CacheHint.OFF)))
                .thenReturn(new ModelClient.Result<>(out, 120, 40, 0));
    }

    @Test
    void 정상이면_summary와_summaryUsage가_들어간다() {
        answer(new SummaryOutput(" 질문이 구체적이었어요. ", "AI 코드를 실행 없이 넣었어요.", "실행 결과와 맞춰 본 뒤 제출해 보세요."));
        Map<String, Object> r = report(true);
        service.attach(r);

        assertThat(r.get("summary")).isEqualTo(Map.of("strength", "질문이 구체적이었어요.", "weakness", "AI 코드를 실행 없이 넣었어요.", "next", "실행 결과와 맞춰 본 뒤 제출해 보세요."));
        assertThat(r.get("summaryUsage")).isEqualTo(Map.of("model", "claude-haiku-5-5", "input", 120L, "output", 40L, "cachedInput", 0L));
    }

    @Test
    void 체크_결과와_어긋난_문장은_한_번_다시_만들고_그래도_어긋나면_summary_없이_끝난다() {
        answer(new SummaryOutput("질문이 구체적이었어요.", "통과한 C1 을 검증 안 했다고 썼어요.", "다음엔 실행해 보세요."));
        when(models.json(anyString(), anyString(), isNull(), anyString(), eq(NarrativeGuardService.GuardOutput.class), anyInt(), any(), any()))
                .thenReturn(new ModelClient.Result<>(new NarrativeGuardService.GuardOutput(
                        List.of(new NarrativeGuardService.Contradiction("weakness", "C1 은 PASSED"))), 10, 5, 0));
        Map<String, Object> r = report(false);
        service.attach(r);

        assertThat(r).doesNotContainKeys("summary", "summaryUsage");
        assertThat(r.get("summaryGuard")).isEqualTo(Map.of("regenerated", true, "dropped", List.of("weakness")));
        // 만드는 호출 두 번(처음, 다시) 모두 같은 모델 호출
        org.mockito.Mockito.verify(models, org.mockito.Mockito.times(2))
                .json(anyString(), anyString(), isNull(), anyString(), eq(SummaryOutput.class), anyInt(), any(), any(ModelClient.CacheHint.class));
    }

    @Test
    void 모델_호출이_실패하면_summary_없이_끝난다() {
        when(models.json(anyString(), anyString(), isNull(), anyString(), any(), anyInt(), any(), any(ModelClient.CacheHint.class))).thenThrow(new AiUnavailableException("연결 실패"));
        Map<String, Object> r = report(true);
        service.attach(r);

        assertThat(r).doesNotContainKeys("summary", "summaryUsage");
    }

    @Test
    void 형식이_틀리면_summary_없이_끝난다() {
        answer(new SummaryOutput("잘했어요.", " ", null));
        Map<String, Object> r = report(true);
        service.attach(r);

        assertThat(r).doesNotContainKeys("summary", "summaryUsage");
    }

    @Test
    void 꺼져_있으면_모델을_부르지_않는다() {
        new ReportSummaryService(models, false, "claude-haiku-5-5").attach(report(true));

        verify(models, never()).json(anyString(), anyString(), isNull(), anyString(), any(), anyInt(), any(), any(ModelClient.CacheHint.class));
    }

    @Test
    void 입력에는_감점_체크의_이유와_근거_턴이_들어가고_감점이_없으면_그렇게_적는다() {
        String withDeduction = ReportSummaryService.buildInput(report(true));
        assertThat(withDeduction).contains("주문 교착 고치기", "AI 통제력: 10/15", "AI 코드를 실행 없이 넣음", "테스트를 돌리지 않았다", "#T03", "상태 DEDUCTED");
        // 감점이 없는 체크는 PASSED 로 적혀, 요약이 감점처럼 말하지 않는다
        assertThat(ReportSummaryService.buildInput(report(false))).contains("상태 PASSED").doesNotContain("상태 DEDUCTED");
    }
}
