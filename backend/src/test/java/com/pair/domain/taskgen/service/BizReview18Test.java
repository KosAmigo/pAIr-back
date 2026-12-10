package com.pair.domain.taskgen.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.pair.domain.task.dto.DeliverableDto;
import com.pair.domain.taskgen.dto.BizDraftDto;
import com.pair.domain.taskgen.dto.BizSentenceFixDto;
import com.pair.domain.taskgen.dto.BlueprintDto;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 비개발 18차 검토(2026-12-10) 반영: 필요한 문서 나열, 날짜, 소제목 틀, 이름 조각, 문항 근거, 회신 메일 요청, 요구사항 번호 */
class BizReview18Test {

    private static final String REPORT = "자료/상품지원팀 진열 품의 보고서.pdf";
    private static final String MAIL = "자료/연계관리실 10월 전산 메일.pdf";

    private static BlueprintDto bp(String... needed) {
        return TaskPipelineServiceTest.bizBlueprint().withPlan(List.of(), List.of(new BlueprintDto.Doc(REPORT, "진열 품의 보고서"), new BlueprintDto.Doc(MAIL, "전산 메일")),
                List.of(needed), List.of());
    }

    private static String report(String date, String body) {
        return "문서 종류: 보고서\n회사명: 대성상사\n문서번호: 상품-2026-1111\n작성일: " + date + "\n작성 부서: 상품지원팀\n\n" + body;
    }

    // ---- 1 필요한 문서 나열 문장을 사건 줄로 ----

    private static final String FACT = "8월 지역 기록 수집 프로그램 심사표의 한솔 팀 인터뷰 실적 요건 판정은 기준 미충족.";
    private static final String LIST_TEXT = "공개회 준비에 필요한 자료 전달 방식과 전사 비용 검토를 사업팀과 자료팀의 업무와 함께 다룸.\n"
            + "제출 목록 검토에는 오다은 주임과 한하늘 과장이 참여함.\n"
            + "신청 검토 업무에서는 신청액과 신청서의 사용처를 다루며, 자료 검토 업무에서는 음성 분량과 제출 목록을 다룸.\n"
            + "실적 검토 업무에서는 월, 팀, 접수분을 구분 항목으로 취급함.\n" + FACT + "\n";

    @Test
    @DisplayName("1: 확인함 나열 문장이 고칠 대상이 되고 사실 문장은 빠진다")
    void neededTargetsSkipFacts() {
        Map<String, Set<String>> t = BizSentenceFixService.neededTargets(List.of(LIST_TEXT), List.of(FACT));
        assertThat(t.keySet()).hasSizeGreaterThanOrEqualTo(3).noneMatch(s -> s.contains("한솔"));
        assertThat(BizSentenceFixService.recordInput("보고서 / 말투", t, "2026-10-09", true, "박도현 대리(재무팀)")).contains("[문서 작성일] 2026-10-09").contains("박도현 대리");
        assertThat(BizSentenceFixService.recordInput("회의록", t, "2026-10-09", false, "박도현 대리(재무팀)")).contains("[날짜 금지]");
    }

    @Test
    @DisplayName("1: 사건 줄로 고친 문장은 작성일 이전 날짜와 새 숫자 없음일 때만 받는다")
    void applyRecordChecksDates() {
        String before = "접수대장을 대조했습니다.";
        Map<String, Set<String>> t = Map.of(before, Set.of());
        List<String> pages = List.of("첫 문장입니다.\n" + before + "\n끝");
        var ok = new BizSentenceFixDto(List.of(new BizSentenceFixDto.Fix(before, "2026-10-02 박도현 대리가 접수대장의 취소 접수분을 대조했습니다.")));
        assertThat(BizSentenceFixService.applyRecord(pages, ok, t, "2026-10-09", true).getFirst()).contains("2026-10-02 박도현 대리가").doesNotContain(before);
        var later = new BizSentenceFixDto(List.of(new BizSentenceFixDto.Fix(before, "2026-10-20 박도현 대리가 접수대장을 대조했습니다.")));
        assertThat(BizSentenceFixService.applyRecord(pages, later, t, "2026-10-09", true)).isEqualTo(pages);
        var number = new BizSentenceFixDto(List.of(new BizSentenceFixDto.Fix(before, "2026-10-02 박도현 대리가 접수대장 37건을 대조했습니다.")));
        assertThat(BizSentenceFixService.applyRecord(pages, number, t, "2026-10-09", true)).isEqualTo(pages);
        var monthDay = new BizSentenceFixDto(List.of(new BizSentenceFixDto.Fix(before, "10월 2일 박도현 대리가 접수대장을 대조했습니다.")));
        assertThat(BizSentenceFixService.applyRecord(pages, monthDay, t, "2026-10-09", true)).isEqualTo(pages);
        // 회의록처럼 날짜를 쓰지 않는 문서에는 날짜가 든 고침을 받지 않는다
        assertThat(BizSentenceFixService.applyRecord(pages, ok, t, "2026-10-09", false)).isEqualTo(pages);
    }

