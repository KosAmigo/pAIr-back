package com.pair.domain.taskgen.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.pair.domain.taskgen.dto.BlueprintDto.Doc;

/** 문서 종류 정하기와 머리 정보·소제목 검사 */
class DocKindServiceTest {

    private static final String NL = String.valueOf((char) 10);

    @Test
    @DisplayName("틀 파일에 5종류가 있다")
    void kindsLoaded() {
        assertThat(DocKindService.kinds().keySet()).containsExactly("회의록", "보고서", "정산·대조서", "공문", "메일");
        assertThat(DocKindService.promptFor("회의록", "한빛상사", "자료/예시.pdf")).contains("안건").contains("후속 조치").contains("문서 종류: 회의록");
    }

    @Test
    @DisplayName("한 과제 안의 문서는 서로 다른 종류가 된다")
    void mixedKinds() {
        var k = DocKindService.assign(List.of(new Doc("자료/가.pdf", "정산 내역"), new Doc("자료/나.pdf", "정산 대조"), new Doc("자료/다.pdf", "x")));
        assertThat(k.values()).doesNotHaveDuplicates().hasSize(3);
        assertThat(k.get("자료/가.pdf")).isEqualTo("정산·대조서");
    }

    @Test
    @DisplayName("파일 이름에 종류 말이 있으면 그 종류가 된다(협의 메일은 메일, 겹쳐도 된다)")
    void nameDecidesKind() {
        var k = DocKindService.assign(List.of(new Doc("자료/협의 메일 모음.pdf", "회의 내용 공유"), new Doc("자료/회신 메일.pdf", "x"), new Doc("자료/주간 회의 기록.pdf", "y")));
        assertThat(k.get("자료/협의 메일 모음.pdf")).isEqualTo("메일");
        assertThat(k.get("자료/회신 메일.pdf")).isEqualTo("메일");
        assertThat(k.get("자료/주간 회의 기록.pdf")).isEqualTo("회의록");
    }

    @Test
    @DisplayName("머리 정보는 코드가 채운다: 회사명, 부서-연도-번호 문서번호, 연도까지 날짜, 사람 이름 작성자")
    void withHead() {
        String raw = "작성일: 4월" + NL + "작성 부서: 재무팀" + NL + "작성자: 지급 담당자" + NL + "문서번호: 아무거나" + NL + NL + "## 1. 요약" + NL + "글";
        var out = DocKindService.withHead("보고서", "자료/가.pdf", List.of(raw), "한빛상사");
        var meta = PdfMarkdownService.parse(out).meta();
        assertThat(meta).containsEntry("문서 종류", "보고서").containsEntry("회사명", "한빛상사");
        assertThat(meta.get("문서번호")).matches("재무-2026-\\d{4}");
        assertThat(meta.get("작성일")).matches("2026-04-\\d{2}");
        assertThat(meta.get("작성자")).matches("[가-힣]{2,4} (사원|주임|대리|과장|차장|팀장)").doesNotContain("담당");
        assertThat(PdfMarkdownService.parse(out).pageHtml().getFirst()).contains("요약");
        assertThat(DocKindService.withHead("보고서", "자료/가.pdf", out, "한빛상사")).isEqualTo(out);
    }

    @Test
    @DisplayName("제목 끝말로 종류를 정한다: 보고서·안내·정산이 \"회의\"보다 먼저")
    void kindBySuffix() {
        assertThat(DocKindService.guess("경영회의 출장실적 보고서.pdf")).isEqualTo("보고서");
        assertThat(DocKindService.guess("면접 회의 일정 안내.pdf")).isEqualTo("공문");
        assertThat(DocKindService.guess("회의비 정산서.pdf")).isEqualTo("정산·대조서");
        assertThat(DocKindService.guess("8월 경영회의록.pdf")).isEqualTo("회의록");
    }

    @Test
    @DisplayName("보안 등급은 대외비·사내한정·일반 중 하나로 맞춘다")
    void securityGrade() {
        assertThat(DocKindService.normSecurity("내부 업무용", "a")).isEqualTo("사내한정");
        assertThat(DocKindService.normSecurity("사내 일반", "a")).isEqualTo("일반");
        assertThat(DocKindService.normSecurity("대외비", "a")).isEqualTo("대외비");
        assertThat(DocKindService.SECURITY_GRADES).contains(DocKindService.normSecurity("", "x"));
    }

    @Test
    @DisplayName("날짜와 시각 사이에 공백, 작성자는 문서마다 다르고 김서연 고정이 아님")
    void dateGapAndAuthor() {
        assertThat(DocKindService.normDate("2026-08-04 14:00", "2026", "s")).isEqualTo("2026-08-04 14:00");
        assertThat(DocKindService.normDate("2026년 8월 4일 14:00", "2026", "s")).isEqualTo("2026-08-04 14:00");
        java.util.Set<String> names = new java.util.HashSet<>();
        for (int i = 0; i < 20; i++) names.add(DocKindService.authorOf("보고서", "자료/문서" + i + ".pdf"));
        assertThat(names.size()).isGreaterThan(5);
        assertThat(names).noneMatch(n -> n.startsWith("김서연"));
        assertThat(DocKindService.personName("김서연 대리", "s")).doesNotStartWith("김서연");
    }

