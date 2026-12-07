package com.pair.domain.taskgen.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pair.domain.taskgen.dto.BizBlueprintDto;
import com.pair.domain.taskgen.dto.BizDraftDto;
import com.pair.domain.taskgen.dto.BlueprintDto;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 비개발 4차 검토(2026-12-03) 반영: 검사 오탐 3개, 숫자 밀도, 필요 묶음, 작성일, 작은 항목 */
class BizReview4Test {

    private static final ObjectMapper JSON = new ObjectMapper().configure(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
    private static final String DOC_A = "자료/검토 안내.pdf";
    private static final String DOC_B = "자료/운영 메모.pdf";

    private static BizBlueprintDto exampleRaw() throws Exception {
        return JSON.readValue(TaskPromptService.BIZ_EXAMPLE, BizBlueprintDto.class);
    }

    private static BlueprintDto example() throws Exception {
        return BlueprintService.normalized(exampleRaw().toBlueprint(), true);
    }

    private static BizDraftDto.DocDraft doc(String path, String body) {
        return new BizDraftDto.DocDraft(path, List.of(body));
    }

    @Test
    @DisplayName("community: 18시간 기준값의 '시'를 시각으로 읽지 않는다. 시각 표기(3시 30분)는 계속 뺀다")
    void hoursAreValues() {
        assertThat(BizBlueprintService.valueNumbers("지난 차수와 이번 차수에 참여 시간 기준은 18시간이며 동일하게 적용됨")).contains("18");
        assertThat(BizBlueprintService.valueNumbers("회의는 3시 30분에 시작함")).doesNotContain("3");
    }

    @Test
    @DisplayName("quarterly: 계산식이 서로 다른 칸을 둘 이상 읽으면 정답이 우연히 한 칸과 같아도 통과한다. 한 칸만 읽으면 계속 걸린다")
    void coincidentCellIsFine() {
        BizDraftDto d = BizFixtures.good("c");
        var tables = new BizTableService(d.csvFiles());
        String base = "v(\"자료/매출.csv\", \"월=2026-10;요금제=베이직\", \"가입자 수\")";
        String other = "v(\"자료/매출.csv\", \"월=2026-10;요금제=베이직\", \"월 요금\")";
        assertThat(BizCheckService.singleCellValue(62000.0, base, tables)).isTrue();
        assertThat(BizCheckService.singleCellValue(62000.0, base + " + " + other + " - " + other, tables)).isFalse();
    }

    @Test
    @DisplayName("travel: 회의록 결정 사항과 후속 조치 표의 같은 담당·기한 칸(표 칸을 이은 줄)은 같은 문장으로 세지 않는다")
    void tableCellLinesAreNotSentences() {
        String p1 = "회의록\n## 3. 결정 사항\n| 번호 | 담당 | 기한 |\n|---|---|---|\n| 2번 | 오소연 팀장 | 2026-10-06 |";
        String p2 = "## 4. 후속 조치\n| 번호 | 담당 | 기한 |\n|---|---|---|\n| 2번 | 오소연 팀장 | 2026-10-06 |";
        List<String> plain = List.of(PdfMarkdownService.plain(p1), PdfMarkdownService.plain(p2));
        assertThat(plain.getFirst()).contains("2번 오소연 팀장 2026-10-06");
        assertThat(TaskWritingService.duplicateCheck(plain, "", null).ok()).isTrue();
        assertThat(TaskWritingService.isCellLine("2번: 오소연 팀장 2026-10-06")).isTrue();
        // 마침표로 끝나는 실제 문장은 그대로 센다
        String sentence = "2026-10-06 정산 대조표를 재무팀에 보내 회신을 받았다.";
        assertThat(TaskWritingService.isCellLine(sentence)).isFalse();
        assertThat(TaskWritingService.duplicateCheck(List.of("제목\n" + sentence, "제목\n" + sentence), "", null).ok()).isFalse();
    }

    @Test
    @DisplayName("숫자 밀도: 날짜는 세지 않고, 필러는 평균이 아니라 중앙값으로 비교한다")
    void densityMedianWithoutDates() throws Exception {
        BlueprintDto b = example();
        // 날짜 숫자만 가득한 문서는 밀도 0
        String datesOnly = ("정산 대조표를 보냄 2026-03-12 회신 2026-03-14 ").repeat(30);
        assertThat(BizDensityService.density(doc(DOC_A, datesOnly))).isZero();
        // 필러 3개 중 하나가 지나치게 촘촘해도(평균 28.5, 중앙값 12.7) 중앙값 기준이라 필요 문서(12~13)는 통과한다
        String sparse = ("정산표 14건 확인함 ").repeat(70);
        String packed = "1234567890 ".repeat(90);
        var fillers = List.of(doc("자료/지난 분기 캠페인 결산.pdf", sparse), doc("자료/고객센터 주간 회의록.pdf", sparse), doc("자료/광고 운영 보고서.pdf", packed));
        var needed = List.of(doc(DOC_A, sparse), doc(DOC_B, sparse));
        var a = BizDensityService.assess(b, needed, fillers);
        assertThat(a.lowNeeded()).isEmpty();
        assertThat(a.fillerAvg()).isBetween(BizDensityService.density(needed.getFirst()) - 1, BizDensityService.density(needed.getFirst()) + 1);
    }

    @Test
    @DisplayName("작성일이 본문 줄글의 가장 늦은 날짜보다 앞서면 그 날짜로 올린다. 표 줄의 기한은 보지 않는다")
    void headDateFollowsBody() throws Exception {
        BlueprintDto bp = example();
        var cast = DocKindService.cast(bp);
        List<String> narrated = List.of("문서 종류: 보고서\n작성일: 2026-01-05\n작성자: 김서연\n\n## 1. 개요\n2027-03-15 정산 대조표를 재무팀에 보내 회신을 받음.");
        var meta = PdfMarkdownService.parse(DocKindService.withHead("보고서", DOC_A, narrated, cast)).meta();
        assertThat(meta.get("작성일")).isEqualTo("2027-03-15");
        List<String> deadlineOnly = List.of("문서 종류: 보고서\n작성일: 2026-01-05\n작성자: 김서연\n\n## 1. 개요\n| 날짜 | 담당 | 기한 |\n|---|---|---|\n| 2027-03-15 | 김서연 | 2027-03-20 |");
        var scheduled = PdfMarkdownService.parse(DocKindService.withHead("보고서", DOC_A, deadlineOnly, cast)).meta();
        assertThat(scheduled.get("작성일")).isLessThan("2027-03-20"); // 기한 표의 날짜는 사건이 아니라 작성일을 올리지 않고, 기한 앞(한 달 넘게 벌어지면 2주 전)에 둔다
        assertThat(DocKindService.latestBodyDate(deadlineOnly)).isNull();
    }

    @Test
    @DisplayName("함정 근거 문장이 든 문서는 모델이 목록에서 빼도 필요한 묶음에 넣는다")
    void evidenceDocIsNeeded() throws Exception {
        BizBlueprintDto raw = exampleRaw();
        BlueprintDto b = raw.toBlueprint();
        String evidenceDoc = b.facts().stream().filter(f -> GenTextService.norm(f.text()).equals(GenTextService.norm(b.flaws().getFirst().evidence()))).findFirst().orElseThrow().place();
        List<String> without = raw.neededFiles().stream().filter(n -> !n.equals(evidenceDoc)).toList();
        BizBlueprintDto dropped = new BizBlueprintDto(raw.title(), raw.summary(), raw.code(), raw.category(), raw.competencies(), raw.scenario(), raw.facts(), raw.flaws(),
                raw.judgments(), raw.trapKeywords(), raw.conclusion(), raw.tables(), raw.figures(), raw.docs(), raw.questionPlan(), raw.cases(), without, raw.fillers());
        List<String> notes = new ArrayList<>();
        var fixed = BizBlueprintFixService.fix(dropped, 40, notes);
        assertThat(fixed.neededFiles()).contains(evidenceDoc);
        assertThat(notes).anyMatch(n -> n.contains(evidenceDoc));
    }

    @Test
    @DisplayName("식별 열의 한 글자 한글 값(가, 나, 다)과 필요한 문서 이름의 과제 주제어는 설계도 문제다")
    void smallNamingRules() throws Exception {
        BlueprintDto b = example();
        var table = new BlueprintDto.Table("자료/거래표.csv", List.of("거래 ID", "금액"), List.of(List.of("가", "1000"), List.of("나", "2000")));
        var one = new BlueprintDto(b.title(), b.summary(), b.code(), b.category(), b.competencies(), b.scenario(), b.api(), b.facts(), b.examples(), b.flaws(),
                b.judgments(), b.trapKeywords(), b.conclusion(), List.of(table), b.figures(), b.docs(), b.questionPlan(), b.cases(), b.neededFiles(), b.fillers());
        assertThat(BizBlueprintService.oneLetterIdProblems(one)).singleElement().satisfies(p -> assertThat(p).contains("거래 ID").contains("한 글자 한글"));
        var named = new BlueprintDto.Table("자료/거래표.csv", List.of("거래 ID", "금액"), List.of(List.of("TX-001", "1000")));
        var ok = new BlueprintDto(b.title(), b.summary(), b.code(), b.category(), b.competencies(), b.scenario(), b.api(), b.facts(), b.examples(), b.flaws(),
                b.judgments(), b.trapKeywords(), b.conclusion(), List.of(named), b.figures(), b.docs(), b.questionPlan(), b.cases(), b.neededFiles(), b.fillers());
        assertThat(BizBlueprintService.oneLetterIdProblems(ok)).isEmpty();

        var topic = new BlueprintDto("마을활동 참여 검토", b.summary(), b.code(), b.category(), b.competencies(), b.scenario(), b.api(), b.facts(), b.examples(), b.flaws(),
                b.judgments(), b.trapKeywords(), b.conclusion(), b.tables(), b.figures(), b.docs(), b.questionPlan(), b.cases(),
                List.of("자료/심사실 마을활동 회의록.pdf", "자료/사업본부 공문.pdf"), b.fillers());
        assertThat(BizBlueprintService.topicNameProblems(topic)).singleElement().satisfies(p -> assertThat(p).contains("마을활동 회의록").contains("주제어"));
        assertThat(BizBlueprintService.topicNameProblems(example())).isEmpty();
    }
}
