package com.pair.domain.attempt.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;

class SectionsFilledTest {

    private static final List<String> HEADINGS = List.of("## 원인", "## 해결");

    @Test
    void 제목마다_본문이_있으면_채워진_것() {
        assertThat(AttemptService.sectionsFilled("## 원인\n캐시 오류\n## 해결\n키를 바꿈", HEADINGS)).isTrue();
    }

    @Test
    void 본문이_비어_있으면_채워지지_않은_것() {
        assertThat(AttemptService.sectionsFilled("## 원인\n\n## 해결\n키를 바꿈", HEADINGS)).isFalse();
    }

    @Test
    void 제목_글자가_본문에_먼저_나와도_제목_줄을_찾는다() {
        String doc = "머리말에 ## 원인 이라고 적어 둠\n## 원인\n캐시 오류\n## 해결\n키를 바꿈";
        assertThat(AttemptService.sectionsFilled(doc, HEADINGS)).isTrue();
    }

    /** 형태별 첫 유효 판정: 새로 받은 틀은 아직 비어 있고, 필수 제목마다 글을 쓰면 채워진 것 */
    @Test
    void 산출물_형태별_틀은_비어_있고_쓰면_채워진다() {
        var mail = com.pair.domain.taskgen.service.DeliverableService.template(new com.pair.domain.task.dto.DeliverableDto("MAIL_REPLY", "회신 메일.md",
                new com.pair.domain.task.dto.DeliverableDto.Mail("영업팀 김서연 대리", "", "Re: 환불 문의")), "환불 문의");
        List<String> mailHeadings = List.of("## 본문");
        assertThat(AttemptService.sectionsFilled(mail, mailHeadings)).isFalse();
        assertThat(AttemptService.sectionsFilled(mail + "환불은 가능합니다. 규정 3조 기준 14일 이내입니다.", mailHeadings)).isTrue();

        var memo = com.pair.domain.taskgen.service.DeliverableService.template(new com.pair.domain.task.dto.DeliverableDto("DECISION_MEMO", "의사결정 메모.md", null), "도입 검토");
        List<String> memoHeadings = com.pair.domain.taskgen.service.DeliverableService.Kind.DECISION_MEMO.headings();
        assertThat(AttemptService.sectionsFilled(memo, memoHeadings)).isFalse();
        String written = memo.replace("## 결정할 것\n", "## 결정할 것\n도입 여부\n").replace("## 추천과 이유\n", "## 추천과 이유\nA안, 비용이 낮다\n")
                .replace("## 더 확인할 것\n", "## 더 확인할 것\n계약 조건\n");
        assertThat(AttemptService.sectionsFilled(written, memoHeadings)).isTrue();
    }

    @Test
    void 본문에만_있고_제목_줄이_없으면_채워지지_않은_것() {
        assertThat(AttemptService.sectionsFilled("메모: ## 원인 ## 해결 메모\n더 쓴 글", HEADINGS)).isFalse();
    }
}
