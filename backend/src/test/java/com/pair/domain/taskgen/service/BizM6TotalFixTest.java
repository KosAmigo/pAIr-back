package com.pair.domain.taskgen.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.pair.domain.taskgen.dto.BizDraftDto;
import com.pair.domain.taskgen.dto.BizSentenceFixDto;
import com.pair.domain.taskgen.dto.BlueprintDto;
import com.pair.domain.taskgen.dto.DevDraftDto;
import com.pair.domain.taskgen.dto.FillerDto;
import com.pair.domain.taskgen.dto.GenCheckResultDto;
import com.pair.domain.taskgen.dto.TaskGenRequest;
import com.pair.global.config.TaskGenProperties;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 비개발 M6 총량과 한자 고치기(16a farm 시도 1: 덧붙인 뒤 합계가 줄던 경우, "항目별") */
class BizM6TotalFixTest {

    private static final TaskGenProperties E6 = new TaskGenProperties(null, null, null, null, null, null, null, null, null, null, null,
            null, null, null, null, null, true);
    private static final TaskGenRequest BIZ_FORM = new TaskGenRequest("BIZ", "캠페인 검토", "지표 정의 차이", "SELF", 20);
    private static final String PDF = "자료/지난 회의록.pdf";
    private static final String CSV = "자료/타 캠페인 집행.csv";

    private static BlueprintDto blueprint() {
        return TaskPipelineServiceTest.bizBlueprint().withMaterials(List.of("자료/검토 안내.pdf", "자료/운영 메모.pdf"),
                List.of(new BlueprintDto.Filler(PDF, "지난 분기 회의", true), new BlueprintDto.Filler(CSV, "다른 캠페인 집행표", true)));
    }

    private static DevDraftDto.FileDraft pdf(int repeat) {
        return new DevDraftDto.FileDraft(PDF, ("집행 점검 회의에서 일정과 예산 집행 현황을 확인하고 다음 점검 일정을 정했다.\n\n").repeat(repeat));
    }

    private static DevDraftDto.FileDraft csv(int rows) {
        return new DevDraftDto.FileDraft(CSV, "캠페인,월,금액\n" + "가을,9월,1200\n".repeat(rows));
    }

    private static TaskPipelineServiceTest.StageAi ai(FillerDto first, FillerDto... later) {
        var ai = new TaskPipelineServiceTest.StageAi().add(BlueprintDto.class, blueprint())
                .add(com.pair.domain.taskgen.dto.BizWritingDto.class, TaskPipelineServiceTest.bizWriting(" " + "가".repeat(3600)))
                .add(com.pair.domain.taskgen.dto.BizQuestionsDto.class, TaskPipelineServiceTest.bizQuestions()).add(com.pair.domain.taskgen.dto.BizAnswerDto.class, TaskPipelineServiceTest.bizAnswer())
                .add(BizSentenceFixDto.class, new BizSentenceFixDto(List.of())).add(FillerDto.class, first);
        for (var f : later) ai.add(FillerDto.class, f);
        return ai;
    }

    private static int pdfLength(BizDraftDto draft) {
        return draft.documents().stream().filter(d -> d.path().equals(PDF)).mapToInt(d -> PdfMarkdownService.plain(String.join("\n", d.pages())).length()).sum();
    }

    @Test
    @DisplayName("#5 덧붙인 새 글이 더 짧으면 교체하지 않는다(farm 시도 1: 덧붙인 뒤 합계가 줄었다)")
    void shorterExtensionKeepsTheOldFile() {
        var first = new FillerDto(List.of(pdf(40), csv(500)));
        var shrunk = new FillerDto(List.of(pdf(10), csv(500)));
        var ai = ai(first, first, shrunk);
        var run = new BizPipelineService(ai, E6).start(BIZ_FORM);
        BizDraftDto draft = run.create(s -> {});

        assertThat(run.blueprintFixes()).anyMatch(n -> n.contains("덧붙인 글이 이전보다 길지 않아 덧붙이기를 멈춤"));
        assertThat(pdfLength(draft)).isGreaterThan(PdfMarkdownService.plain(pdf(10).content()).length() + 500);
    }

