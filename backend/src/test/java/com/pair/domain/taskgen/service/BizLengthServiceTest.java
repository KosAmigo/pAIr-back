package com.pair.domain.taskgen.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.pair.domain.taskgen.dto.BizBlueprintDto;
import com.pair.domain.taskgen.dto.BlueprintDto;
import java.util.List;
import org.junit.jupiter.api.Test;

/** BIZ 자료 분량 계획: 설계도 단계에서 문서마다 목표 글자 수를 정하고, 종류 상한으로 맞출 수 없으면 설계도를 다시 만든다(2026-12-02 비개발 5개 M6 실패) */
class BizLengthServiceTest {

    static BlueprintDto bp(List<BlueprintDto.Doc> docs, List<String> needed, List<BlueprintDto.Filler> fillers) {
        var b = BizBlueprintDto.from(TaskPipelineServiceTest.bizBlueprint());
        return new BizBlueprintDto(b.title(), b.summary(), b.code(), b.category(), b.competencies(), b.scenario(), b.facts(), b.flaws(), b.judgments(), b.trapKeywords(),
                b.conclusion(), b.tables(), b.figures(), docs, b.questionPlan(), b.cases(), needed, fillers).toBlueprint();
    }

    private static final String REPORT = "자료/설비팀 보호구 검토 보고서.pdf";
    private static final String MAIL = "자료/설비팀 장비대장 담당자 메일.pdf";
    private static final String CSV = "자료/캠페인 실적.csv";

    @Test
    void 필요한_문서는_종류_상한에_비례해_나누고_필러까지_자료_전체가_1점5배를_넘는다() {
        var b = bp(List.of(new BlueprintDto.Doc(REPORT, "보고서"), new BlueprintDto.Doc(MAIL, "메일")), List.of(REPORT, MAIL, CSV),
                List.of(new BlueprintDto.Filler("자료/설비팀 전년도보호구 검토 보고서.pdf", "지난해 같은 검토", true), new BlueprintDto.Filler("자료/설비팀 대여장비 담당자 메일.pdf", "대여 장비", true),
                        new BlueprintDto.Filler("자료/구매팀 안전대규격 회의록.pdf", "규격 회의"), new BlueprintDto.Filler("자료/현장팀 폐보호구 정산 내역.pdf", "폐기 정산")));
        var plan = BizLengthService.plan(b, 40);

        assertThat(plan.problems()).isEmpty();
        assertThat(plan.docs().get(REPORT)).isGreaterThan(plan.docs().get(MAIL)).isLessThanOrEqualTo(BizLengthService.docCap("보고서"));
        assertThat(plan.docs().get(MAIL)).isLessThanOrEqualTo(BizLengthService.docCap("메일"));
        assertThat(plan.neededTotal()).isBetween((int) (12000 * 0.45), (int) (12000 * 0.7));
        assertThat(plan.total()).isGreaterThanOrEqualTo((int) (12000 * BizLengthService.TOTAL_PLAN_MIN_RATIO));
        int avg = (plan.docs().get(REPORT) + plan.docs().get(MAIL)) / 2;
        assertThat(plan.fillers().get("자료/설비팀 전년도보호구 검토 보고서.pdf")).isLessThanOrEqualTo((int) Math.round(avg * 1.5 / 100.0) * 100); // 헷갈리는 자료는 평균의 1.5배까지
    }

    @Test
    void 이십분_과제의_필요한_문서가_메일_하나면_분량을_맞출_수_없어_설계도를_다시_만든다() {
        String mail = "자료/인재팀 이수현황 담당자 메일.pdf";
        var b = bp(List.of(new BlueprintDto.Doc(mail, "메일"), new BlueprintDto.Doc("자료/콘텐츠파트 이수보고 회의록.pdf", "회의록")), List.of(mail, CSV),
                List.of(new BlueprintDto.Filler("자료/보안팀 모의훈련 보고서.pdf", "모의훈련", true), new BlueprintDto.Filler("자료/학습팀 모바일수강 회의록.pdf", "모바일 수강")));
        assertThat(BizLengthService.plan(b, 20).problems()).anyMatch(p -> p.contains("긴 종류") && p.contains("메일"));
    }

    @Test
    void 필러가_모자라면_몇_개_더_둘지_알려_준다() {
        var b = bp(List.of(new BlueprintDto.Doc(REPORT, "보고서"), new BlueprintDto.Doc(MAIL, "메일")), List.of(REPORT, MAIL, CSV),
                List.of(new BlueprintDto.Filler("자료/설비팀 대여장비 담당자 메일.pdf", "대여 장비", true)));
        assertThat(BizLengthService.plan(b, 40).problems()).anyMatch(p -> p.contains("관련 적은 문서(fillers)를 3개 더"));
    }

    @Test
    void 다시_쓸_때는_실제_필요한_묶음_크기로_필러_목표를_다시_계산한다() {
        var b = bp(List.of(new BlueprintDto.Doc(REPORT, "보고서"), new BlueprintDto.Doc(MAIL, "메일")), List.of(REPORT, MAIL, CSV),
                List.of(new BlueprintDto.Filler("자료/구매팀 안전대규격 회의록.pdf", "규격 회의"), new BlueprintDto.Filler("자료/현장팀 폐보호구 정산 내역.pdf", "폐기 정산")));
        var small = BizLengthService.fillerTargets(b, 12000, 17000, 3300);
        var large = BizLengthService.fillerTargets(b, 12000, 24000, 3300);
        int sumSmall = small.values().stream().mapToInt(Integer::intValue).sum();
        int sumLarge = large.values().stream().mapToInt(Integer::intValue).sum();
        assertThat(sumSmall).isGreaterThan(sumLarge); // 필요한 묶음이 짧게 나오면 필러가 더 길어진다
        small.forEach((p, v) -> assertThat(v).isLessThanOrEqualTo(BizLengthService.docCap(FillerService.kindOf(b, p))));
    }

    @Test
    void 분량_줄은_목표_범위와_종류_상한을_말한다() {
        assertThat(TaskWritingService.lengthLine(3000, "메일")).contains("2700~3300자").contains("메일 상한 3500자");
        assertThat(TaskWritingService.lengthLine(3300, "메일")).contains("3000~3500자");
    }
}
