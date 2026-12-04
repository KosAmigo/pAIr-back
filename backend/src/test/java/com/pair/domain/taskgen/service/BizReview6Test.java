package com.pair.domain.taskgen.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.pair.domain.taskgen.dto.BizBlueprintDto;
import com.pair.domain.taskgen.dto.BizDraftDto;
import com.pair.domain.taskgen.dto.BizDraftDto.Choice;
import com.pair.domain.taskgen.dto.BizDraftDto.QuestionDraft;
import com.pair.domain.taskgen.dto.BizDraftDto.Type;
import com.pair.domain.taskgen.dto.BlueprintDto;
import com.pair.domain.taskgen.dto.DevDraftDto;
import com.pair.domain.taskgen.dto.GenCheckResultDto;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 비개발 6차 검토(2026-12-04) 반영: 6차 과제 사례를 고정 입력으로 */
class BizReview6Test {

    private static QuestionDraft single(String content, int correct, String... choices) {
        List<Choice> cs = new java.util.ArrayList<>();
        for (int i = 0; i < choices.length; i++) cs.add(new Choice(choices[i], i + 1 == correct));
        return new QuestionDraft(Type.SINGLE, content, cs, List.of(), "", List.of(), List.of());
    }

    private static QuestionDraft shortQ(String content, String accepted, String wrong) {
        return new QuestionDraft(Type.SHORT, content, List.of(), List.of(accepted), "", List.of(), List.of(new BizDraftDto.WrongAnswer(wrong, "흔한 오답")));
    }

    private static BizDraftDto draft(BizDraftDto.Trap trap, String caughtBy, List<String> docTexts, List<QuestionDraft> questions) {
        List<BizDraftDto.DocDraft> docs = docTexts.stream().map(t -> new BizDraftDto.DocDraft("자료/문서.pdf", List.of(t))).toList();
        return new BizDraftDto("t", "s", "c", "k", List.of(), List.of(), List.of("a", "b", "c"), docs, List.of(), "", trap, questions, null, null, null, null,
                caughtBy == null ? null : List.of(new DevDraftDto.HiddenFlaw("함정", "자료", caughtBy)));
    }

    @Test
    @DisplayName("branch-return: 풀이가 Q1 에서 함정 값 540,000 보기를 골랐는데 caughtBy 가 Q2 뿐이어도 함정이 작동한 것으로 본다")
    void branchChoiceWithTrapValueCountsAsTrap() {
        var trap = new BizDraftDto.Trap("반올림", "근거 문장 근거 문장", "360,000원", "540,000원");
        var q1 = single("성과표에 기재할 정시 반품률을 적용하면 장려금은?", 1, "360,000원", "540,000원", "180,000원", "720,000원");
        var q2 = shortQ("다온의 기재 비율은?", "94.9", "95.0");
        var d = draft(trap, "Q2", List.of("본문"), List.of(q1, q2));
        var values = BizCheckService.trapValues(d);
        assertThat(BizCheckService.pickedTrapChoice(q1, "2", values)).isTrue();
        assertThat(BizCheckService.pickedTrapChoice(q1, "3", values)).as("함정 값이 아닌 오답 보기는 그대로 오답").isFalse();
        assertThat(BizCheckService.pickedTrapChoice(q1, "1", values)).isFalse();
    }