    @Test
    @DisplayName("#3 부족이 한도의 20%를 넘어도(45% 이내) 필러를 통째 다시 쓰지 않고 덧붙인다")
    void deficitOverTwentyPercentIsStillToppedUp() {
        var tiny = new FillerDto(List.of(pdf(40), csv(300))); // 부족이 한도의 20~45%
        var ai = ai(tiny, tiny, new FillerDto(List.of(pdf(140), csv(300))));
        var run = new BizPipelineService(ai, E6).start(BIZ_FORM);
        run.create(s -> {});

        assertThat(run.blueprintFixes()).noneMatch(n -> n.contains("넘어 덧붙이지 않고 필러를 다시 씀"));
        assertThat(run.blueprintFixes()).anyMatch(n -> n.contains("같은 시도 안에서 관련 적은 자료를 덧붙임"));
        assertThat(BizLengthService.SHORT_FIX_RATIO).isEqualTo(0.45);
    }

    @Test
    @DisplayName("#6 빈 필러 응답은 그 파일만 한 번 더 부른다")
    void emptyFillerResponseIsRetriedForThatFileOnly() {
        var onlyCsv = new FillerDto(List.of(csv(800)));
        var ai = ai(onlyCsv, onlyCsv, new FillerDto(List.of(pdf(120), csv(800))));
        var run = new BizPipelineService(ai, E6).start(BIZ_FORM);
        BizDraftDto draft = run.create(s -> {});

        assertThat(run.blueprintFixes()).anyMatch(n -> n.contains("필러 빈 응답") && n.contains(PDF));
        assertThat(draft.documents()).extracting(BizDraftDto.DocDraft::path).contains(PDF);
        assertThat(ai.order.stream().filter(FillerDto.class::equals).count()).isGreaterThanOrEqualTo(3);
    }

    @Test
    @DisplayName("#1 report 에 필러 파일마다 요청 글자 수와 실제 글자 수가 남는다")
    void yieldIsRecordedInReport() {
        var ai = ai(new FillerDto(List.of(pdf(120), csv(800))));
        var run = new BizPipelineService(ai, E6).start(BIZ_FORM);
        run.create(s -> {});

        assertThat(run.blueprintFixes()).anyMatch(n -> n.startsWith("필러 요청 대 실제 글자 수") && n.contains("요청 ") && n.contains("실제 "));
    }

    @Test
    @DisplayName("#1 요청 글자 수는 수율 55%로 나눠 키우고 종류 상한의 0.95배에서 멈춘다")
    void requestIsScaledByYieldAndCapped() {
        BlueprintDto bp = blueprint();
        int limit = DocKindService.limitOf(FillerService.kindOf(bp, PDF)).chars();
        assertThat(FillerService.requestChars(bp, PDF, 2200)).isEqualTo(4000);
        assertThat(FillerService.requestChars(bp, PDF, (int) (limit * 0.9))).isEqualTo((int) (limit * 0.95));
    }

    @Test
    @DisplayName("#1 필러 프롬프트에 자기 점검 문장이 없고 입력에 기록 줄 개수가 있다")
    void promptHasNoSelfCheckAndGivesRecordLines() {
        String system = TaskPromptService.filler(true);
        assertThat(system).doesNotContain("before you answer").doesNotContain("Check each file").doesNotContain("files come out about 20% shorter");
        List<String> in = FillerService.inputs(blueprint(), Map.of(PDF, 2200, CSV, 800), "");
        String pdfInput = in.stream().filter(s -> s.contains("- " + PDF)).findFirst().orElseThrow();
        assertThat(pdfInput).contains("본문을 4000자 안팎").contains("최종 2200자 이상").contains("기록 줄").contains("약 80개");
        List<String> exact = FillerService.inputsExact(blueprint(), Map.of(PDF, 3000), "", java.util.Set.of(PDF));
        assertThat(exact.getFirst()).contains("본문을 3000자 안팎");
    }

    @Test
    @DisplayName("#4 이미 길어진 문서를 다시 쓰면 이 길이를 유지하라고 요청한다")
    void keepLengthNoteOnlyForLongerFiles() {
        assertThat(FillerService.keepLengthNote(4002, 2300)).contains("4002자").contains("유지");
        assertThat(FillerService.keepLengthNote(2000, 2300)).isEmpty();
    }

