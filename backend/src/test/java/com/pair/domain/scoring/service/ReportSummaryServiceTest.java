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

/** 3줄 요약 서비스: 가짜 ModelClient 로 정상, 모델 실패, 형식 틀림, 꺼짐을 본다 (실제 AI 호출 없음) */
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

    @SuppressWarnings("unchecked")
    private void answer(SummaryOutput out) {
        when(models.json(eq("claude-haiku-5-5"), anyString(), anyString(), eq(SummaryOutput.class), anyInt(), isNull()))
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
    void 모델_호출이_실패하면_summary_없이_끝난다() {
        when(models.json(anyString(), anyString(), anyString(), any(), anyInt(), any())).thenThrow(new AiUnavailableException("연결 실패"));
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

        verify(models, never()).json(anyString(), anyString(), anyString(), any(), anyInt(), any());
    }

    @Test
    void 입력에는_감점_체크의_이유와_근거_턴이_들어가고_감점이_없으면_그렇게_적는다() {
        String withDeduction = ReportSummaryService.buildInput(report(true));
        assertThat(withDeduction).contains("주문 교착 고치기", "AI 통제력: 10/15", "AI 코드를 실행 없이 넣음", "테스트를 돌리지 않았다", "#T03");
        assertThat(ReportSummaryService.buildInput(report(false))).contains("(감점 없음)");
    }
}
