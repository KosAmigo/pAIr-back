package com.pair.domain.taskgen.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.pair.domain.taskgen.dto.DevWritingDto;
import com.pair.domain.taskgen.dto.GenCheckResultDto;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 개발(출력 비교형) 8차 검토 고치기: 수사형 ID(Q8), 문장 속 날짜 모순(Q2) */
class DevReview8Test {

    @Test
    @DisplayName("한자음 숫자 두 글자 ID(마칠, 마팔)가 이웃해 있으면 차례 이름으로 걸린다")
    void twoCharSinoNumeralIds() {
        assertThat(OutputQualityService.badIdsInText("판매번호 마칠과 마팔을 같은 지점에서 나왔다")).contains("마칠", "마팔");
        // 낱말 하나(마칠 수 있다)는 이웃이 없어 걸리지 않는다
        assertThat(OutputQualityService.badIdsInText("오늘 안에 작업을 마칠 수 있다")).isEmpty();
        assertThat(OutputQualityService.badIdsInText("가구와 나이 차이를 비교했다")).isEmpty();
    }

    @Test
    @DisplayName("번호 자리에 쓴 고유어 수사(영수증 열, 묶음 아홉, 영수증 마흔둘)는 걸리고, 개수 표현은 걸리지 않는다")
    void nativeNumeralIds() {
        assertThat(OutputQualityService.badIdsInText("영수증 열 은 2번 중복됐다.\n묶음 아홉 이 늦었다.\n영수증 마흔둘 확인")).contains("영수증 열", "묶음 아홉", "영수증 마흔둘");
        assertThat(OutputQualityService.badIdsInInput("ADD 영수증 열 3000")).contains("영수증 열");
        // 개수, 사람 수, 일반 낱말은 오탐하지 않는다
        assertThat(OutputQualityService.badIdsInText("영수증 열 장을 확인했다. 묶음 아홉 개가 남았다. 영수증 다섯 건")).isEmpty();
        assertThat(OutputQualityService.badIdsInText("작업자 다섯이 모였다. 열이 나서 쉬었다. 하나를 골라 주세요. 열린 창구")).isEmpty();
        assertThat(OutputQualityService.badIdsInText("2026-04-28,들찬농산,감자,-")).isEmpty();
    }

    @Test
    @DisplayName("문서 머리 날짜보다 늦은 문장 속 날짜(11월 8일, 3월 31일)는 걸리고, 예정, 까지 문장과 먼 날짜는 걸리지 않는다")
    void proseDates() {
        String meeting = "# 3월 13일 회의 (2026-03-13)\n## 안건\n- 박준호: 3월 1일과 3월 31일의 초과 이용이 있었다.\n";
        GenCheckResultDto bad = OutputQualityService.artifactDates(List.of(new DevWritingDto.Artifact("docs/meeting-0313.md", meeting)));
        assertThat(bad.needsRegeneration()).isTrue();
        assertThat(bad.detail()).contains("3월 31일").doesNotContain("3월 1일 ");

        String guide = "# 정산 작성 안내\n작성일: 2026-11-07\n\n## 2.1 예\n11월 6일 500원, 7일 1,000원, 8일 1,500원인 민지의 자료를 본다.\n";
        GenCheckResultDto g = OutputQualityService.artifactDates(List.of(new DevWritingDto.Artifact("docs/ops-guide.md", guide)));
        assertThat(g.needsRegeneration()).isTrue();
        assertThat(g.detail()).contains("11월 8일");

        String future = meeting.replace("3월 1일과 3월 31일의 초과 이용이 있었다.", "3월 31일까지 정리할 예정이다. 3월 1일 이용분은 처리했다.");
        assertThat(OutputQualityService.artifactDates(List.of(new DevWritingDto.Artifact("docs/meeting-0313.md", future))).ok()).isTrue();
        // 로그는 보지 않고, 정책 문서에 날짜가 없으면 비교하지 않는다
        assertThat(OutputQualityService.artifactDates(List.of(new DevWritingDto.Artifact("docs/ops-guide.md", "# 안내\n11월 8일 접수"))).ok()).isTrue();
        assertThat(OutputQualityService.proseDatesAfter("1월 5일에 시작했고 9월 30일에 끝났다", LocalDate.of(2026, 3, 13))).isEmpty();
    }
}
