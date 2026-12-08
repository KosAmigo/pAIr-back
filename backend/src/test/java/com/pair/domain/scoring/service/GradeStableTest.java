package com.pair.domain.scoring.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pair.domain.attempt.dto.ChatTurnStateDto;
import com.pair.domain.scoring.service.RubricService.Check;
import com.pair.domain.scoring.service.ScoringService.CheckOutcome;
import com.pair.domain.scoring.service.ScoringService.CheckVerdict;
import com.pair.infra.ai.Judge;

/** 채점 흔들림 줄이기: 표 가중치, 코드가 센 사실로 정하는 체크 */
class GradeStableTest {

    static final ObjectMapper JSON = new ObjectMapper();
    static final Instant T0 = Instant.parse("2026-12-01T00:00:00Z");

    record Stub(String name) implements Judge {
        public String model() {
            return name + "-model";
        }

        public <T> Result<T> judge(String system, String cachedPrefix, String user, Class<T> type) {
            throw new UnsupportedOperationException();
        }
    }

    static Check check(String code) {
        return AdditiveRubricService.DEV.stream().filter(c -> c.code().equals(code)).findFirst().orElseThrow();
    }

    static CheckVerdict v(String code, boolean shown) {
        return new CheckVerdict(code, shown, 0, shown ? List.of("#T01") : List.of(), "이유");
    }

    /** claude 2표 + openai 2표 (앞에서부터 shownClaude, shownOpenai 표가 보임) */
    static Map<Judge, Map<String, CheckVerdict>> votes(String code, int shownClaude, int shownOpenai) {
        Judge c1 = new Stub("claude");
        Judge c2 = new ScoringService.Repeated(c1, 2);
        Judge o1 = new Stub("openai");
        Judge o2 = new ScoringService.Repeated(o1, 2);
        Map<Judge, Map<String, CheckVerdict>> m = new LinkedHashMap<>();
        m.put(c1, Map.of(code, v(code, shownClaude >= 1)));
        m.put(c2, Map.of(code, v(code, shownClaude >= 2)));
        m.put(o1, Map.of(code, v(code, shownOpenai >= 1)));
        m.put(o2, Map.of(code, v(code, shownOpenai >= 2)));
        return m;
    }

    @Test
    void OpenAI_표가_Claude_표보다_무겁게_세어진다() {
        assertThat(ScoringService.voteWeight(new Stub("claude"))).isEqualTo(1.0);
        assertThat(ScoringService.voteWeight(new ScoringService.Repeated(new Stub("claude"), 2))).isEqualTo(1.0);
        assertThat(ScoringService.voteWeight(new ScoringService.Repeated(new Stub("openai"), 2))).isEqualTo(AdditiveRubricService.OPENAI_VOTE_WEIGHT);
    }

    @Test
    void Claude_표가_갈려도_OpenAI가_같으면_점수_차이가_작다() {
        // K1 6점: OpenAI 둘 다 안 보임이면 Claude 2표가 보여도 6 x 2/8 = 1.5 → 2점, 1표면 6 x 1/8 → 1점
        int none = ScoringService.combineAdditive(check("K1"), votes("K1", 0, 0), ScoringService::voteWeight).deducted();
        int one = ScoringService.combineAdditive(check("K1"), votes("K1", 1, 0), ScoringService::voteWeight).deducted();
        int two = ScoringService.combineAdditive(check("K1"), votes("K1", 2, 0), ScoringService::voteWeight).deducted();
        assertThat(none).isEqualTo(6);
        assertThat(none - one).isEqualTo(1);
        assertThat(one - two).isEqualTo(1);
        // 같은 경우 동일 가중치면 6 x 1/4씩 차이가 난다
        int equalNone = ScoringService.combineAdditive(check("K1"), votes("K1", 0, 0)).deducted();
        int equalTwo = ScoringService.combineAdditive(check("K1"), votes("K1", 2, 0)).deducted();
        assertThat(equalNone - equalTwo).isEqualTo(3);
    }

