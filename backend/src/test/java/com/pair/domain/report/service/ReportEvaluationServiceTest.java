package com.pair.domain.report.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pair.domain.report.dto.EvaluationResponse;

class ReportEvaluationServiceTest {

    static final ObjectMapper JSON = new ObjectMapper();

    @Test
    void 순위와_백분위는_채점이_끝난_응시자_기준이고_동점은_같은_순위() {
        // 나 80, 다른 사람 90, 80, 50, 50 → 위 1명, 아래 2명, 전체 5명
        ReportEvaluationService.Position p = ReportEvaluationService.position(80, List.of(90, 80, 50, 50));
        assertThat(p.rank()).isEqualTo(2);
        assertThat(p.of()).isEqualTo(5);
        assertThat(p.percentile()).isEqualTo(40.0);
        // 아무도 점수가 없으면 나 혼자
        assertThat(ReportEvaluationService.position(10, List.of())).isEqualTo(new ReportEvaluationService.Position(1, 1, 0.0));
        // 동점 둘은 둘 다 1위
        assertThat(ReportEvaluationService.position(70, List.of(70, 30)).rank()).isEqualTo(1);
    }

    @Test
    void 제한_시간을_넘겼거나_종료_뒤_제출이면_자동_제출() {
        Instant end = Instant.parse("2026-12-03T10:00:00Z");
        assertThat(ReportEvaluationService.autoSubmitted(end.minusSeconds(600), end, 3600, 3600)).isTrue();
        assertThat(ReportEvaluationService.autoSubmitted(end, end, 1000, 3600)).isTrue();
        assertThat(ReportEvaluationService.autoSubmitted(end.minusSeconds(60), end, 1000, 3600)).isFalse();
        assertThat(ReportEvaluationService.autoSubmitted(null, end, 0, 0)).isFalse();
    }

    private static JsonNode report(String checkJson) throws Exception {
        return JSON.readTree("{\"items\":[{\"key\":\"delivery\",\"checks\":[" + checkJson + "]}]}");
    }

    @Test
    void 숨은_결함은_필수_테스트를_모두_통과하면_잡은_것() throws Exception {
        assertThat(ReportEvaluationService.hiddenFlawCaught(report("{\"code\":\"D1\",\"deducted\":0,\"status\":\"PASSED\"}"))).isTrue();
        assertThat(ReportEvaluationService.hiddenFlawCaught(report("{\"code\":\"D1\",\"deducted\":10,\"status\":\"DEDUCTED\"}"))).isFalse();
        assertThat(ReportEvaluationService.hiddenFlawCaught(report("{\"code\":\"D1\",\"deducted\":0,\"status\":\"SKIPPED\"}"))).isNull();
        assertThat(ReportEvaluationService.hiddenFlawCaught(report("{\"code\":\"D3\",\"deducted\":0,\"status\":\"PASSED\"}"))).isNull();
    }

    private static final Map<Integer, String> TURNS = Map.of(1, "첫 질문입니다", 2, "두 번째\n질문   입니다", 3, "세 번째");

    @Test
    void 근거_인용은_감점된_체크의_턴을_먼저_쓰고_대화_원문에서_꺼낸다() throws Exception {
        JsonNode item = JSON.readTree("{\"checks\":["
                + "{\"deducted\":0,\"evidence\":[\"#T01\"]},"
                + "{\"deducted\":2,\"evidence\":[\"#T02\",\"#T99\",\"NOTES.md\"]}]}");
        List<EvaluationResponse.Evidence> out = ReportEvaluationService.evidence(item, TURNS);
        // 감점 체크의 T02 만(원문에 없는 T99 와 파일명은 버림), 공백은 한 칸으로 정리
        assertThat(out).hasSize(1);
        assertThat(out.getFirst().turn()).isEqualTo(2);
        assertThat(out.getFirst().quote()).isEqualTo("두 번째 질문 입니다");
    }

    @Test
    void 만점인_역량은_점수를_받은_체크의_턴을_근거로_쓴다() throws Exception {
        JsonNode item = JSON.readTree("{\"checks\":[{\"deducted\":0,\"evidence\":[\"#T01\",\"#T03\"]}]}");
        assertThat(ReportEvaluationService.evidence(item, TURNS)).extracting(EvaluationResponse.Evidence::turn).containsExactly(1, 3);
        // 근거가 아예 없으면 빈 목록
        assertThat(ReportEvaluationService.evidence(JSON.readTree("{\"checks\":[{\"deducted\":0,\"evidence\":[]}]}"), TURNS)).isEmpty();
    }
}