    @Test
    @DisplayName("1: 정산 대조서 틀은 금액 열을 두고, 필요한 문서 프롬프트는 사건 기록을 요구한다")
    void promptsAskForRecords() {
        assertThat(DocKindService.kinds().get("정산·대조서").guide()).contains("금액(원)");
        assertThat(TaskPromptService.WRITING_BIZ_DOC).contains("event records").contains("confirm-only sentence is never allowed");
    }

    // ---- 2 날짜 일관성 ----

    @Test
    @DisplayName("2: 작성일 뒤의 일을 한 일로 쓰면 작성일을 그 날로 올리고, 기한은 작성일 뒤로 민다")
    void datesAreAligned() {
        BlueprintDto b = bp(REPORT);
        String body = "## 1. 요약\n마감 대조에서는 2026-10-22 강예린 주임이 제출본을 확인함.\n\n## 2. 현황\n\n| 항목 | 상태 | 담당 | 기한 |\n|---|---|---|---|\n| 진열 | 검토 | 박도현 | 2026-10-15 |\n| 입고 | 검토 | 박도현 | 2026-10-18 |\n";
        var docs = List.of(new BizDraftDto.DocDraft(REPORT, List.of(report("2026-10-09", body))));
        assertThat(BizDocDateGuardService.check(b, docs).ok()).isFalse();
        var fixed = BizDocDateGuardService.aligned(b, docs);
        assertThat(BizDocDateGuardService.headDate(fixed.getFirst().pages())).isEqualTo("2026-10-22");
        var after = BizDocDateGuardService.check(b, fixed);
        assertThat(after.ok()).as(after.detail()).isTrue();
    }

    @Test
    @DisplayName("2: 필요한 문서가 아니거나 날짜가 맞는 문서는 건드리지 않는다")
    void otherDocsUntouched() {
        BlueprintDto b = bp(MAIL);
        String body = "## 1. 요약\n제출본을 2026-10-22에 확인함.\n\n## 2. 현황\n표를 정리함.\n";
        var docs = List.of(new BizDraftDto.DocDraft(REPORT, List.of(report("2026-10-09", body))));
        assertThat(BizDocDateGuardService.aligned(b, docs)).isSameAs(docs);
        assertThat(BizDocDateGuardService.check(b, docs).ok()).isTrue();
    }

    @Test
    @DisplayName("2: 작성일이 시나리오 기간 끝보다 한 달 넘게 뒤이면 실패로 올린다")
    void dateOutsideScenarioWindow() {
        BlueprintDto b = bp(REPORT);
        var docs = List.of(new BizDraftDto.DocDraft(REPORT, List.of(report("2027-06-15", "## 1. 요약\n표를 정리함.\n"))));
        var r = BizDocDateGuardService.check(b, docs);
        assertThat(r.ok()).isFalse();
        assertThat(r.detail()).contains("시나리오 기간");
    }

    // ---- 3 소제목 틀 ----

    private static final String FULL_REPORT = "## 1. 요약\n제출본을 정리함.\n\n## 2. 현황\n\n| 항목 | 상태 |\n|---|---|\n| 진열 | 완료 |\n\n## 3. 검토·분석\n입고 전표를 대조함.\n\n## 4. 건의\n다음 점검을 진행함.";

    @Test
    @DisplayName("3: 보고서에 소제목이 빠지거나 소제목 아래 본문이 없으면 잡는다")
    void frameProblem() {
        assertThat(BizCheckService.frameProblem("보고서", List.of(FULL_REPORT))).isNull();
        assertThat(BizCheckService.frameProblem("보고서", List.of(FULL_REPORT.replace("## 1. 요약\n제출본을 정리함.\n\n", "")))).contains("소제목이 빠졌습니다").contains("요약");
        assertThat(BizCheckService.frameProblem("보고서", List.of(FULL_REPORT.replace("입고 전표를 대조함.\n", "")))).contains("본문이 없습니다").contains("검토");
        assertThat(BizCheckService.frameProblem("정산·대조서", List.of("## 2. 대조 내역\n표\n\n## 3. 차이·조치\n없음\n\n## 4. 확인\n- 박도현"))).contains("정산 기준");
        // 소제목이 하나도 없는 글은 문서 종류 검사(DocKindService.check)가 본다
        assertThat(BizCheckService.frameProblem("보고서", List.of("그냥 줄글"))).isNull();
        assertThat(BizCheckService.frameProblem("공문", List.of("1. 안내합니다"))).isNull();
    }

