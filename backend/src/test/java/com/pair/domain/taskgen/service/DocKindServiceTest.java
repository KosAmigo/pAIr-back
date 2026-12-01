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
    @DisplayName("틀 파일에 4종류가 있다")
    void kindsLoaded() {
        assertThat(DocKindService.kinds().keySet()).containsExactly("회의록", "보고서", "정산·대조서", "공문");
        assertThat(DocKindService.promptFor("회의록")).contains("안건").contains("후속 조치").contains("문서 종류: 회의록");
    }

    @Test
    @DisplayName("한 과제 안의 문서는 서로 다른 종류가 된다")
    void mixedKinds() {
        var k = DocKindService.assign(List.of(new Doc("자료/가.pdf", "정산 내역"), new Doc("자료/나.pdf", "정산 대조"), new Doc("자료/다.pdf", "x")));
        assertThat(k.values()).doesNotHaveDuplicates().hasSize(3);
        assertThat(k.get("자료/가.pdf")).isEqualTo("정산·대조서");
    }

    @Test
    @DisplayName("머리 정보의 종류·문서번호가 빠지면 코드가 채운다 (다시 쓰지 않는다)")
    void withHead() {
        var out = DocKindService.withHead("보고서", "자료/가.pdf", List.of("## 1. 요약" + NL + "글"));
        var meta = PdfMarkdownService.parse(out).meta();
        assertThat(meta).containsEntry("문서 종류", "보고서");
        assertThat(meta.get("문서번호")).startsWith("RPT-");
        assertThat(DocKindService.withHead("보고서", "자료/가.pdf", out)).isEqualTo(out);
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
