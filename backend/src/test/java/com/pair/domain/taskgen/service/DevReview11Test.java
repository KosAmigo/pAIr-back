package com.pair.domain.taskgen.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.pair.domain.taskgen.dto.BlueprintDto;
import com.pair.domain.taskgen.dto.BlueprintDto.Fact;
import com.pair.domain.taskgen.dto.BlueprintDto.Flaw;
import com.pair.domain.taskgen.dto.CommandListDto;
import com.pair.domain.taskgen.dto.CommandListDto.ArgType;
import com.pair.domain.taskgen.dto.CommandListDto.Command;
import com.pair.domain.taskgen.dto.CommandListDto.Kind;
import com.pair.domain.taskgen.dto.CommandListDto.Order;
import com.pair.domain.taskgen.dto.CommandListDto.OrderBy;
import com.pair.domain.taskgen.dto.CommandListDto.Output;
import com.pair.domain.taskgen.dto.DevDraftDto.FileDraft;
import com.pair.domain.taskgen.dto.OutputCaseDto;
import com.pair.domain.taskgen.service.BoundaryMutantService.Mutant;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 개발(출력 비교형) 11차 검토 고치기: 경계 변형 방향 피드백과 이웃 상수, 0L 오탐, 설계도 근거 검사, 자기 이름 되풀이, 출력 형식 공백 */
class DevReview11Test {

    private static List<FileDraft> files(String content) {
        return List.of(new FileDraft("src/Main.java", content));
    }

    private static BlueprintDto blueprint(List<Fact> facts, List<Flaw> flaws) {
        return new BlueprintDto("t", "s", "c", "k", List.of(), "sc", List.of(), facts, null, flaws, List.of(), List.of(), null, List.of(), List.of(), List.of(), List.of());
    }

    private static final String WORKSHOP_START = "class ProcessingDayPolicy {\n    java.time.LocalDate processingDate(java.time.LocalDateTime receivedAt) {\n        return receivedAt.toLocalDate();\n    }\n}\n";
    private static final String WORKSHOP_SOLUTION = "class ProcessingDayPolicy {\n    java.time.LocalDate processingDate(java.time.LocalDateTime receivedAt) {\n"
            + "        if (receivedAt.getHour() >= 17) {\n            return receivedAt.toLocalDate().plusDays(1);\n        }\n        return receivedAt.toLocalDate();\n    }\n}\n";
    private static final String WORKSHOP_TEXT = "접수 시각이 17시 정각부터는 다음 영업일로 처리한다. 3월 24일 16시 정각에 접수한 4석은 당일 묶음이다.";

    @Test
    @DisplayName("workshop: 변형이 쓰는 이웃 상수 16 도 경계 값이라 금지 목록에서 빠지고, 피드백은 16 이상 17 미만 입력을 요구한다")
    void neighbourConstantIsBoundaryAndFeedbackFollowsDirection() {
        Set<String> thresholds = BoundaryMutantService.thresholds(files(WORKSHOP_START), files(WORKSHOP_SOLUTION), WORKSHOP_TEXT);
        assertThat(thresholds).contains("17", "16");
        String forbidden = OutputQualityService.forbiddenValues(List.of(WORKSHOP_TEXT), "", List.of(), thresholds);
        assertThat(forbidden).doesNotContain("한 칸 위나 아래");
        assertThat(forbidden).doesNotContain("숫자: 16").doesNotContain("숫자: 17");

        List<Mutant> mutants = BoundaryMutantService.mutants(files(WORKSHOP_START), files(WORKSHOP_SOLUTION), WORKSHOP_TEXT);
        Mutant down = mutants.stream().filter(m -> m.after().contains(">= 16")).findFirst().orElseThrow();
        String feedback = BoundaryMutantService.feedback(List.of(down));
        assertThat(feedback).contains("16 이상 17 미만").contains("16 정각").contains("정확히 그 값으로").doesNotContain("한 칸 위나 아래");
    }

    @Test
    @DisplayName("workshop: 두 번째 재작성은 앞서 쓴 입력과 남은 변형 전부를 함께 알려 첫 피드백과 달라진다")
    void secondRewriteIsNotTheSameFeedback() {
        Mutant down = new Mutant("src/Main.java", "if (receivedAt.getHour() >= 17) {", "if (receivedAt.getHour() >= 16) {", "", "processingDate");
        Mutant other = new Mutant("src/Main.java", "if (x > 50) {", "if (x >= 50) {", "", "m");
        String first = BoundaryMutantService.feedback(List.of(down));
        String second = first + "\n" + BoundaryMutantService.retryNote(List.of(down, other), "DAY 2026-03-24T17:00\nDAY 2026-03-24T17:00");
        assertThat(second).isNotEqualTo(first).contains("이미 한 번 다시 썼지만").contains("`DAY 2026-03-24T17:00 / DAY 2026-03-24T17:00`").contains("if (x > 50) {");
    }