    @Test
    @DisplayName("3: 회의록은 안건, 논의, 결정 세 소제목이면 틀을 갖춘 것이다")
    void minutesFrame() {
        assertThat(BizCheckService.frameProblem("회의록", List.of("## 1. 안건\n- 정산\n\n## 2. 논의 내용\n- **재무팀 박도현**: 확인함\n\n## 3. 결정 사항\n- 진행"))).isNull();
        assertThat(BizCheckService.frameProblem("회의록", List.of("## 1. 안건\n- 정산\n\n## 3. 결정 사항\n- 진행"))).contains("논의");
    }

    @Test
    @DisplayName("3: 모양 검사에서 소제목이 빠진 문서는 실패로 나온다(그 문서만 다시 쓰는 길)")
    void shapeCheckFailsOnMissingHeading() {
        var docs = List.of(new BizDraftDto.DocDraft(REPORT, List.of(FULL_REPORT.replace("## 1. 요약\n제출본을 정리함.\n\n", ""))));
        var r = BizCheckService.shapeCheck(docs, p -> "보고서");
        assertThat(r.ok()).isFalse();
        assertThat(r.needsRegeneration()).isTrue();
        assertThat(BizCheckService.shapeCheck(List.of(new BizDraftDto.DocDraft(REPORT, List.of(FULL_REPORT))), p -> "보고서").ok()).isTrue();
    }

    // ---- 4 이름 조각 ----

    @Test
    @DisplayName("4: 한 글자 이름 조각 호칭을 찾는다(온전한 이름은 아니다)")
    void fragmentHits() {
        assertThat(BizNameFragmentService.hits("- **상품팀 박도현**: 서 대리, 직전 분기 제출본을 지목함. 정 주임, 입고 전표는 화면에서 조회함."))
                .hasSize(2);
        assertThat(BizNameFragmentService.hits("서연 대리, 직전 분기를 확인함. 김서연 대리, 입고를 확인함.")).isEmpty();
        assertThat(CompanyRosterService.problems("대성상사", "서 대리, 직전 분기를 지목함")).anyMatch(p -> p.contains("이름 조각"));
    }

    @Test
    @DisplayName("4: 조각에 맞는 사람이 한 명이면 이름을 되살리고, 아니면 호칭을 지운다")
    void fragmentFixed() {
        var roster = List.of(new CompanyRosterService.Person("이서연", "재무팀", "대리", "MEMBER"), new CompanyRosterService.Person("박도현", "재무팀", "주임", "MEMBER"));
        assertThat(BizNameFragmentService.fixedText("서 대리, 직전 분기 제출본을 지목함.", roster)).isEqualTo("이서연 대리, 직전 분기 제출본을 지목함.");
        assertThat(BizNameFragmentService.fixedText("정 주임, 입고 전표는 화면에서 조회함.", roster)).isEqualTo("입고 전표는 화면에서 조회함.");
        assertThat(BizNameFragmentService.fixedText("박도현 주임, 입고 전표를 조회함.", roster)).isEqualTo("박도현 주임, 입고 전표를 조회함.");
    }

    // ---- 5 문항 근거 ----

    @Test
    @DisplayName("5: 검산식에 직접 적은 기준 숫자는 표에 같은 숫자가 있어도 문서 근거로 센다")
    void calcLiteralsKeepTableNumbers() {
        assertThat(BizQuestionService.calcLiterals("v(\"자료/캠페인 실적.csv\", \"월=4월\", \"방문자 수\") * 0.6 + min(10000, 400000)")).contains("0.6", "400000").doesNotContain("10000");
        assertThat(BizQuestionService.calcLiterals("round(v(\"자료/a.csv\",\"월=4월\",\"건\") / 100, 2)")).isEmpty();
    }

