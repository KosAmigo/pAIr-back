package com.pair.domain.taskgen.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.pair.domain.taskgen.dto.BizBlueprintDto;
import com.pair.domain.taskgen.dto.BlueprintDto;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** BIZ 설계도 기계적 수정(답이 하나인 위반만)과 설계도 검사 오탐(2026-12-02 비개발 재시도 이유) */
class BizBlueprintFixServiceTest {

    private static BizBlueprintDto base() {
        return BizBlueprintDto.from(TaskPipelineServiceTest.bizBlueprint());
    }

    private static BizBlueprintDto with(BizBlueprintDto b, List<BlueprintDto.Fact> facts, List<BlueprintDto.Table> tables, List<BizBlueprintDto.Case> cases,
                                        List<String> keywords, List<BlueprintDto.Doc> docs, List<BlueprintDto.Filler> fillers) {
        return new BizBlueprintDto(b.title(), b.summary(), b.code(), b.category(), b.competencies(), b.scenario(), facts == null ? b.facts() : facts, b.flaws(), b.judgments(),
                keywords == null ? b.trapKeywords() : keywords, b.conclusion(), tables == null ? b.tables() : tables, b.figures(), docs == null ? b.docs() : docs, b.questionPlan(),
                cases == null ? b.cases() : cases, b.neededFiles(), fillers == null ? b.fillers() : fillers);
    }

    @Test
    void 핵심어_겹침과_필러_경로_겹침을_정리하고_다시_고쳐도_같다() {
        var raw = with(base(), null, null, null, List.of(" 상대 변화율", "상대 변화율", "", "퍼센트포인트", "a", "b", "c", "d"),
                List.of(new BlueprintDto.Doc("자료/검토 안내.pdf", "보고서"), new BlueprintDto.Doc("자료/운영 메모.pdf", "운영 메모")),
                List.of(new BlueprintDto.Filler("자료/지난 회의록.pdf", "지난 회의", true), new BlueprintDto.Filler(" 자료/지난 회의록.pdf", "중복"),
                        new BlueprintDto.Filler("자료/검토 안내.pdf", "문서와 같은 경로")));
        List<String> notes = new ArrayList<>();
        var fixed = BizBlueprintFixService.fix(raw, 20, notes);

        assertThat(fixed.trapKeywords()).containsExactly("상대 변화율", "퍼센트포인트", "a", "b", "c");
        assertThat(fixed.fillers()).extracting(BlueprintDto.Filler::path).containsExactly("자료/지난 회의록.pdf");
        assertThat(fixed.docs().getFirst().role()).isEqualTo("공문"); // 이름의 "안내" → 공문
        assertThat(notes).isNotEmpty();
        List<String> again = new ArrayList<>();
        assertThat(BizBlueprintFixService.fix(fixed, 20, again)).isEqualTo(fixed);
        assertThat(again).isEmpty();
    }

    @Test
    void 배경_사실이_넘치면_숫자_없는_것부터_빼되_문서마다_두_개는_남긴다() {
        List<BlueprintDto.Fact> facts = new ArrayList<>(base().facts());
        for (int i = 1; i <= 8; i++) facts.add(new BlueprintDto.Fact("운영팀은 점검 회의 안건 " + "가나다라마바사아".charAt(i - 1) + "를 다뤘다.", "자료/운영 메모.pdf"));
        facts.add(new BlueprintDto.Fact("검토 안내의 배경 설명 문장이다.", "자료/검토 안내.pdf"));
        List<String> notes = new ArrayList<>();
        var fixed = BizBlueprintFixService.fix(with(base(), facts, null, null, null, null, null), 20, notes);
        var b = fixed.toBlueprint();

        assertThat(BizBlueprintService.qualityProblems(b, 20, "")).noneMatch(p -> p.contains("배경 사실"));
        assertThat(fixed.facts()).extracting(BlueprintDto.Fact::text).contains(TaskPipelineServiceTest.BIZ_F1, TaskPipelineServiceTest.BIZ_F2, TaskPipelineServiceTest.BIZ_F3);
        assertThat(fixed.facts().stream().filter(f -> f.place().equals("자료/검토 안내.pdf")).count()).isGreaterThanOrEqualTo(2);
        assertThat(notes).anyMatch(n -> n.contains("배경 사실"));
    }

