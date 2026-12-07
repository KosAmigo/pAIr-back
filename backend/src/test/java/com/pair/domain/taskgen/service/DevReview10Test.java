package com.pair.domain.taskgen.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.pair.domain.taskgen.dto.CommandListDto;
import com.pair.domain.taskgen.dto.CommandListDto.ArgType;
import com.pair.domain.taskgen.dto.CommandListDto.Command;
import com.pair.domain.taskgen.dto.CommandListDto.Kind;
import com.pair.domain.taskgen.dto.CommandListDto.Output;
import com.pair.domain.taskgen.dto.CommandListDto.Order;
import com.pair.domain.taskgen.dto.CommandListDto.OrderBy;
import com.pair.domain.taskgen.dto.DevDraftDto.FileDraft;
import com.pair.domain.taskgen.dto.ReviewResultDto.Violation;
import com.pair.domain.taskgen.service.BoundaryMutantService.Mutant;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 개발(출력 비교형) 10차 검토 고치기: 경계 값 금지 목록, 동치 변형 오탐, 재작성 대상, 근거 점검 오탐, 자기 이름 되풀이 말투, 출력 형식 문구 */
class DevReview10Test {

    private static List<FileDraft> files(String content) {
        return List.of(new FileDraft("src/Main.java", content));
    }

    @Test
    @DisplayName("food: 정답이 비교하는 임계값 50은 금지 목록에서 빠지고 정확히 쓰라고 알린다")
    void thresholdIsNotForbidden() {
        String start = "class FoodOrder {\n    long discount(long boxes) {\n        return boxes >= 50 ? 5000 : 0;\n    }\n}\n";
        String solution = start.replace(">= 50", "> 50");
        String text = "포장 할인은 수량 50상자를 넘으면 적용한다. 예: 수량 70상자, 청구액 120000원";

        Set<String> thresholds = BoundaryMutantService.thresholds(files(start), files(solution), text);
        assertThat(thresholds).containsExactly("50");

        String without = OutputQualityService.forbiddenValues(List.of(text), "", List.of());
        assertThat(without).contains("50");
        String with = OutputQualityService.forbiddenValues(List.of(text), "", List.of(), thresholds);
        assertThat(with).contains("70", "120000").contains("[경계 값").contains("50");
        assertThat(with.substring(0, with.indexOf("[경계 값"))).doesNotContain("50,").doesNotContain(" 50\n");
    }

    @Test
    @DisplayName("pickup: 시작일이 종료일보다 늦으면 두 날짜를 맞바꾸는 줄은 변형하지 않는다(동치 변형)")
    void swapLineIsEquivalent() {
        String start = "class Ledger {\n    long between(java.time.LocalDate fromDate, java.time.LocalDate toDate) {\n        return 0;\n    }\n}\n";
        String solution = """
                class Ledger {
                    long between(java.time.LocalDate fromDate, java.time.LocalDate toDate) {
                        if (fromDate.isAfter(toDate)) {
                            java.time.LocalDate t = fromDate;
                            fromDate = toDate;
                            toDate = t;
                        }
                        return 0;
                    }
                }
                """;
        assertThat(BoundaryMutantService.mutants(files(start), files(solution), "17:20 이후 접수는 다음 영업일, 시작일부터 종료일까지")).isEmpty();

        String real = solution.replace("fromDate = toDate;\n            toDate = t;", "log();");
        assertThat(BoundaryMutantService.mutants(files(start), files(real), "시작일부터 종료일까지")).isNotEmpty();
    }

    @Test
    @DisplayName("큰 쪽, 작은 쪽을 고르는 삼항식은 연산자를 바꿔도 같아 변형하지 않는다")
    void minMaxIsEquivalent() {
        String start = "class P { long f(long a, long b) { return 0; } }";
        String solution = "class P { long f(long a, long b) {\n        return a > b ? a : b;\n    } }";
        assertThat(BoundaryMutantService.mutants(files(start), files(solution), "이상 초과")).isEmpty();
    }

    @Test
    @DisplayName("workshop: 변형 줄의 메서드를 부르는 명령의 사례를 다시 쓴다(메서드, 호출 사슬)")
    void redoTargetFollowsMethodChain() {
        String solution = """
                class Benefits {
                    long payable(long a) {
                        return a;
                    }
                    java.util.List<String> affordableOrders(long limit) {
                        if (amount > limit) {
                            return null;
                        }
                        return null;
                    }
                    String affordable(long limit) {
                        return String.join(";", affordableOrders(limit));
                    }
                }
                """;
        String[] lines = solution.split("\n", -1);
        assertThat(BoundaryMutantService.methodOf(lines, 5)).isEqualTo("affordableOrders");
        assertThat(BoundaryMutantService.callers(files(solution), "affordableOrders")).contains("affordableOrders", "affordable").doesNotContain("payable");

        List<Mutant> m = BoundaryMutantService.mutants(files("class Benefits {}"), files(solution), "예산과 같아도 선택, 이상");
        assertThat(m).isNotEmpty().allMatch(x -> x.method().equals("affordableOrders"));
    }

