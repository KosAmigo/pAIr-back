package com.pair.domain.taskgen.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.pair.domain.taskgen.dto.CommandListDto;
import com.pair.domain.taskgen.dto.CommandListDto.ArgType;
import com.pair.domain.taskgen.dto.CommandListDto.Command;
import com.pair.domain.taskgen.dto.CommandListDto.Kind;
import com.pair.domain.taskgen.dto.CommandListDto.Order;
import com.pair.domain.taskgen.dto.CommandListDto.OrderBy;
import com.pair.domain.taskgen.dto.CommandListDto.Output;
import com.pair.domain.taskgen.dto.DevDraftDto.FileDraft;
import com.pair.domain.taskgen.dto.DevOutputBlueprintDto;
import com.pair.domain.taskgen.dto.GenCheckResultDto;
import com.pair.domain.taskgen.dto.OutputCaseDto;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 개발(출력 비교형) 3차 검토 고치기: 저장 안 함, 필러만 다시 번역, 필러 크기, 사례 중복·ID·갈아엎기 검사, STRING 순서 문장 */
class DevReview3Test {

    private static GenCheckResultDto fail(String name) {
        return new GenCheckResultDto(name, false, "x");
    }

    @Test
    @DisplayName("세 언어 중 하나라도 실패하면 저장하지 않는다(Java 기준 과제도)")
    void languageFailureIsNotStored() {
        List<GenCheckResultDto> ok = List.of(new GenCheckResultDto("세 언어 출제: Python", true, "ok"), new GenCheckResultDto("세 언어 출제: C++", true, "ok"));
        List<GenCheckResultDto> cppFailed = List.of(new GenCheckResultDto("세 언어 출제: Python", true, "ok"), fail("세 언어 출제: C++"));
        assertThat(DevTaskGeneratorService.languagesOk(ok)).isTrue();
        assertThat(DevTaskGeneratorService.languagesOk(cppFailed)).isFalse();
        assertThat(DevTaskGeneratorService.languagesOk(List.of(fail(DevTaskGeneratorService.LANGUAGES_CHECK)))).isFalse();
        // 다른 검사의 실패는 이 규칙이 아니다(옛 방식대로 실패 표시와 함께 저장)
        assertThat(DevTaskGeneratorService.languagesOk(List.of(fail("정답이 모든 사례와 같음")))).isTrue();
    }

    @Test
    @DisplayName("컴파일 오류가 필러 파일에서만 나면 그 필러만 다시 옮긴다")
    void onlyFillerErrorsNarrowTheRetry() {
        Set<String> fillers = Set.of("checklisttemplatestore", "receiptarchiveindex");
        String feedback = "- 컴파일: src/checklist/checklist_template_store.h:60: error: conflicts with a previous declaration\n  ChecklistTemplateStore.h:60 note";
        assertThat(TranslationService.fillersToRedo(feedback, fillers)).containsExactly("checklisttemplatestore");
        // 핵심 파일이 같이 나오면 전체를 다시 옮긴다
        assertThat(TranslationService.fillersToRedo(feedback + "\n- 컴파일: src/checklist/inspection_board.cpp:10: error", fillers)).isEmpty();
        // 파일을 가리키지 않는 실패(출력 불일치)가 섞여도 전체
        assertThat(TranslationService.fillersToRedo(feedback + "\n- 정답 출력: 사례 required_1 3번째 줄이 다릅니다", fillers)).isEmpty();
        // 경고와 고칠 방향 마디는 건너뛴다
        assertThat(TranslationService.fillersToRedo(feedback + "\n- (경고) 언어 관례: 어쩌고 receipt_archive_index.py", fillers)).containsExactly("checklisttemplatestore");
        assertThat(TranslationService.fillersToRedo("", fillers)).isEmpty();
    }

    @Test
    @DisplayName("앞 번역이 없으면 필러만 다시 옮기는 재시도도 없다")
    void noNarrowedRetryWithoutPreviousTranslation() {
        TranslationService.OutputRetry retry = new TranslationService.OutputRetry();
        assertThat(retry.simplerTryLeft("- 컴파일: store.h:3: error")).isFalse();
    }

    @Test
    @DisplayName("필러 크기: 필요한 파일 최대 < 필러 최소이면 필러 절반을 필요한 파일 크기로 맞춘다(합계는 지킴)")
    void fillerSizesOverlapNeededFiles() {
        List<String> paths = List.of("src/a/F1.java", "src/a/F2.java", "src/a/F3.java", "src/a/F4.java");
        List<Integer> needed = List.of(1800, 1500, 2800);
        Map<String, Integer> sizes = FillerService.devSizes(paths, needed, 5000);
        assertThat(sizes.values().stream().min(Integer::compare).orElseThrow()).isLessThanOrEqualTo(3100);
        assertThat(FillerService.neededHiddenBySize(needed, List.copyOf(sizes.values()))).isFalse();
        assertThat(sizes.values().stream().mapToInt(Integer::intValue).sum()).isGreaterThanOrEqualTo(4 * 5000);
        // 필요한 파일 최대가 이미 평균 이상이면 그대로
        assertThat(FillerService.devSizes(paths, List.of(6000), 5000).values()).containsOnly(5000);
        // 크기만으로 가려지는 경우를 알린다
        assertThat(FillerService.neededHiddenBySize(needed, List.of(4200, 5000))).isTrue();
        assertThat(FillerService.neededHiddenBySize(needed, List.of(2800, 5000))).isFalse();
    }

