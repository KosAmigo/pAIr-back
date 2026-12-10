package com.pair.domain.taskgen.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.pair.domain.taskgen.dto.BizDraftDto;
import com.pair.domain.taskgen.dto.BizSentenceFixDto;
import com.pair.domain.taskgen.dto.BlueprintDto;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 비개발 20차 검토(2026-12-10) 반영: 정답 키 점검 6번, 날짜 문장 단위 판정, 걸린 문장 표시, 같은 뿌리 반복 실패, 빈 소제목 */
class BizReview20Test {

    private static final String REPORT = "자료/서비스관리실 도착 평가 보고서.pdf";

    private static BlueprintDto bp() {
        return TaskPipelineServiceTest.bizBlueprint().withPlan(List.of(), List.of(new BlueprintDto.Doc(REPORT, "도착 평가 보고서")), List.of(REPORT), List.of());
    }

    private static String report(String date, String body) {
        return "문서 종류: 보고서\n회사명: 대성상사\n문서번호: 서비스-2026-0611\n작성일: " + date + "\n작성 부서: 서비스관리실\n\n" + body;
    }

    private static List<BizDraftDto.DocDraft> docs(String date, String body) {
        return List.of(new BizDraftDto.DocDraft(REPORT, List.of(report(date, body))));
    }

    // ---- A1 정답 키 점검 ----

    @Test
    @DisplayName("A1: 정답 키 점검이 문항이 묻는 항목(보완 회차 등)에 기준이 적용된다는 말이 자료에 있는지 본다")
    void answerKeyPromptChecksScopeOfCriteria() {
        String p = TaskPromptService.check("answer-key");
        assertThat(p).contains("아래 여섯 가지만").contains("묻는 항목에 기준이 적용된다는 말이 자료에 없음").contains("보완 회차").contains("laundry Q2");
    }

    // ---- A2 날짜 분류 ----

    @Test
    @DisplayName("A2: food-bank '옮겼다' 문장의 작성일 뒤 날짜는 사건이라 작성일을 올려 맞춘다")
    void foodBankMovedSentence() {
        String body = "## 1. 요약\n입고 마감 기록은 2026-11-05 이현우 팀장이 배차 마감 항목으로 옮겼다.\n";
        var d = docs("2026-10-14", body);
        assertThat(DocDateFixService.isDeadlineText("입고 마감 기록은 2026-11-05 이현우 팀장이 배차 마감 항목으로 옮겼다.")).isFalse();
        assertThat(DocDateFixService.latestNarrated(d.getFirst().pages())).isEqualTo("2026-11-05");
        assertThat(BizDocDateGuardService.problemsByPath(bp(), d).values().stream().flatMap(List::stream)).anyMatch(p -> p.contains("2026-11-05의 일을 한 일로 서술함"));
        var fixed = BizDocDateGuardService.aligned(bp(), d);
        assertThat(BizDocDateGuardService.headDate(fixed.getFirst().pages())).isEqualTo("2026-11-05");
        assertThat(BizDocDateGuardService.problems(fixed.getFirst().pages(), null)).isEmpty();
    }

    @Test
    @DisplayName("A2: 끝말 목록에 없어도 기한 말과 앞날 말이 없는 문장의 날짜는 사건이고, 기한 문장은 그대로 아니다")
    void sentenceWithoutDeadlineWordIsEvent() {
        assertThat(DocDateFixService.isNarrated("2026-11-05 박도현 대리가 대조표를 올림 처리.")).isTrue();
        assertThat(DocDateFixService.isNarrated("보완 서류는 2026-11-05까지 제출한다.")).isFalse();
        assertThat(DocDateFixService.isNarrated("2026-11-05 점검 일정을 잡을 예정.")).isFalse();
        assertThat(DocDateFixService.isNarrated("2026-11-05 이전에 회신을 요청.")).isFalse();
    }

