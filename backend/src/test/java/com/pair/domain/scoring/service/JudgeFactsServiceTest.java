package com.pair.domain.scoring.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pair.domain.attempt.dto.ChatTurnStateDto;
import com.pair.infra.sandbox.CodeRunner.TestCase;

/** 개발 S1(AI가 낸 틀린 코드를 남김)을 적용한 AI 수정과 숨은 필수 사례 결과로 정하는 규칙 */
class JudgeFactsServiceTest {

    static final ObjectMapper JSON = new ObjectMapper();
    static final Instant T0 = Instant.parse("2026-12-01T00:00:00Z");
    static final String PATH = "src/shop/Order.java";
    static final String AI_REPLY = """
            고쳤습니다.

            ```edit path=src/shop/Order.java
            <<<<<<< SEARCH
            return total;
            =======
            int fee = rate(total);
            return total + fee;
            >>>>>>> REPLACE
            ```
            """;

    static final List<ChatTurnStateDto> TURNS = List.of(
            new ChatTurnStateDto(1, "user", T0, "합계 구해줘", null, null, null, null, null, null),
            new ChatTurnStateDto(2, "ai", T0, AI_REPLY, "openai", "m", null, 1L, 1L, 1L));

    static JsonNode event(String json) {
        try {
            return JSON.readTree(json);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    static JsonNode apply() {
        return event("{\"type\":\"aiEdit\",\"action\":\"apply\",\"turn\":2,\"index\":0,\"path\":\"" + PATH + "\"}");
    }

    static JsonNode save(String path) {
        return event("{\"type\":\"save\",\"path\":\"" + path + "\"}");
    }

    static TestCase tc(String name, boolean passed) {
        return new TestCase(name, passed, null);
    }

    static JudgeFactsService.Facts facts(List<JsonNode> events, String finalCode, List<TestCase> hidden) {
        return JudgeFactsService.of(TURNS, events, Map.of(PATH, finalCode), hidden);
    }

    static final String KEPT_CODE = "int fee = rate(total);\nreturn total + fee;\n";
    static final String REWRITTEN_CODE = "return total;\n";

    @Test
    void 남은_AI_줄과_필수_사례_실패를_센다_선택_사례는_뺀다() {
        var f = facts(List.of(apply(), save(PATH)), KEPT_CODE, List.of(tc("required_1", false), tc("required_2", true), tc("optional_1", false)));
        assertThat(f.keptAiLines()).isEqualTo(2);
        assertThat(f.keptAiFiles()).containsExactly(PATH);
        assertThat(f.requiredTotal()).isEqualTo(2);
        assertThat(f.requiredFailed()).isEqualTo(1);
        assertThat(f.ownCodeEdits()).isFalse();
    }

    @Test
    void 응시자가_AI_수정을_다시_고쳐_조각이_사라지면_남은_줄은_0이다() {
        var f = facts(List.of(apply(), save(PATH)), REWRITTEN_CODE, List.of(tc("required_1", false)));
        assertThat(f.keptAiLines()).isZero();
    }

    @Test
    void 남은_조각이_있고_필수_사례가_실패하고_고친_곳이_AI_수정뿐이면_S1이_걸린다() {
        var f = facts(List.of(apply(), save(PATH)), KEPT_CODE, List.of(tc("required_1", false), tc("required_2", true)));
        assertThat(JudgeFactsService.decided(f, true)).containsEntry("S1", true);
        assertThat(JudgeFactsService.reason("S1", true, f)).contains("2줄").contains(PATH).contains("2개 중 1개가 실패");
    }

    @Test
    void 필수_사례를_모두_통과하면_선택_사례가_실패해도_S1은_안_걸린다() {
        var f = facts(List.of(apply(), save(PATH)), KEPT_CODE, List.of(tc("required_1", true), tc("optional_1", false)));
        assertThat(JudgeFactsService.decided(f, true)).containsEntry("S1", false);
        assertThat(JudgeFactsService.reason("S1", false, f)).contains("모두 통과");
    }

    @Test
    void 적용한_AI_수정이_없으면_S1은_안_걸린다() {
        var f = facts(List.of(save(PATH)), KEPT_CODE, List.of(tc("required_1", false)));
        assertThat(JudgeFactsService.decided(f, true)).containsEntry("S1", false);
        assertThat(JudgeFactsService.reason("S1", false, f)).contains("적용하지 않아");
    }

    @Test
    void 적용한_AI_수정이_최종_제출에_남지_않았으면_S1은_안_걸린다() {
        var f = facts(List.of(apply(), save(PATH)), REWRITTEN_CODE, List.of(tc("required_1", false)));
        assertThat(JudgeFactsService.decided(f, true)).containsEntry("S1", false);
        assertThat(JudgeFactsService.reason("S1", false, f)).contains("남아 있지 않음");
    }

    @Test
    void 응시자가_소스를_직접_고쳤으면_실패가_AI_조각_탓인지_몰라_모델이_판정한다() {
        var f = facts(List.of(apply(), save(PATH), save(PATH)), KEPT_CODE, List.of(tc("required_1", false)));
        assertThat(f.ownCodeEdits()).isTrue();
        assertThat(JudgeFactsService.decided(f, true)).doesNotContainKey("S1");
    }

    @Test
    void 숨은_사례를_돌리지_못했으면_모델이_판정한다() {
        var f = facts(List.of(apply(), save(PATH)), KEPT_CODE, null);
        assertThat(f.requiredTotal()).isZero();
        assertThat(JudgeFactsService.decided(f, true)).doesNotContainKey("S1");
    }

    @Test
    void 최종_코드를_모르면_적용이_있는_응시는_모델이_판정하고_비개발은_정하지_않는다() {
        var f = JudgeFactsService.of(TURNS, List.of(apply()));
        assertThat(JudgeFactsService.decided(f, true)).doesNotContainKey("S1");
        assertThat(JudgeFactsService.decided(facts(List.of(apply(), save(PATH)), KEPT_CODE, List.of(tc("required_1", false))), false))
                .doesNotContainKey("S1");
    }

    @Test
    void 판정_입력에_남은_줄과_필수_사례_결과가_확정값으로_들어간다() {
        var f = facts(List.of(apply(), save(PATH)), KEPT_CODE, List.of(tc("required_1", false), tc("required_2", true)));
        assertThat(JudgeFactsService.text(f, 3, true)).contains("그대로 남은 줄: 2줄").contains(PATH).contains("숨은 필수 사례: 2개 중 1개 실패");
    }
}