    @Test
    @DisplayName("날짜는 연도까지, 이미 연도가 있으면 그대로, 시각은 둔다")
    void normDate() {
        assertThat(DocKindService.normDate("6월 26일", "2026", "s")).isEqualTo("2026-06-26");
        assertThat(DocKindService.normDate("2025-03-04", "2026", "s")).isEqualTo("2025-03-04");
        assertThat(DocKindService.normDate("6월 26일 14:00", "2026", "s")).isEqualTo("2026-06-26 14:00");
        assertThat(DocKindService.normDate("2026년 4월 12일", "2026", "s")).isEqualTo("2026-04-12");
        assertThat(DocKindService.normDate("", "2026", "s")).matches("2026-\\d{2}-\\d{2}");
        assertThat(DocKindService.personName("박서연 대리", "s")).isEqualTo("박서연 대리");
        assertThat(DocKindService.personName("박도현 총무팀 과장", "s")).isEqualTo("박도현 총무팀 과장");
        assertThat(DocKindService.personName("총무팀 담당자", "s")).isNotEqualTo("총무팀 담당자");
        assertThat(DocKindService.personName("마케팅팀 대리", "s")).isNotEqualTo("마케팅팀 대리");
        assertThat(DocKindService.personName("지급 담당자", "s")).isNotEqualTo("지급 담당자");
    }

    @Test
    @DisplayName("회사 이름은 설계도 code 로 정해져 같은 과제의 모든 문서가 같다")
    void companyStable() {
        var bp = new com.pair.domain.taskgen.dto.BlueprintDto("t", "s", "agency-promotion", "cat", List.of(), "sc", List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), null,
                List.of(), List.of(), List.of(), List.of(), List.of());
        assertThat(DocKindService.company(bp)).isEqualTo(DocKindService.company(bp)).endsWith("상사");
    }

    @Test
    @DisplayName("메일 머리는 보낸 사람·받는 사람·참조·보낸 날짜·제목이 채워진다(문서번호 없음)")
    void mailHead() {
        var out = DocKindService.withHead("메일", "자료/협의 메일.pdf", List.of("보낸 사람: 총무팀 담당" + NL + "받는 사람: 김과장" + NL + "보낸 날짜: 5월 3일" + NL + NL + "안녕하세요."), "한빛상사");
        var meta = PdfMarkdownService.parse(out).meta();
        assertThat(meta).containsKeys("보낸 사람", "받는 사람", "참조", "보낸 날짜", "제목").doesNotContainKey("문서번호");
        assertThat(meta.get("보낸 날짜")).isEqualTo("2026-05-03");
        assertThat(meta.get("참조")).isEqualTo("없음");
        assertThat(DocKindService.problem(DocKindService.kinds().get("메일"), out)).isNull();
    }

    @Test
    @DisplayName("소제목이 1개 이하면 실패, 조금 모자라면 경고만")
    void failOrWarn() {
        var bp = new com.pair.domain.taskgen.dto.BlueprintDto("t", "s", "c", "cat", List.of(), "sc", List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), null,
                List.of(), List.of(), List.of(new Doc("자료/회의 기록.pdf", "회의")), List.of(), List.of());
        String head = "문서 종류: 회의록" + NL + "문서번호: A-1" + NL + "작성일: 2026-11-01" + NL + "작성 부서: 구매팀" + NL + NL;
        var two = new com.pair.domain.taskgen.dto.BizDraftDto.DocDraft("자료/회의 기록.pdf", List.of(head + "## 1. 안건" + NL + "- a" + NL + "## 2. 논의 내용" + NL + "- b"));
        var one = new com.pair.domain.taskgen.dto.BizDraftDto.DocDraft("자료/회의 기록.pdf", List.of(head + "## 1. 안건" + NL + "- a"));
        var warn = DocKindService.check(bp, List.of(two));
        assertThat(warn.ok()).isFalse();
        assertThat(warn.level()).isEqualTo(com.pair.domain.taskgen.dto.GenCheckResultDto.WARN);
        var fail = DocKindService.check(bp, List.of(one));
        assertThat(fail.ok()).isFalse();
        assertThat(fail.level()).isNotEqualTo(com.pair.domain.taskgen.dto.GenCheckResultDto.WARN);
    }

    @Test
    @DisplayName("머리 정보와 소제목 3개 이상이면 통과, 아니면 실패")
    void check() {
        var kind = DocKindService.kinds().get("회의록");
        String head = "문서 종류: 회의록" + NL + "문서번호: A-1" + NL + "작성일: 2026-11-01" + NL + "작성 부서: 구매팀" + NL + NL;
        String good = head + "## 1. 안건" + NL + "- 지급 검토" + NL + "## 2. 논의 내용" + NL + "- 발언" + NL + "## 3. 결정 사항" + NL + "- 결정";
        assertThat(DocKindService.problem(kind, List.of(good))).isNull();
        assertThat(DocKindService.problem(kind, List.of(head + "## 1. 안건" + NL + "- 하나"))).contains("소제목이 모자랍니다");
        assertThat(DocKindService.problem(kind, List.of("## 1. 안건" + NL + "## 2. 논의 내용" + NL + "## 3. 결정 사항"))).contains("머리 정보");
        assertThat(DocKindService.problem(kind, List.of("그냥 글"))).contains("없습니다");
    }
}