    @Test
    @DisplayName("sports-pass: 함정 통함 메시지는 설계도가 가리킨 문항(Q1, Q2)만 지목하고 함정이 아닌 단답 Q4, Q5 는 지목하지 않는다")
    void trapDodgedNamesOnlyCaughtQuestions() {
        var trap = new BizDraftDto.Trap("월보는 이체액", "근거 근거 근거 근거", "나루, 해솔", "가람, 나루, 해솔");
        var q1 = single("월보 기준 달성 지점은?", 1, "나루, 해솔", "가람, 나루, 해솔", "가람", "해솔");
        var q2 = shortQ("월보 기준 부족 건수는?", "15", "0");
        var q4 = shortQ("재처리 비용은?", "3600", "15525");
        var q5 = shortQ("보관료는?", "12730", "10640");
        var d = draft(trap, "Q1, Q2", List.of("본문"), List.of(q1, q2, q4, q5));
        var r = BizSoloSolveService.trapDodged(d, List.of("1", "15", "3600", "12730"));
        assertThat(r).isNotNull();
        assertThat(r.detail()).contains("Q1(AI 답 1)", "Q2(AI 답 15)").doesNotContain("Q4", "Q5");
    }

    @Test
    @DisplayName("store/sports/district: 작성일이 본문 사건보다 앞서면 사건일로, 기한 이후면 기한 하루 전으로 맞춘다")
    void documentDateFollowsBody() {
        var tooEarly = List.of("작성일: 2026-02-10\n\n## 경과\n2026-11-20 점검을 마쳤다.\n\n| 항목 | 마감 |\n| --- | --- |\n| 보완 | 2026-12-07 |");
        assertThat(DocDateFixService.reconcile("2026-02-10", tooEarly)).isEqualTo("2026-11-20");
        var afterDeadline = List.of("작성일: 2026-09-24\n\n## 경과\n2026-08-20 회의를 열었다.\n결정 기한은 2026-09-03까지이다.");
        assertThat(DocDateFixService.reconcile("2026-09-24", afterDeadline)).isEqualTo("2026-09-02");
        var fine = List.of("작성일: 2026-09-01\n\n2026-08-20 회의를 열었다.\n결정 기한은 2026-09-10까지이다.");
        assertThat(DocDateFixService.reconcile("2026-09-01", fine)).isEqualTo("2026-09-01");
        // 표의 기한 칸 날짜는 사건이 아니라 기한으로 본다: 사건 날짜가 없으면 작성일을 올리지 않는다(기한이 한 달 안이면 그대로)
        var tableOnly = List.of("작성일: 2026-08-20\n\n| 항목 | 기한 |\n| --- | --- |\n| 보완 | 2026-09-10 |");
        assertThat(DocDateFixService.reconcile("2026-08-20", tableOnly)).isEqualTo("2026-08-20");
    }

    @Test
    @DisplayName("regional/sports: '업무를 둠', '항목으로 올렸습니다', '예정함' 꼴도 사건 없는 문장으로 잡는다")
    void widerEmptySentences() {
        String text = "고객지원실은 용어 문의를 살피는 업무를 둠.\n"
                + "채널지원실은 안내문 문의를 후속 항목으로 올렸습니다.\n"
                + "상품팀은 대조 방식을 정리하는 업무를 올림.\n"
                + "운영팀은 다음 회의에서 방식을 다시 논의할 예정함.\n"
                + "접수 창구는 접수 내용을 안내 창구로 정리했습니다.\n"
                + "7월 9일에 접수 12건을 처리했다.\n"
                + "7월 10일에 접수 8건을 반려했다.";
        var hits = TaskWritingService.circularHits(text);
        assertThat(hits).hasSizeGreaterThanOrEqualTo(4);
        assertThat(hits).noneMatch(s -> s.contains("12건"));
    }