    @Test
    @DisplayName("sports, workspace: 0L, 0.0, 0d 와의 비교는 0 과의 비교라 변형하지 않고, 0 아닌 상수 비교는 변형한다")
    void suffixedZeroIsNotMutated() {
        String start = "class A { }";
        for (String cond : List.of("target <= 0L || limit <= 0L", "couponValue < 0L", "ratio > 0.0", "ratio > 0d", "ratio > 0.0f", "count < 0l")) {
            String solution = "class A {\n    boolean f(long target, long limit) {\n        if (" + cond + ") {\n            return false;\n        }\n        return true;\n    }\n}\n";
            assertThat(BoundaryMutantService.mutants(files(start), files(solution), "이상 초과")).as(cond).isEmpty();
        }
        String real = "class A {\n    boolean f(long target) {\n        if (target < 5L) {\n            return false;\n        }\n        return true;\n    }\n}\n";
        assertThat(BoundaryMutantService.mutants(files(start), files(real), "이상 초과")).isNotEmpty();
        String half = "class A {\n    boolean f(double ratio) {\n        if (ratio > 0.5) {\n            return false;\n        }\n        return true;\n    }\n}\n";
        assertThat(BoundaryMutantService.mutants(files(start), files(half), "이상 초과")).isNotEmpty();
    }

    @Test
    @DisplayName("workshop 1차: 임계값 결함은 정각 사실과 바로 앞 값 사실을 둘 다 요구한다")
    void thresholdNeedsBothSides() {
        Flaw flaw = new Flaw("17시 정각부터 다음 영업일인데 시작 코드는 접수 날짜 그대로", "ProcessingDayPolicy", "금요일 17:20 접수는 월요일 처리", "required_day_1", "17시 초과만 이월", "required_day_2");
        BlueprintDto oneSided = blueprint(List.of(new Fact("금요일 17:20 접수는 월요일 처리", "data/ledger.csv"), new Fact("17:10 접수는 다음 날 처리", "issues/ISSUE-1.md")), List.of(flaw));
        assertThat(OutputCaseService.thresholdFactProblems(oneSided)).hasSize(1);

        BlueprintDto both = blueprint(List.of(new Fact("16시 정각 접수는 당일 묶음", "issues/ISSUE-1.md"), new Fact("17시 정각 접수는 다음 묶음", "issues/ISSUE-1.md")), List.of(flaw));
        assertThat(OutputCaseService.thresholdFactProblems(both)).isEmpty();

        BlueprintDto dotAndBefore = blueprint(List.of(new Fact("17시 정각 접수는 다음 묶음", "issues/ISSUE-1.md"), new Fact("17시 직전 접수는 당일 묶음", "data/ledger.csv")), List.of(flaw));
        assertThat(OutputCaseService.thresholdFactProblems(dotAndBefore)).isEmpty();

        Flaw other = new Flaw("협력업체 견적에도 세금을 더함", "QuotePricing", "단가 11,000 x 3 = 33,000", "required_1", "전부 세금", "required_2");
        assertThat(OutputCaseService.thresholdFactProblems(blueprint(List.of(new Fact("33,000 지급", "logs/a.log")), List.of(other)))).isEmpty();
    }

    @Test
    @DisplayName("15차 member-tier: 필러 입력에 함정 기능의 이름과 상수 값 금지 목록을 주되 결함 설명과 오답은 주지 않는다")
    void fillerInputForbidsTrapNamesAndValues() {
        Flaw flaw = new Flaw("30만 원 이상이면 실버인데 시작 코드는 초과로 계산해 경계 값에서 등급이 어긋난다", "TierPolicy.tierOf (src/member/TierPolicy.java)",
                "김하나: 누적 300,000원이면 실버 등급으로 올립니다.", "tierAtBoundary", "초과만 실버", "tierBelowBoundary");
        BlueprintDto bp = new BlueprintDto("t", "s", "c", "k", List.of(), "회원 등급 혜택", List.of("기존: TierPolicy.tierOf(long total): String", "추가: BenefitCalculator.discountFor(long total): long"),
                List.of(), null, List.of(flaw), List.of(), List.of(), null, List.of(), List.of(), List.of(), List.of(), List.of(), List.of("src/member/TierPolicy.java"),
                List.of(new BlueprintDto.Filler("src/member/ReceiptFormatter.java", "영수증 문구를 만드는 클래스", false)));
        assertThat(FillerService.forbiddenNames(bp)).contains("TierPolicy", "tierOf", "BenefitCalculator", "discountFor").doesNotContain("java");
        assertThat(FillerService.forbiddenValues(bp)).containsExactly("300,000");
        List<String> in = FillerService.inputs(bp, java.util.Map.of("src/member/ReceiptFormatter.java", 800), "");
        String java = in.getFirst();
        assertThat(java).contains("이 파일에 쓰지 않을 것", "TierPolicy", "discountFor", "300,000");
        assertThat(java).doesNotContain("초과만 실버").doesNotContain("경계 값에서 등급이 어긋난다");
    }