    @Test
    @DisplayName("A2: local-side-dish 줄: 사건 문장 뒤에 '마감 전표' 문장이 붙어도 앞 문장 날짜는 기한이 아니다")
    void eventSentenceBesideDeadlineLikeSentence() {
        String event = "분기 마감 검토 때인 2026-10-14에 장현우 팀장이 주문 증빙의 창구를 마감 전표 기준으로 짚었다.";
        String trap = "2분기 결산표 실적 칸에 붙은 주문 증빙은 본창구 마감 전표.";
        String body = "## 1. 요약\n" + event + " " + trap + "\n";
        var pages = List.of(report("2026-10-13", body));
        assertThat(DocDateFixService.bounds(pages).earliestDeadline()).isNull();
        assertThat(DocDateFixService.bounds(pages).earliestEvent()).isEqualTo("2026-10-14");
        var out = BizDocDateGuardService.alignedPages("보고서", pages);
        assertThat(BizDocDateGuardService.headDate(out)).isEqualTo("2026-10-14");
        assertThat(String.join("\n", out)).contains("2026-10-14에 장현우").doesNotContain("2026-10-20");
        assertThat(BizDocDateGuardService.problems(out, null)).isEmpty();
    }

    @Test
    @DisplayName("A2: 같은 줄의 기한 문장만 밀리고 사건 문장 날짜는 그대로다")
    void shiftOnlyDeadlineSentence() {
        String body = "## 1. 요약\n2026-10-14에 장현우 팀장이 창구를 짚었다. 보완 서류는 2026-10-15까지 제출해야 함.\n";
        var out = DocDateFixService.shiftDeadlines(List.of(report("2026-10-16", body)), "2026-10-16");
        String text = String.join("\n", out);
        assertThat(text).contains("2026-10-14에 장현우 팀장이 창구를 짚었다.").doesNotContain("2026-10-15까지");
    }

    // ---- B2 걸린 줄 ----

    @Test
    @DisplayName("B2: 걸린 줄은 문제를 일으킨 문장을 보여 준다(같은 줄 앞 문장이 아니다)")
    void lineNoteShowsTheOffendingSentence() {
        String body = "## 1. 요약\n9월 접수는 2026-10-01에 마감함. 입고 기록은 2026-11-05 이현우 팀장이 배차 항목으로 옮겼다.\n";
        var r = BizDocDateGuardService.check(bp(), docs("2026-10-14", body));
        assertThat(r.ok()).isFalse();
        assertThat(r.detail()).contains("걸린 줄: \"입고 기록은 2026-11-05 이현우 팀장이 배차 항목으로 옮겼다.\"");
    }

    // ---- reasonKind ----

    @Test
    @DisplayName("6절: 같은 문서에서 이유 이름만 '기한'에서 '서술'로 바뀌어도 같은 실패로 세어 경고로 내린다")
    void sameRootDifferentReasonIsRepeated() {
        Set<String> seen = new HashSet<>();
        var first = BizDocDateGuardService.check(bp(), docs("2026-06-02", "## 1. 요약\n제출 기한은 2026-05-28까지입니다.\n"), seen);
        assertThat(first.needsRegeneration()).isTrue();
        var second = BizDocDateGuardService.check(bp(), docs("2026-10-13", "## 1. 요약\n분기 검토 때인 2026-10-14에 창구를 짚었다.\n"), seen);
        assertThat(second.ok()).isFalse();
        assertThat(second.needsRegeneration()).isFalse();
    }

    // ---- B4 빈 소제목 ----

    @Test
    @DisplayName("B4: 소제목 아래 한 문장뿐인 순환 문장을 지우는 고침은 넣지 않아 '1. 안건' 소제목이 비지 않는다")
    void emptyFixKeepsHeadingsFilled() {
        String lone = "고객경험팀은 환불 처리를 안건으로 다뤘다.";
        String extra = "상담 품질은 이번 점검 범위에 포함됐다.";
        List<String> pages = List.of("## 1. 안건\n" + lone + "\n\n## 2. 논의 내용\n" + extra + "\n환불 3건을 재확인함.\n\n## 3. 결정 사항\n담당을 정함.\n");
        assertThat(BizCheckService.emptyHeading(pages)).isNull();
        Map<String, Set<String>> targets = new LinkedHashMap<>();
        targets.put(lone, new LinkedHashSet<>());
        targets.put(extra, new LinkedHashSet<>());
        var fix = new BizSentenceFixDto(List.of(new BizSentenceFixDto.Fix(lone, ""), new BizSentenceFixDto.Fix(extra, "")));
        List<String> out = BizSentenceFixService.applyEmpty(pages, fix, targets);
        assertThat(BizCheckService.emptyHeading(out)).isNull();
        assertThat(out.getFirst()).contains(lone).doesNotContain(extra).contains("환불 3건을 재확인함.");
    }
}
