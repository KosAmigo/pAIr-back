package com.pair.domain.taskgen.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.pair.domain.taskgen.dto.GenCheckResultDto;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 통과한 개발 과제를 읽고 찾은 약점(설명 말투·판단 문구, 마감 사이 값, 시작 코드 군더더기)을 막는 규칙 */
class DevTaskQualityTest {

    @Test
    void mixedEndingsInDescriptionWarn() {
        GenCheckResultDto r = TaskWritingService.descriptionStyleCheck(List.of(
                "재활용 용기 회수센터의 접수 담당자는 장려금 지급 업무를 맡고 있습니다.",
                "운영팀은 월별 합계 목록을 받는 기능을 요청했다.",
                "월별 합계 조회 기능을 추가하세요."));
        assertThat(r.ok()).isFalse();
        assertThat(r.level()).isEqualTo(GenCheckResultDto.WARN);
        assertThat(r.detail()).contains("맡고 있습니다");
    }

    @Test
    void stockJudgmentPhraseWarns() {
        GenCheckResultDto r = TaskWritingService.descriptionStyleCheck(List.of(
                "운영팀은 합계 조회 기능을 요청했다.",
                "영수증이 없는 날짜의 합계 조회를 어떻게 처리할지 정하고 선택한 이유를 설명하세요."));
        assertThat(r.ok()).isFalse();
        assertThat(r.detail()).contains("같은 판단 요청 문구");
    }

    @Test
    void plainDescriptionWithOwnRequestPasses() {
        GenCheckResultDto r = TaskWritingService.descriptionStyleCheck(List.of(
                "차량운영팀은 충전비 영수증을 등록하는 도구를 쓰고 있다.",
                "운영팀은 정산 기준일별 합계를 조회하는 기능을 요청했다.",
                "영수증이 없는 날짜를 조회하면 어떻게 응답할지 결정하고 그 근거를 적어 주세요.",
                "ChargeReceiptLedger.totalFor를 구현하세요."));
        assertThat(r.ok()).isTrue();
    }

    @Test
    void writingPromptNoLongerPrescribesStockPhrase() {
        assertThat(TaskPromptService.WRITING_DEV).contains("never write the words \"정하고 선택한 이유를 설명하세요\"");
        assertThat(TaskPromptService.WRITING_DEV).doesNotContain("write only \"~를 정하고 선택한 이유를 설명하세요\"");
        assertThat(TaskPromptService.WRITING_DEV).contains("One ending style in the description");
    }

    @Test
    void blueprintPromptForbidsCutoffGapCases() {
        String p = TaskPromptService.devBlueprint(40, "depth", true);
        assertThat(p).contains("Cutoff rules").contains("never between them");
    }

    @Test
    void bizFillerPromptCarriesShapeRules() {
        assertThat(TaskPromptService.filler(true)).contains("4 or more sentences start with the same first word")
                .contains("a paragraph or list line is over 300 characters").contains("no added negation").contains("Never start sentences with a person");
    }

    @Test
    void codePromptForbidsGuardPadding() {
        String p = TaskPromptService.code("depth", true, 60, 1000);
        assertThat(p).contains("never with layers of guards around the same value");
    }
}