    @Test
    @DisplayName("course-intake: 낱말이 없어도 경계 양쪽 값의 결과가 다른 두 기록이면 통과하고, 한쪽 값만 있으면 숫자로 설명하는 메시지로 실패한다")
    void thresholdIsJudgedByNumbers() {
        Flaw flaw = new Flaw("17시 20분 정각부터 다음 영업일인데 시작 코드는 접수 날짜 그대로", "IntakeDayPolicy", "금요일 17:20 접수는 월요일 처리", "required_day_1", "17시 20분 초과만 이월", "required_day_2");
        BlueprintDto bothSides = blueprint(List.of(new Fact("금요일 17:20 접수는 월요일 처리", "data/ledger.csv"), new Fact("금요일 17:19 접수는 금요일 처리", "issues/ISSUE-1.md")), List.of(flaw));
        assertThat(OutputCaseService.thresholdFactProblems(bothSides)).isEmpty();

        BlueprintDto oneSide = blueprint(List.of(new Fact("금요일 17:20 접수는 월요일 처리", "data/ledger.csv"), new Fact("금요일 17:30 접수는 월요일 처리", "issues/ISSUE-1.md")), List.of(flaw));
        List<String> problems = OutputCaseService.thresholdFactProblems(oneSide);
        assertThat(problems).hasSize(1);
        assertThat(problems.getFirst()).contains("숫자").contains("다른 건의 기록").doesNotContain("글자 그대로");
    }

    @Test
    @DisplayName("night 1차: 근거 숫자가 딱 떨어지면(20,000 x 800/1000) 막고, 나머지가 생기면(20,001 x 803/1000) 통과")
    void roundingEvidenceNeedsRemainder() {
        assertThat(OutputCaseService.remainderExists("기준액 20,000원, 지급률 800/1000이라 16,000원")).isFalse();
        assertThat(OutputCaseService.remainderExists("기준액 20,001원, 지급률 803/1000")).isTrue();
        assertThat(OutputCaseService.remainderExists("숫자 없는 문장")).isTrue();

        String what = "수당은 십원 미만 버림인데 시작 코드는 원 단위 반올림";
        Flaw exact = new Flaw(what, "NightRatePolicy", "오지현: 기준액 20,000원에 800/1000을 곱해 지급했다", "required_1", "원 단위 반올림", "required_2");
        assertThat(OutputCaseService.roundingFactProblems(blueprint(List.of(), List.of(exact)))).hasSize(1);
        Flaw remainder = new Flaw(what, "NightRatePolicy", "정수민: 기준액 20,001원에 803/1000을 곱해 지급했다", "required_1", "원 단위 반올림", "required_2");
        assertThat(OutputCaseService.roundingFactProblems(blueprint(List.of(), List.of(remainder)))).isEmpty();
    }

    @Test
    @DisplayName("night: 줄 머리 이름이 같은 줄 둘째 문장 머리에서 되풀이되면 걸리고, 다른 이름이나 문장 속 이름은 걸리지 않는다")
    void selfNameInSecondSentence() {
        assertThat(OutputQualityService.hesitations("박유진: 센터 담당자와 일정을 살펴봤다. 박유진은 다음 주에 보고했다.")).hasSize(1);
        assertThat(OutputQualityService.hesitations("- **정수민** (09-16 10:00): 시설 근무를 확인했다. 정수민의 기준액은 20,001원이다.")).hasSize(1);
        assertThat(OutputQualityService.hesitations("박유진: 센터 담당자는 박유진에게 일정을 물었다. 일정은 맞다.")).isEmpty();
        assertThat(OutputQualityService.hesitations("박유진: 일정을 살펴봤다. 최은서는 다음 주에 보고했다.")).isEmpty();
    }

    @Test
    @DisplayName("sports: 출력 형식 문장 끝 마침표 뒤에 공백이 있고 날짜 문장이 이어 붙지 않는다")
    void outputFormatHasSpaceBeforeDate() {
        var commands = new CommandListDto("Roster", "club.Roster", "", "", "", "", "", List.of(), List.of(
                new Command("ROSTER", Kind.QUERY, List.of(ArgType.INT), "roster", Output.STRING, new Order(OrderBy.INPUT, ""))));
        List<String> lines = OutputCaseService.ioLines(commands, List.of("기존: Roster.roster(long target): String"),
                List.of(new OutputCaseDto("required_1", "", true, "", "ROSTER 3", "A,B", null)));
        String format = lines.stream().filter(s -> s.startsWith("출력 형식")).findFirst().orElseThrow();
        assertThat(format).contains("쉼표(,)로 잇습니다. 날짜는 YYYY-MM-DD").doesNotContain("잇습니다.날짜는");
        var plain = new CommandListDto("Roster", "club.Roster", "", "", "", "", "", List.of(), List.of(
                new Command("COUNT", Kind.QUERY, List.of(), "count", Output.INT)));
        String plainFormat = OutputCaseService.ioLines(plain, List.of("기존: Roster.count(): long"), List.of()).stream().filter(s -> s.startsWith("출력 형식")).findFirst().orElseThrow();
        assertThat(plainFormat).contains("입니다. 날짜는 YYYY-MM-DD");
    }
}