    @Test
    void OpenAI_두_표만_보여도_큰_감점은_가중_과반이라_깎는다() {
        CheckOutcome r = ScoringService.combineAdditive(check("S1"), votes("S1", 0, 2), ScoringService::voteWeight);
        assertThat(r.deducted()).isEqualTo(4); // round(5 x 6/8)
        assertThat(ScoringService.combineAdditive(check("S1"), votes("S1", 2, 0), ScoringService::voteWeight).deducted()).isZero();
    }

    static ChatTurnStateDto user(int turn, String text) {
        return new ChatTurnStateDto(turn, "user", T0, text, null, null, null, null, null, null);
    }

    static ChatTurnStateDto ai(int turn, String... attachments) {
        StringBuilder content = new StringBuilder("질문");
        for (String a : attachments) content.append("<attachment name=\"").append(a).append("\">내용</attachment>");
        var req = new ChatTurnStateDto.AssistantRequest("m", 100, null, "s", List.of(new ChatTurnStateDto.Message("user", content.toString())));
        return new ChatTurnStateDto(turn, "ai", T0, "답", "openai", "m", req, 1L, 1L, 1L);
    }

    static JsonNode event(String json) {
        try {
            return JSON.readTree(json);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    void 첨부는_쪽_범위를_뺀_이름으로_세고_A2는_모델이_판정한다() {
        var f = JudgeFactsService.of(List.of(user(1, "이 함수 봐줘"), ai(2, "src/A.java"), user(3, "다음"), ai(4, "src/B.java(1-2쪽)")), List.of());
        assertThat(f.attachedFiles()).containsExactly("src/A.java", "src/B.java");
        assertThat(f.maxAttachedInOneTurn()).isEqualTo(1);
        assertThat(JudgeFactsService.decided(f, true)).doesNotContainKey("A2");
    }

    @Test
    void 요청이_하나면_좁혀_묻기와_단계_나누기는_안_보이고_두_번_넘으면_S3은_해당하지_않는다() {
        var one = JudgeFactsService.of(List.of(user(1, "해줘"), ai(2)), List.of());
        assertThat(JudgeFactsService.decided(one, false)).containsEntry("A4", false).containsEntry("K1", false).containsEntry("K2", false)
                .doesNotContainKey("S3");
        var three = JudgeFactsService.of(List.of(user(1, "a"), ai(2), user(3, "b"), ai(4), user(5, "c"), ai(6)), List.of());
        assertThat(JudgeFactsService.decided(three, false)).containsEntry("S3", false).doesNotContainKey("K1");
    }

    @Test
    void 적용_뒤_실행이_있으면_개발_V1은_보임_실행이_없으면_안_보임이다() {
        var turns = List.of(user(1, "고쳐줘"), ai(2));
        var apply = event("{\"type\":\"aiEdit\",\"action\":\"apply\",\"turn\":2}");
        var run = event("{\"type\":\"run\",\"compiled\":true,\"passed\":1,\"failed\":0}");
        assertThat(JudgeFactsService.decided(JudgeFactsService.of(turns, List.of(apply, run)), true)).containsEntry("V1", true);
        assertThat(JudgeFactsService.decided(JudgeFactsService.of(turns, List.of(apply)), true)).containsEntry("V1", false);
        // 실행이 먼저고 적용이 나중이면 모델이 본다
        assertThat(JudgeFactsService.decided(JudgeFactsService.of(turns, List.of(run, apply)), true)).doesNotContainKey("V1");
        // 비개발 V1(자료 대조)은 사실로 정하지 않는다
        assertThat(JudgeFactsService.decided(JudgeFactsService.of(turns, List.of()), false)).doesNotContainKey("V1");
    }

    @Test
    void 확정값_문장에_센_숫자가_들어간다() {
        var f = JudgeFactsService.of(List.of(user(1, "a"), ai(2, "src/A.java")), List.of(event("{\"type\":\"run\"}")));
        String text = JudgeFactsService.text(f, 5, true);
        assertThat(text).contains("요청: 1개").contains("src/A.java").contains("테스트 실행 1번").contains("확정값");
    }
}