    private static OutputCaseDto required(String name, String input) {
        return new OutputCaseDto(name, "", false, "", input, null);
    }

    @Test
    @DisplayName("숨은 필수 사례의 입력 값이 설명·NOTES 시연 문장과 같으면 걸린다(다른 값이면 통과)")
    void caseOverlapWithDemonstration() {
        List<String> description = List.of("접수 시스템을 만든다.", "기본 장비 100과 100, 상위 장비 150에 예산 350이면 200이 된다.");
        String notes = "기본 장비 두 대와 상위 장비 한 대를 점검하면 예산 350원 안에서 점수 200점이 나온다.";
        List<OutputCaseDto> same = List.of(required("required_5", "ADD 기본 100\nADD 기본 100\nADD 상위 150\nBUDGET 350"));
        GenCheckResultDto r = OutputQualityService.caseOverlap(same, description, notes);
        assertThat(r.needsRegeneration()).isTrue();
        assertThat(r.detail()).contains("required_5");
        List<OutputCaseDto> other = List.of(required("required_5", "ADD 기본 130\nADD 기본 130\nADD 상위 170\nBUDGET 520"));
        assertThat(OutputQualityService.caseOverlap(other, description, notes).needsRegeneration()).isFalse();
        // 공개 사례와 선택 사례는 보지 않는다
        assertThat(OutputQualityService.caseOverlap(List.of(new OutputCaseDto("sample_1", "", false, "", "BUDGET 350 POINTS 200", null)), description, notes).needsRegeneration()).isFalse();
        // 날짜와 쉼표 숫자도 같은 값으로 본다
        List<String> d2 = List.of("6월 2일에 4단위와 3단위, 용량 5이면 6월 1일과 6월 3일에 나눈다.");
        assertThat(OutputQualityService.caseOverlap(List.of(required("required_7", "HOLIDAY 2026-06-02\nPLAN 4 3 5")), d2, "").needsRegeneration()).isFalse(); // 두 자리 이상 수가 없다
        assertThat(OutputQualityService.caseOverlap(List.of(required("required_7", "HOLIDAY 2026-06-02\nPLAN 1000 3 2500")), List.of("6월 2일 휴무, 1,000단위와 2,500단위이면 나눈다."), "").needsRegeneration()).isTrue();
    }

    @Test
    @DisplayName("ID: 한 글자 한글, 가나다·한자음 숫자 차례 이름은 걸리고 R-1042 꼴과 사람 이름은 통과")
    void unrealisticIds() {
        assertThat(OutputQualityService.badIdsInInput("ADD 거 5000\nADD 너 4000")).contains("거", "너");
        assertThat(OutputQualityService.badIdsInInput("RECEIVE 가 100")).contains("가");
        assertThat(OutputQualityService.badIdsInText("접수번호 접수가와 접수나, 회원칠과 회원팔")).contains("접수가", "접수나", "회원칠", "회원팔");
        assertThat(OutputQualityService.badIdsInText("영수증가 영수증나")).hasSize(2);
        assertThat(OutputQualityService.badIdsInInput("ADD R-1042 5000\nADD ORD-7781 3000\nADD 태희 4000\nADD 지수 6000")).isEmpty();
        assertThat(OutputQualityService.badIdsInText("고객사는 고객이 요청한 접수를 접수하고 회원을 확인한다")).isEmpty();
        assertThat(OutputQualityService.idsInCases(List.of(required("required_1", "ADD 하 1"))).needsRegeneration()).isTrue();
        assertThat(OutputQualityService.idsInCases(List.of(required("required_1", "ADD R-1042 1"))).needsRegeneration()).isFalse();
        assertThat(OutputQualityService.idsInText("접수일과 접수삼은 접수오").needsRegeneration()).isTrue();
    }

    @Test
    @DisplayName("정답이 시작 코드 줄의 절반 이상을 바꾸면 경고(실패 수준은 경고)")
    void rewriteWarning() {
        String start = "class A {\n  int f() {\n    return 1;\n  }\n  int g() {\n    return 2;\n  }\n  int h() {\n    return 3;\n  }\n}\n";
        List<FileDraft> startFiles = List.of(new FileDraft("src/a/A.java", start));
        List<FileDraft> small = List.of(new FileDraft("src/a/A.java", start.replace("return 3;", "return 4;")));
        assertThat(OutputQualityService.changedRatio(startFiles, small)).isLessThan(0.2);
        assertThat(OutputQualityService.rewrite(startFiles, small).ok()).isTrue();
        List<FileDraft> big = List.of(new FileDraft("src/a/A.java", "class A {\n  int total() {\n    return 9;\n  }\n}\n"));
        assertThat(OutputQualityService.changedRatio(startFiles, big)).isGreaterThanOrEqualTo(0.5);
        GenCheckResultDto warn = OutputQualityService.rewrite(startFiles, big);
        assertThat(warn.ok()).isFalse();
        assertThat(warn.needsRegeneration()).isFalse(); // 경고라 다시 만들지 않는다
        // 정답이 건드리지 않은 파일은 바꾸지 않은 것
        assertThat(OutputQualityService.changedRatio(startFiles, List.of())).isEqualTo(0.0);
    }

