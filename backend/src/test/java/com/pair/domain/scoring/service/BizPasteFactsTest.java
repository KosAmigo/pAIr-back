package com.pair.domain.scoring.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

import com.pair.domain.attempt.dto.ChatTurnStateDto;
import com.pair.domain.scoring.service.RubricService.Check;

/** 비개발: 과제 설명을 붙여 넣은 요청은 A3 근거가 아니고, F1/F3 는 후속 답변만 본다 */
class BizPasteFactsTest {

    static final Instant T0 = Instant.parse("2026-12-01T00:00:00Z");
    static final String TASK = "생활용품 판매사에서 월별 상품 매출표와 정산 자료의 수치 차이를 검토하고 있습니다.\n"
            + "담당자로서 매출 대조 결과와 부대비용을 정리하고 상품 담당자에게 설명할 계획을 마련해 회신 메일을 작성하세요.\n"
            + "매출 차이 설명을 언제 공유할지를 정하고 근거를 설명하세요.\n";

    static ChatTurnStateDto user(int turn, String text) {
        return new ChatTurnStateDto(turn, "user", T0, text, null, null, null, null, null, null);
    }

    static ChatTurnStateDto ai(int turn) {
        return new ChatTurnStateDto(turn, "ai", T0, "답", "openai", "m", null, 1L, 1L, 1L);
    }

    @Test
    void 과제_설명에_해줘만_붙인_요청은_붙여넣기_턴() {
        var turns = List.of(user(1, TASK + "해줘"), ai(2));
        assertThat(JudgeFactsService.taskPasteTurns(turns, TASK)).containsExactly(1);
    }

    @Test
    void 줄바꿈과_기호가_달라도_붙여넣기로_본다() {
        String reflowed = TASK.replace("\n", " ").replace("하고", "하고,") + " 부탁해요!";
        assertThat(JudgeFactsService.taskPasteTurns(List.of(user(1, reflowed)), TASK)).containsExactly(1);
    }

    @Test
    void 자기_말로_범위를_정한_요청은_붙여넣기가_아니다() {
        var turns = List.of(user(1, "9월 매출표에서 상품별 합계만 표로 3줄 요약해 주세요. 정산 자료와 차이 나는 상품은 따로 표시해 주세요."), ai(2));
        assertThat(JudgeFactsService.taskPasteTurns(turns, TASK)).isEmpty();
    }

    @Test
    void 짧은_글은_붙여넣기가_아니다() {
        assertThat(JudgeFactsService.taskPasteTurns(List.of(user(1, "매출 차이 설명")), TASK)).isEmpty();
    }

    @Test
    void 요청이_전부_붙여넣기면_A3를_코드가_안_보임으로_정한다() {
        assertThat(JudgeFactsService.decidedPaste(Set.of(1), 1)).containsEntry("A3", false);
        assertThat(JudgeFactsService.decidedPaste(Set.of(1, 3), 2)).containsEntry("A3", false);
    }

    @Test
    void 붙여넣기_말고_다른_요청이_있으면_A3는_모델이_판정한다() {
        assertThat(JudgeFactsService.decidedPaste(Set.of(1), 2)).doesNotContainKey("A3");
        assertThat(JudgeFactsService.decidedPaste(Set.of(), 0)).isEmpty();
    }

    @Test
    void 붙여넣기_턴은_확정값에_근거에서_빼라고_적는다() {
        assertThat(JudgeFactsService.pasteText(Set.of(1))).contains("#T01").contains("A1").contains("A3");
        assertThat(JudgeFactsService.pasteText(Set.of())).isEmpty();
    }

    @Test
    void F1_F3_후속_입력에는_질문과_답만_있다() {
        List<Check> checks = AdditiveRubricService.BIZ.stream().filter(c -> AdditiveRubricService.BIZ_FOLLOW_UP_ONLY.contains(c.code())).toList();
        String body = ScoringService.followUpBody(checks, List.of("한계는?", "확인한 것은?"), List.of("환율 때문에 오차가 날 수 있어요", " "));
        assertThat(body).contains("후속 Q1. 한계는?").contains("A. 환율 때문에 오차가 날 수 있어요").contains("(무응답)")
                .contains("F1, F3").doesNotContain("# 대화 기록").doesNotContain("# 최종 제출 파일");
    }

    @Test
    void 비개발_F1_F3는_후속_답변만_보라고_적고_개발은_그대로다() {
        for (String code : List.of("F1", "F3")) {
            String biz = AdditiveRubricService.BIZ.stream().filter(c -> c.code().equals(code)).findFirst().orElseThrow().judgeHint();
            String dev = AdditiveRubricService.DEV.stream().filter(c -> c.code().equals(code)).findFirst().orElseThrow().judgeHint();
            assertThat(biz).contains("후속 질문 답변만").doesNotContain("산출물에서").doesNotContain("산출물 중");
            assertThat(dev).doesNotContain("후속 질문 답변만");
        }
    }
}