    @Test
    @DisplayName("5: 검산식이 읽는 CSV 이름이 조금 달라도 실제 표 경로로 근거를 채운다")
    void sourcesFromCalcResolveTablePath() {
        BlueprintDto b = TaskPipelineServiceTest.bizBlueprint();
        var c = b.cases().get(1);
        var sources = BizQuestionService.sourcesOf(b, c, null, "v(\"캠페인 실적\", \"월=4월\", \"전환 건수\")");
        assertThat(sources).anyMatch(s -> s.path().equals("자료/캠페인 실적.csv"));
        assertThat(sources).noneMatch(s -> s.path().equals("캠페인 실적"));
    }

    @Test
    @DisplayName("5: 검산식이 없는 문항은 문항 글에 열 이름이 나오는 표를 근거로 한다")
    void sourcesFromColumnNames() {
        BlueprintDto b = TaskPipelineServiceTest.bizBlueprint();
        var c = new BlueprintDto.Case("Q9", "방문자 수 대비 전환 건수의 비율", "5", "근거", "비율은?", List.of("5", "4"), false);
        var sources = BizQuestionService.sourcesOf(b, c, null, null);
        assertThat(sources).anyMatch(s -> s.path().equals("자료/캠페인 실적.csv"));
    }

    // ---- 6 회신 메일의 요청 문단 ----

    private static final String MAIL_NO_REQUEST = "문서 종류: 메일\n회사명: 대성상사\n보낸 사람: 연계관리실 박도현 대리\n받는 사람: 사업지원팀\n참조: 없음\n보낸 날짜: 2026-10-20\n제목: 10월 전산 확인\n\n안녕하세요, 연계관리실 박도현입니다.\n월보 수치를 확인했습니다.\n이상입니다. 박도현 드림";

    @Test
    @DisplayName("6: 회신 메일 과제에서 받은 메일에 요청이 없으면 잡고, 있으면 통과한다")
    void mailRequest() {
        BlueprintDto b = bp(MAIL, REPORT);
        var reply = new DeliverableDto("MAIL_REPLY", "회신 메일.md", null);
        var none = List.of(new BizDraftDto.DocDraft(MAIL, List.of(MAIL_NO_REQUEST)));
        assertThat(BizMailRequestService.check(reply, b, none).ok()).isFalse();
        assertThat(BizMailRequestService.missing(reply, b, none)).containsExactly(1);
        var asked = List.of(new BizDraftDto.DocDraft(MAIL, List.of(MAIL_NO_REQUEST.replace("이상입니다.", "월보 실적과 11월 운영비를 회신해 주시기 바랍니다.\n이상입니다."))));
        assertThat(BizMailRequestService.check(reply, b, asked).ok()).isTrue();
        // 다른 산출물이면 검사하지 않는다
        assertThat(BizMailRequestService.check(new DeliverableDto("PLAN", "기획안.md", null), b, none).ok()).isTrue();
        assertThat(BizMailRequestService.noteFor(reply, b, MAIL)).contains("받은 메일 요청");
        assertThat(BizMailRequestService.noteFor(reply, b, REPORT)).isEmpty();
    }

    // ---- 8 요구사항 번호 겹침 ----

    @Test
    @DisplayName("8: 한 줄에 번호가 둘 들어간 요구사항은 줄을 나누고 1부터 다시 매긴다")
    void inlineRequirementNumbers() {
        List<String> got = TaskWritingService.plainRequirements(List.of("1. 지원액을 계산합니다.", "2. 표의 값과 일치시키고", "3. 계산 근거를 표의 값과 일치시키고, 4. 단위와 반올림 기준을 밝힙니다.", "4. 먼저 진행할 안내와 그 이유를 적습니다."));
        assertThat(got).containsExactly("1. 지원액을 계산합니다.", "2. 표의 값과 일치시키고", "3. 계산 근거를 표의 값과 일치시키고", "4. 단위와 반올림 기준을 밝힙니다.", "5. 먼저 진행할 안내와 그 이유를 적습니다.");
        assertThat(TaskWritingService.plainRequirements(List.of("1. 소수 3.5 기준을 따릅니다."))).containsExactly("1. 소수 3.5 기준을 따릅니다.");
    }

    // ---- 9 문항 문구 ----

    @Test
    @DisplayName("9: 문항 작성 프롬프트가 계산해 구하는 값에 '기록된'을 쓰지 못하게 한다")
    void questionPromptBansRecorded() {
        assertThat(TaskPromptService.QUESTIONS_BIZ).contains("Never use \"기록된\"");
    }
}