    @Test
    @DisplayName("M1: 결함마다 다른 규칙(wrongAnswer)과 그것을 가르는 숨은 사례(separatedBy)가 있어야 한다")
    void otherRulePerFlaw() {
        var cases = List.of(new com.pair.domain.taskgen.dto.BlueprintDto.Case("sample_1", "s", "1", "", null, null, false),
                new com.pair.domain.taskgen.dto.BlueprintDto.Case("required_1", "s", "2", "b", null, null, false));
        var ok = new com.pair.domain.taskgen.dto.BlueprintDto.Flaw("합계 반올림", "A.f", "e", "required_1", "합계에서 한 번 반올림", "required_1");
        var noRule = new com.pair.domain.taskgen.dto.BlueprintDto.Flaw("합계 반올림", "A.f", "e", "required_1", "", "required_1");
        var publicSep = new com.pair.domain.taskgen.dto.BlueprintDto.Flaw("합계 반올림", "A.f", "e", "required_1", "합계에서 한 번 반올림", "sample_1");
        assertThat(OutputCaseService.otherRuleProblems(bp(cases, ok))).isEmpty();
        assertThat(OutputCaseService.otherRuleProblems(bp(cases, noRule))).hasSize(1);
        assertThat(OutputCaseService.otherRuleProblems(bp(cases, publicSep))).hasSize(1);
    }

    private static com.pair.domain.taskgen.dto.BlueprintDto bp(List<com.pair.domain.taskgen.dto.BlueprintDto.Case> cases, com.pair.domain.taskgen.dto.BlueprintDto.Flaw flaw) {
        return new com.pair.domain.taskgen.dto.BlueprintDto("t", "s", "c", "기능 구현", List.of(), "상황", List.of(), List.of(), List.of(), List.of(flaw), List.of(), List.of(), null,
                List.of(), List.of(), List.of(), List.of(), cases, List.of(), List.of());
    }

    private static Command joined(Order order) {
        return new Command("PLAN", Kind.QUERY, List.of(ArgType.INT), "plan", Output.STRING, order);
    }

    @Test
    @DisplayName("여러 항목을 이은 STRING 출력도 순서를 적고, 코드가 요구사항에 순서 문장을 넣고, 정답 출력 순서를 확인한다")
    void stringOutputOrder() {
        Command c = joined(new Order(OrderBy.NAME, ""));
        assertThat(OutputCaseService.ordered(c)).isTrue();
        assertThat(OutputCaseService.ordered(joined(null))).isFalse();
        assertThat(OutputCaseService.orderSentence(c)).contains("PLAN").contains("이름순");
        // normalized 가 STRING 의 order 를 지우지 않는다
        CommandListDto list = new CommandListDto("Meal", "meal.Meal", null, null, null, null, null, List.of(), List.of(c));
        assertThat(OutputCaseService.normalized(list).commands().getFirst().order()).isNotNull();
        // 정답 출력이 이름순이 아니면 걸린다(; 로 이은 항목)
        List<OutputCaseDto> cases = List.of(new OutputCaseDto("required_1", "", false, "", "PLAN 5", null));
        assertThat(OutputCaseService.orderRunProblems(list, cases, Map.of("required_1", "지수=6000;태희=4000\n"))).isEmpty();
        assertThat(OutputCaseService.orderRunProblems(list, cases, Map.of("required_1", "태희=4000;지수=6000\n"))).hasSize(1);
        // 사례 계획에 ; 로 이은 기대 출력이 있는데 order 가 없으면 설계도 문제
        var plan = new DevOutputBlueprintDto.CasePlan("required_1", "PLAN 5", "태희=4000;지수=6000", "b", false);
        CommandListDto noOrder = new CommandListDto("Meal", "meal.Meal", null, null, null, null, null, List.of(), List.of(joined(null)));
        DevOutputBlueprintDto bp = new DevOutputBlueprintDto("t", "s", "c", "기능 구현", List.of(), "상황", List.of(), List.of(), List.of(), List.of(), List.of(), noOrder, List.of(plan), List.of(), List.of());
        assertThat(OutputCaseService.stringOrderProblems(bp)).hasSize(1);
        DevOutputBlueprintDto withOrder = new DevOutputBlueprintDto("t", "s", "c", "기능 구현", List.of(), "상황", List.of(), List.of(), List.of(), List.of(), List.of(), list, List.of(plan), List.of(), List.of());
        assertThat(OutputCaseService.stringOrderProblems(withOrder)).isEmpty();
    }
}