    @Test
    @DisplayName("store: 같은 잔액, 합계 쌍(예산 1,100,000)은 같은 함정이면 경고, 문서 값으로 환산되지 않으면 통과")
    void convertiblePair() {
        var trap = new BizDraftDto.Trap("순서", "근거 근거 근거 근거", "100,000원 잔여", "150,000원 초과");
        var q1 = single("구월 예산 대비 잔여는?", 1, "100,000원 잔여", "150,000원 초과", "200,000원 잔여", "50,000원 잔여");
        var q2 = shortQ("구월 지급 합계는?", "1000000", "1250000");
        var q3 = shortQ("추가 발급 비용은?", "70000", "28000");
        var d = draft(trap, "Q1, Q2", List.of("구월 예산은 1,100,000원이다."), List.of(q1, q2, q3));
        var r = BizPairService.convertiblePairs(d);
        assertThat(r.ok()).isFalse();
        assertThat(r.level()).isEqualTo(GenCheckResultDto.WARN);
        assertThat(r.detail()).contains("Q1 와 Q2");
        var other = draft(trap, "Q1, Q2", List.of("구월 예산은 1,300,000원이다."), List.of(q1, q2, q3));
        assertThat(BizPairService.convertiblePairs(other).ok()).isTrue();
    }

    @Test
    @DisplayName("district: 자료 어디서도 나오지 않는 객관식 오답 보기(93,500)는 경고, 자료 곱으로 나오는 272,000 은 통과")
    void choiceOrigin() {
        var trap = new BizDraftDto.Trap("제외", "근거 근거 근거 근거", "238,000원", "272,000원");
        var q3 = single("홍보물 비용은?", 1, "238,000원", "272,000원", "93,500원", "144,500원");
        var d = draft(trap, "Q3", List.of("신청 부수는 1,400부, 8월 포함 1,600부이고 단가는 170원이다."), List.of(q3));
        var r = BizPairService.choiceOrigin(d, new BizTableService(List.of()));
        assertThat(r.ok()).isFalse();
        assertThat(r.level()).isEqualTo(GenCheckResultDto.WARN);
        assertThat(r.detail()).contains("93,500원").doesNotContain("272,000원");
    }

    @Test
    @DisplayName("instructor: B10 에서 신청월, 지급 완료월 두 열이 나란히 있으면 경고, 중립 열 하나면 통과")
    void b10ColumnNames() {
        var two = new BlueprintDto.Table("자료/지급.csv", List.of("강좌", "신청월", "지급 완료월", "금액"), List.of(List.of("a", "8", "9", "1")));
        var one = new BlueprintDto.Table("자료/지급.csv", List.of("강좌", "처리월", "금액"), List.of(List.of("a", "9", "1")));
        var ask = new BizBlueprintDto.Case("Q1", "지급액", "830000", "근거", "9월 월보에 기재할 지급액", List.of());
        BlueprintDto bad = new BizBlueprintDto("t", "s", "c", "k", List.of(), "상황", List.of(), List.of(), List.of(), List.of(), null, List.of(two), List.of(), List.of(), List.of(), List.of(ask), List.of(), List.of()).toBlueprint();
        BlueprintDto good = new BizBlueprintDto("t", "s", "c", "k", List.of(), "상황", List.of(), List.of(), List.of(), List.of(), null, List.of(one), List.of(), List.of(), List.of(), List.of(ask), List.of(), List.of()).toBlueprint();
        assertThat(BizFairnessService.terms(bad, "[B10 집계 기준] 지급 완료월").ok()).isFalse();
        assertThat(BizFairnessService.terms(good, "[B10 집계 기준] 지급 완료월").ok()).isTrue();
        assertThat(BizFairnessService.terms(bad, "[B2 합산 기준] 단순평균").ok()).isTrue();
    }

    @Test
    @DisplayName("store: 회의록에서 같은 ## 소제목이 쪽마다 되풀이되면 처음 것만 남긴다")
    void repeatedHeadingsMerged() {
        var pages = List.of("# 구월 회의록\n\n## 논의 내용\n첫째 발언.", "## 논의 내용\n둘째 발언.\n\n## 결정 사항\n결정.", "## 논의 내용\n셋째 발언.");
        var merged = PdfMarkdownService.mergedHeadings(pages);
        String all = String.join("\n", merged);
        assertThat(all.split("## 논의 내용", -1)).hasSize(2);
        assertThat(all).contains("첫째 발언", "둘째 발언", "셋째 발언", "## 결정 사항");
    }
}