    private static final List<BlueprintDto.Table> SALES = List.of(new BlueprintDto.Table("자료/캠페인 실적.csv", List.of("강좌", "분기", "매출액"),
            List.of(List.of("데이터입문", "2분기", "4000000"), List.of("업무자동화", "2분기", "3000000"))));

    private static List<BizBlueprintDto.Case> casesWithBasis(String basis) {
        var cs = new ArrayList<>(base().cases());
        var q1 = cs.getFirst();
        cs.set(0, new BizBlueprintDto.Case(q1.name(), q1.situation(), q1.expected(), basis, q1.ask(), q1.choices()));
        return cs;
    }

    @Test
    void 기준값이_우연히_CSV_칸과_같아도_기준_말_옆이면_문서_값이다() {
        String basis = "집중 운영 후보 심사표의 실적 기준액은 강좌별 4000000원이다.";
        var b = with(base(), null, SALES, casesWithBasis(basis), null, null, null).toBlueprint();
        assertThat(BizBlueprintService.csvOnlyProblems(b)).noneMatch(p -> p.contains("사례 Q1"));

        var plain = with(base(), null, SALES, casesWithBasis("이번 분기 데이터입문 매출은 4000000원이다."), null, null, null).toBlueprint();
        assertThat(BizBlueprintService.csvOnlyProblems(plain)).anyMatch(p -> p.contains("사례 Q1")); // 기준 말이 없으면 CSV 칸 옮겨 적기

        var column = List.of(new BlueprintDto.Table("자료/캠페인 실적.csv", List.of("강좌", "매출액", "기준액"), List.of(List.of("데이터입문", "3000000", "4000000"))));
        var inCsv = with(base(), null, column, casesWithBasis(basis), null, null, null).toBlueprint();
        assertThat(BizBlueprintService.csvOnlyProblems(inCsv)).anyMatch(p -> p.contains("사례 Q1")); // 기준값이 CSV 기준 열에 있으면 CSV 로 풀린다
    }

    @Test
    void 어디와_몇_개는_개수가_목록_항목_수일_때만_같은_답이다() {
        var cs = new ArrayList<>(base().cases());
        cs.set(0, new BizBlueprintDto.Case("Q1", "미달 지점", "가람, 나래", TaskPipelineServiceTest.BIZ_F1, "이번 분기 교체 실적이 기준에 못 미친 지점은 어디입니까?", List.of("가람, 나래", "가람, 다솜", "나래, 다솜", "다솜, 라온")));
        cs.set(2, new BizBlueprintDto.Case("Q3", "교체 장비", "37", TaskPipelineServiceTest.BIZ_F3, "이번 분기 교체한 장비는 몇 개입니까?", List.of()));
        assertThat(BizQuestionService.sameAnswerProblems(with(base(), null, null, cs, null, null, null).toBlueprint())).isEmpty();

        cs.set(2, new BizBlueprintDto.Case("Q3", "미달 수", "2", TaskPipelineServiceTest.BIZ_F3, "이번 분기 교체 실적이 기준에 못 미친 지점은 몇 곳입니까?", List.of()));
        assertThat(BizQuestionService.sameAnswerProblems(with(base(), null, null, cs, null, null, null).toBlueprint())).isNotEmpty();
    }

    @Test
    void 일개당의_1은_숫자표에_없어도_된다() {
        var b = base();
        var noOne = new BizBlueprintDto(b.title(), b.summary(), b.code(), b.category(), b.competencies(), b.scenario(),
                b.facts().stream().filter(f -> !f.text().equals(TaskPipelineServiceTest.BIZ_F2)).toList(), b.flaws(), b.judgments(), b.trapKeywords(), b.conclusion(), b.tables(),
                b.figures().stream().filter(f -> !f.value().equals("1")).toList(), b.docs(), b.questionPlan(), b.cases(), b.neededFiles(), b.fillers());
        List<BlueprintDto.Fact> facts = new ArrayList<>(noOne.facts());
        facts.add(new BlueprintDto.Fact("점검 1개당 검수비는 통과선 22퍼센트 이상 지점에만 지급한다.", "자료/검토 안내.pdf"));
        assertThat(BizNumbersService.blueprintProblems(with(noOne, facts, null, null, null, null, null).toBlueprint())).isEmpty();
        facts.add(new BlueprintDto.Fact("점검 대상은 1개 지점이다.", "자료/검토 안내.pdf"));
        assertThat(BizNumbersService.blueprintProblems(with(noOne, facts, null, null, null, null, null).toBlueprint())).anyMatch(p -> p.contains("[1]"));
    }
}