    @Test
    @DisplayName("살아남은 변형은 하나만이 아니라 앞의 몇 개를 모두 피드백에 싣는다")
    void feedbackListsAllSurvivors() {
        Mutant a = new Mutant("src/A.java", "if (x > 50) {", "if (x >= 50) {", "", "m");
        Mutant b = new Mutant("src/A.java", "if (h >= 17) {", "if (h >= 16) {", "", "n");
        String f = BoundaryMutantService.feedback(List.of(a, b));
        assertThat(f).contains("`if (x > 50) {` 를 `if (x >= 50) {` 로").contains("`if (h >= 17) {` 를 `if (h >= 16) {` 로").contains("정확히 그 값으로");
    }

    @Test
    @DisplayName("partner, rental, workshop: 말한 사람이 줄 머리에서 자기 이름을 3인칭으로 되풀이하면 걸리고, 보통 문장은 걸리지 않는다")
    void selfNameRepetition() {
        assertThat(OutputQualityService.hesitations("- 정수빈: 정수빈의 혼합 매입 전표에는 세액이 들어 있다.")).hasSize(1);
        assertThat(OutputQualityService.hesitations("박민재: 박민재가 제시한 기준은 구매일이다.")).hasSize(1);
        assertThat(OutputQualityService.hesitations("**배유진** (04-03 10:18): 배유진은 상담팀에 전달했다.")).hasSize(1);
        assertThat(OutputQualityService.hesitations("김도현: 김도현은 쿠폰을 먼저 뺀다고 했다.")).hasSize(1);
        assertThat(OutputQualityService.hesitations("정수빈: 제 혼합 매입 전표에는 세액이 들어 있습니다.\n박민재: 정수빈의 전표는 맞습니다.\n**배유진** (04-03 10:18): 상담팀에 전달했다.")).isEmpty();
        assertThat(OutputQualityService.hesitation("정수빈: 정수빈의 전표").ok()).isFalse();
    }

    @Test
    @DisplayName("joint: optional 사례에 대한 근거 지적은 실패가 아니라 경고로 낮춘다")
    void optionalViolationIsSoftened() {
        Violation optional = new Violation("M2", "12,000 x 5 x 0.35 = 21,000", "[hiddenCase:optional_3]", "근거가 규칙을 못 가른다");
        Violation required = new Violation("M2", "근거가 사례를 못 정한다", "[hiddenCase:required_2]", "근거 문장을 고친다");
        var f = DevOutputRunService.filterBacking(List.of(optional, required), name -> false);
        assertThat(f.softened()).containsExactly(optional);
        assertThat(f.kept()).containsExactly(required);
        assertThat(f.dropped()).isEmpty();
    }

    @Test
    @DisplayName("joint: 두 규칙이 같은 값이라는 주장은 시작 코드가 그 사례에서 정답과 다른 출력을 내면 버리고, 같으면 남긴다")
    void sameValueClaimIsCheckedByRunning() {
        Violation claim = new Violation("M2", "18,750 x 0.35 = 6,562.5는 버림과 반올림 모두 6,560이므로 사례로 구별할 수 없다", "[hiddenCase:required_1]", "두 규칙이 같은 값이다");
        var dropped = DevOutputRunService.filterBacking(List.of(claim), name -> name.equals("required_1"));
        assertThat(dropped.dropped()).containsExactly(claim);
        assertThat(dropped.kept()).isEmpty();

        var kept = DevOutputRunService.filterBacking(List.of(claim), name -> false);
        assertThat(kept.kept()).containsExactly(claim);

        Violation other = new Violation("M2", "근거 문장에 이 값이 없다", "[hiddenCase:required_1]", "근거를 추가한다");
        assertThat(DevOutputRunService.filterBacking(List.of(other), name -> true).kept()).containsExactly(other);
    }

    @Test
    @DisplayName("workshop: 항목을 이은 문자열을 내는 명령이 있으면 출력 형식 문구가 쉼표 목록과 다르다고 알린다")
    void outputFormatMentionsJoinedStrings() {
        var commands = new CommandListDto("Benefits", "shop.Benefits", "", "", "", "", "", List.of(), List.of(
                new Command("PAYABLE", Kind.QUERY, List.of(), "payable", Output.INT),
                new Command("AFFORDABLE", Kind.QUERY, List.of(ArgType.INT), "affordable", Output.STRING, new Order(OrderBy.INPUT, ""))));
        List<String> lines = OutputCaseService.ioLines(commands, List.of("기존: Benefits.payable(): long", "기존: Benefits.affordable(long limit): String"),
                List.of(new com.pair.domain.taskgen.dto.OutputCaseDto("required_1", "", true, "", "PAYABLE\nAFFORDABLE 100", "10\nA;B", null)));
        String format = lines.stream().filter(s -> s.startsWith("출력 형식")).findFirst().orElseThrow();
        assertThat(format).contains("`AFFORDABLE` 는 항목을 이은 문자열").contains("세미콜론(;)").doesNotContain("`PAYABLE`");
    }
}