    @Test
    @DisplayName("#5 파일마다 더 긴 글만 받는다")
    void longerOnlyTakesOnlyLongerFiles() {
        BlueprintDto bp = blueprint();
        var before = new FillerDto(List.of(pdf(10), csv(10)));
        var after = new FillerDto(List.of(pdf(5), csv(50)));
        FillerDto kept = FillerService.longerOnly(before, after, bp);
        assertThat(kept.files().get(0).content()).isEqualTo(pdf(10).content());
        assertThat(kept.files().get(1).content()).isEqualTo(csv(50).content());
    }

    @Test
    @DisplayName("#7a 한글 낱말 속 한자 한 글자는 표로 한글로 바꾼다(항目별)")
    void hanSlipInsideHangulWordIsReplaced() {
        assertThat(HanSlipService.fixed("점검 항目별로 나누어 관리함")).isEqualTo("점검 항목별로 나누어 관리함");
        assertThat(HanSlipService.fixed("全수 점검")).isEqualTo("전수 점검");
        assertThat(HanSlipService.fixed("結論은 이렇다")).isEqualTo("結論은 이렇다"); // 두 글자 이상 한자는 그대로(한자 검사가 잡는다)
        assertThat(HanSlipService.fixed("항鬱별")).isEqualTo("항鬱별"); // 표에 없는 한자
        assertThat(HanSlipService.fixed("정상 글")).isEqualTo("정상 글");
        assertThat(HanSlipService.fixed("目")).isEqualTo("目"); // 한글 곁이 아님
    }

    @Test
    @DisplayName("#7a 단계 결과의 모든 글에 적용되고 고친 뒤 한자 검사를 통과한다")
    void hanSlipFixIsAppliedToWholeStageValue() {
        var filler = new FillerDto(List.of(new DevDraftDto.FileDraft(PDF, "## 점검\n점검 항目별로 나누어 관리함")));
        FillerDto fixed = HanSlipService.fixedValue(filler, FillerDto.class);
        assertThat(fixed.files().getFirst().content()).isEqualTo("## 점검\n점검 항목별로 나누어 관리함");
        assertThat(TaskWritingService.hanCheck(Map.of("[관련 적은 자료]", fixed.files().getFirst().content())).ok()).isTrue();
    }

    @Test
    @DisplayName("#7c 글꼴에 없는 글자를 찾고 공백으로 바꾼다")
    void unsupportedGlyphsAreFoundAndScrubbed() {
        assertThat(PdfHtmlService.unsupportedChars("정상 글 123")).isEmpty();
        assertThat(PdfHtmlService.unsupportedChars("항目별")).contains("目");
        assertThat(PdfHtmlService.withoutUnsupported("항目별")).isEqualTo("항 별");
    }

    @Test
    @DisplayName("#7c 비개발 파이프라인의 PDF 글자 지원 관문이 한자가 든 필러 문서 제목을 담아 그 문서만 걸린다")
    void glyphGateNamesTheFillerDoc() {
        var bad = new FillerDto(List.of(new DevDraftDto.FileDraft(PDF, pdf(120).content() + "\n점검 항鬱별 현황"), csv(800)));
        var run = new BizPipelineService(ai(bad), E6).start(BIZ_FORM);
        run.create(s -> {});

        GenCheckResultDto glyph = run.checks().stream().filter(c -> c.name().equals(BizPipelineService.PDF_GLYPH_CHECK)).findFirst().orElseThrow();
        assertThat(glyph.ok()).isFalse();
        assertThat(glyph.detail()).contains(BizCheckService.titleOf(PDF) + ": ");
        assertThat(glyph.stages()).containsExactly("FILLER");
    }

    @Test
    @DisplayName("#8 한자 검사 설명에 문서 제목이 들어가 flaggedPaths 가 그 필러 문서를 찾는다")
    void hanCheckNamesTheDocument() {
        var filler = new FillerDto(List.of(new DevDraftDto.FileDraft(PDF, "## 점검\n結論은 이렇다"), new DevDraftDto.FileDraft("자료/공문 B.pdf", "## 나\n정상")));
        Map<String, String> han = new java.util.LinkedHashMap<>();
        for (var f : filler.files()) han.put("[관련 적은 자료] " + BizCheckService.titleOf(f.path()) + ":", f.content());
        var check = TaskWritingService.hanCheck(han);

        assertThat(check.ok()).isFalse();
        assertThat(check.stages()).containsExactly("FILLER");
        assertThat(FillerService.flaggedPaths(filler, List.of(check))).containsExactly(PDF);
    }
}
