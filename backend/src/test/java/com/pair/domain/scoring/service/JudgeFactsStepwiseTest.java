package com.pair.domain.scoring.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.JsonNode;
import com.pair.domain.attempt.dto.ChatTurnStateDto;

/** 개발 K1: 요청마다 수정을 적용하고 실행으로 확인하며 나눠 진행한 것이 기록으로 분명할 때만 코드가 정한다 */
class JudgeFactsStepwiseTest {

    static final Instant T0 = Instant.parse("2026-12-01T00:00:00Z");

    /** 사용자 요청과 AI 답변이 번갈아 나오는 기록(요청은 홀수 턴, 답변은 짝수 턴) */
    static List<ChatTurnStateDto> turns(int userTurns) {
        List<ChatTurnStateDto> out = new ArrayList<>();
        for (int i = 1; i <= userTurns; i++) {
            out.add(new ChatTurnStateDto(2 * i - 1, "user", T0, "요청", null, null, null, null, null, null));
            out.add(new ChatTurnStateDto(2 * i, "ai", T0, "답변", "openai", "m", null, 1L, 1L, 1L));
        }
        return out;
    }

    static JsonNode chat(int turn) {
        return JudgeFactsServiceTest.event("{\"type\":\"chat\",\"turn\":" + turn + "}");
    }

    static JsonNode apply(int turn) {
        return JudgeFactsServiceTest.event("{\"type\":\"aiEdit\",\"action\":\"apply\",\"turn\":" + turn + ",\"index\":0,\"path\":\"src/A.java\"}");
    }

    static JsonNode run() {
        return JudgeFactsServiceTest.event("{\"type\":\"run\"}");
    }

    static JudgeFactsService.Facts facts(int userTurns, JsonNode... events) {
        return JudgeFactsService.of(turns(userTurns), List.of(events));
    }

    @Test
    void 요청_세_개가_모두_적용_뒤_실행으로_이어지면_K1을_보임으로_정한다() {
        var f = facts(3, chat(2), apply(2), run(), chat(4), apply(4), run(), chat(6), apply(6), run());
        assertThat(f.verifiedFixSteps()).isEqualTo(3);
        assertThat(JudgeFactsService.decided(f, true)).containsEntry("K1", true);
        assertThat(JudgeFactsService.reason("K1", true, f)).contains("3개 중 3개");
    }

    @Test
    void 마지막_요청이_설명뿐이어도_절반_이상이_수정과_확인이면_보임이다() {
        var f = facts(3, chat(2), apply(2), run(), chat(4), apply(4), run(), chat(6));
        assertThat(JudgeFactsService.decided(f, true)).containsEntry("K1", true);
    }

    @Test
    void 다음_요청_전에_실행하지_않은_적용은_확인한_단계로_세지_않는다() {
        var f = facts(3, chat(2), apply(2), chat(4), apply(4), run(), chat(6));
        assertThat(f.verifiedFixSteps()).isEqualTo(1);
        assertThat(JudgeFactsService.decided(f, true)).doesNotContainKey("K1");
    }

    @Test
    void 같은_답변의_수정을_여러_번_적용해도_한_단계다() {
        var f = facts(3, chat(2), apply(2), apply(2), run(), chat(4), chat(6));
        assertThat(f.verifiedFixSteps()).isEqualTo(1);
        assertThat(JudgeFactsService.decided(f, true)).doesNotContainKey("K1");
    }

    @Test
    void 요청이_둘뿐이면_원인_확인_단계가_있는지_몰라_모델이_판정한다() {
        var f = facts(2, chat(2), apply(2), run(), chat(4), apply(4), run());
        assertThat(JudgeFactsService.decided(f, true)).doesNotContainKey("K1");
    }

    @Test
    void 요청이_많고_확인한_단계가_일부뿐이면_모델이_판정한다() {
        var f = facts(6, chat(2), chat(4), chat(6), chat(8), apply(8), run(), chat(10), apply(10), run(), chat(12));
        assertThat(f.verifiedFixSteps()).isEqualTo(2);
        assertThat(JudgeFactsService.decided(f, true)).doesNotContainKey("K1");
    }

    @Test
    void 비개발은_정하지_않는다() {
        var f = facts(3, chat(2), apply(2), run(), chat(4), apply(4), run(), chat(6), apply(6), run());
        assertThat(JudgeFactsService.decided(f, false)).doesNotContainKey("K1");
    }

    @Test
    void 요청이_하나면_기존대로_안_보임이다() {
        var f = facts(1, chat(2), apply(2), run());
        assertThat(JudgeFactsService.decided(f, true)).containsEntry("K1", false);
    }
}
