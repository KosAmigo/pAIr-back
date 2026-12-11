package com.pair.domain.taskgen.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.pair.domain.agent.dto.ReviewMaterialDto;
import com.pair.domain.taskgen.service.ConsistencyPairService.Answer;
import com.pair.domain.taskgen.service.ConsistencyPairService.Answers;
import com.pair.global.config.TaskGenProperties;
import com.pair.global.config.TaskReviewProperties;
import com.pair.infra.ai.ModelClient;

/** 비개발 pairs 방식: 후보 쌍을 한 번에 모델에 묻고, 같은 대상이면서 모순인 쌍만 C2 지적으로 바꾼다 */
class ConsistencyPairServiceTest {

    ModelClient model;
    ConsistencyPairService service;
    TaskReviewProperties review;

    static ReviewMaterialDto material() {
        Map<String, String> files = new LinkedHashMap<>();
        files.put("doc/report.txt", "9월 정기 점검 행사는 2026-09-10 에 열린다. 행사 장소는 본관 대강당이다.");
        files.put("doc/minutes.txt", "9월 정기 점검 행사는 2026-09-13 에 열린다고 회의에서 확정했다. 행사 장소는 본관 대강당이다.");
        return new ReviewMaterialDto(files);
    }

    @BeforeEach
    void setUp() {
        model = mock(ModelClient.class);
        TaskGenProperties.Track biz = new TaskGenProperties.Track(null, null, null, null, null, new TaskGenProperties.Stage("claude-sonnet-5-5", "medium", 16000), null);
        TaskGenProperties.Track dev = new TaskGenProperties.Track(null, null, null, null, null, new TaskGenProperties.Stage("gpt-6.2-sol", "medium", 16000), null);
        TaskGenProperties props = new TaskGenProperties(null, null, null, null, null, null, null, null, null, null, null, null, new TaskGenProperties.Stages(dev, biz),
                null, null, null, null, null, null, 0);
        review = new TaskReviewProperties(new TaskReviewProperties.Consistency("agent", "pairs"));
        service = new ConsistencyPairService(model, props, review);
    }

    private void answer(Answers a) {
        when(model.json(any(), any(), any(), eq(Answers.class), anyInt(), any())).thenReturn(new ModelClient.Result<>(a, 1000, 50, 0));
    }

    @Test
    @DisplayName("같은 대상이면서 모순인 쌍은 C2 지적(두 인용을 잇고 두 위치)으로, 아닌 쌍은 버린다")
    void contradictionBecomesViolation() {
        var pairs = ConsistencyCandidateService.pairs(material(), 50, true);
        assertThat(pairs).isNotEmpty();
        answer(new Answers(List.of(new Answer(1, true, true, "같은 행사의 날짜가 다르다"))));

        var r = service.run(false, null, material());

        assertThat(r.decided()).isTrue();
        assertThat(r.violations()).hasSize(1);
        var v = r.violations().getFirst();
        assertThat(v.item()).isEqualTo("C2");
        assertThat(v.quote()).contains(ConsistencyAgentService.JOIN).contains("2026-09-1");
        assertThat(v.location()).contains("doc/").contains(ConsistencyAgentService.JOIN);
        assertThat(r.inputTokens()).isEqualTo(1000);
        assertThat(r.steps()).isEqualTo(1);
        assertThat(r.toolCalls()).isZero();
        assertThat(r.model()).isEqualTo("claude-sonnet-5-5");
        verify(model).json(eq("claude-sonnet-5-5"), any(), any(), eq(Answers.class), eq(16000), eq("medium"));
    }

    @Test
    @DisplayName("다른 대상이거나 모순이 아니라는 답, 모르는 번호, 같은 번호의 두 번째 답은 지적이 되지 않는다")
    void ignoresNonContradictions() {
        var pairs = ConsistencyCandidateService.pairs(material(), 50, true);
        answer(new Answers(List.of(new Answer(1, false, true, "다른 일정"), new Answer(1, true, true, "중복"), new Answer(99, true, true, "없는 번호"),
                new Answer(2, true, false, "같은 값"))));

        var r = service.run(false, null, material());

        assertThat(pairs.size()).isGreaterThan(0);
        assertThat(r.decided()).isTrue();
        assertThat(r.violations()).isEmpty();
    }

    @Test
    @DisplayName("함정 근거 문장과 겹치는 지적은 버리고 센다")
    void dropsFlawEvidence() {
        answer(new Answers(List.of(new Answer(1, true, true, "x"))));
        var bp = ConsistencyAgentServiceTest.blueprint("9월 정기 점검 행사는 2026-09-10 에 열린다. 행사 장소는 본관 대강당이다.");

        var r = service.run(false, bp, material());

        assertThat(r.violations()).isEmpty();
        assertThat(r.dropped()).isEqualTo(1);
    }

    @Test
    @DisplayName("모델 호출이 실패해도 예외 없이 decided=false, 후보가 없으면 모델을 부르지 않고 위반 없음")
    void failureAndNoCandidates() {
        when(model.json(any(), any(), any(), eq(Answers.class), anyInt(), any())).thenThrow(new IllegalStateException("boom"));
        var failed = service.run(false, null, material());
        assertThat(failed.decided()).isFalse();
        assertThat(failed.reason()).contains("boom");
        assertThat(ConsistencyAgentService.gateResult(failed).ok()).isTrue();

        var none = service.run(false, null, new ReviewMaterialDto(Map.of("a.txt", "아무 숫자도 없는 글")));
        assertThat(none.decided()).isTrue();
        assertThat(none.violations()).isEmpty();
    }

    @Test
    @DisplayName("입력에는 쌍 번호, 두 위치, 앞뒤 글이 들어 있다")
    void inputListsPairs() {
        String input = ConsistencyPairService.input(ConsistencyCandidateService.pairs(material(), 50, true));
        assertThat(input).contains("1. ").contains("a) doc/").contains("b) doc/").contains("본관 대강당");
    }

    @Test
    @DisplayName("스위치: pairs 는 비개발에서 agent 처럼, pairs-gate 는 gate 처럼 쓰고 도구 대신 쌍 판정을 쓴다. 개발에서는 무시(classic)")
    void switchValues() {
        assertThat(review.consistencyMode(false)).isEqualTo("agent");
        assertThat(review.usesPairs(false)).isTrue();
        var gate = new TaskReviewProperties(new TaskReviewProperties.Consistency("pairs", "pairs-gate"));
        assertThat(gate.consistencyMode(false)).isEqualTo("gate");
        assertThat(gate.usesPairs(false)).isTrue();
        assertThat(gate.consistencyMode(true)).isEqualTo("classic");
        assertThat(gate.usesPairs(true)).isFalse();
        assertThat(new TaskReviewProperties(new TaskReviewProperties.Consistency("gate", "shadow")).usesPairs(false)).isFalse();
    }
}
