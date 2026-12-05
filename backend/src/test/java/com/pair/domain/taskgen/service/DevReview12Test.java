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
import com.pair.domain.taskgen.dto.DevWritingDto;
import com.pair.domain.taskgen.dto.OutputCaseDto;
import com.pair.domain.taskgen.service.BoundaryMutantService.Mutant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 개발(출력 비교형) 12차 검토 고치기: 상수 경계 변형, 이은 문자열 문장, 기호 맞추기, 근거 경계 값, answer.md, 임계값 판정, 가운데점 */
class DevReview12Test {

    private static List<FileDraft> files(String content) {
        return List.of(new FileDraft("src/Main.java", content));
    }

    private static BlueprintDto blueprint(List<Fact> facts, List<Flaw> flaws) {
        return new BlueprintDto("t", "s", "c", "k", List.of(), "sc", List.of(), facts, null, flaws, List.of(), List.of(), null, List.of(), List.of(), List.of(), List.of());
    }

    private static final String START = "class Ledger {\n    long discount(int usageHours, long fee) {\n        return 0;\n    }\n}\n";
    private static final String SOLUTION = "class Ledger {\n    private static final int LONG_USE_HOURS = 72;\n    long discount(int usageHours, long fee) {\n"
            + "        if (usageHours > LONG_USE_HOURS) {\n            return fee / 5;\n        }\n        return 0;\n    }\n}\n";
    private static final String TEXT = "이용 시간 72시간 이상이면 감면한다. 73시간 이용은 감면, 71시간은 전액 청구.";

    @Test
    @DisplayName("booth: 이름 붙은 상수(static final int NAME = 72)와 비교하면 상수 선언을 71, 73으로 바꾼 변형을 만들고 경계 값에 넣는다")
    void namedConstantMutants() {
        List<Mutant> mutants = BoundaryMutantService.mutants(files(START), files(SOLUTION), TEXT);
        assertThat(mutants).anyMatch(m -> m.after().contains("LONG_USE_HOURS = 73;"));
        assertThat(mutants).anyMatch(m -> m.after().contains("LONG_USE_HOURS = 71;"));
        assertThat(mutants.stream().filter(m -> m.after().contains("LONG_USE_HOURS = 73;")).findFirst().orElseThrow().content()).contains("usageHours > LONG_USE_HOURS");
        assertThat(BoundaryMutantService.thresholds(files(START), files(SOLUTION), TEXT)).contains("72", "73", "71");
    }

    @Test
    @DisplayName("상수 값이 설명과 자료에 없으면 상수 변형을 만들지 않는다")
    void namedConstantNeedsMention() {
        assertThat(BoundaryMutantService.mutants(files(START), files(SOLUTION), "감면 기준은 문서에 없다.")).isEmpty();
    }

    private static CommandListDto items(OrderBy by) {
        return new CommandListDto("Roster", "club.Roster", "", "", "", "", "", List.of(), List.of(
                new Command("ADD", Kind.ACTION, List.of(ArgType.STRING), "add", Output.NONE),
                new Command("ITEMS", Kind.QUERY, List.of(), "items", Output.STRING, new Order(by, ""))));
    }

    private static String format(CommandListDto list, List<OutputCaseDto> cases) {
        return OutputCaseService.ioLines(list, List.of("기존: Roster.add(String name): void", "기존: Roster.items(): String"), cases).stream()
                .filter(s -> s.startsWith("출력 형식")).findFirst().orElseThrow();
    }

    @Test
    @DisplayName("repair: 출력에 이은 줄이 없으면 이은 문자열 문장과 순서 문장을 만들지 않는다")
    void noJoinedSentenceWithoutJoinedLine() {
        var one = List.of(new OutputCaseDto("required_1", "", true, "", "ADD A\nITEMS", "A"));
        CommandListDto list = items(OrderBy.INPUT);
        assertThat(format(list, one)).doesNotContain("이은 문자열").doesNotContain("공개 예시");
        assertThat(OutputCaseService.ioLines(list, List.of("기존: Roster.add(String name): void", "기존: Roster.items(): String"), one)).noneMatch(s -> s.contains("결과 목록은"));
    }

    @Test
    @DisplayName("event: 이은 줄이 있으면 실제 기호(세미콜론, 쉼표)를 요구사항에 직접 쓰고 순서 문장도 만든다")
    void joinedSentenceNamesActualSymbol() {
        var semi = List.of(new OutputCaseDto("required_1", "", true, "", "ADD A\nADD B\nITEMS", "A;B"));
        assertThat(OutputCaseService.joinSeparators(items(OrderBy.INPUT), semi)).containsEntry("ITEMS", ';');
        assertThat(format(items(OrderBy.INPUT), semi)).contains("`ITEMS` 는 항목을 이은 문자열 한 줄을 그대로 출력하며, 항목은 세미콜론(;)으로 잇습니다.");
        assertThat(OutputCaseService.ioLines(items(OrderBy.INPUT), List.of("기존: Roster.add(String name): void", "기존: Roster.items(): String"), semi))
                .anyMatch(s -> s.startsWith("`ITEMS` 결과 목록은 입력된 순서대로"));
        var comma = List.of(new OutputCaseDto("required_1", "", true, "", "ADD A\nADD B\nITEMS", "A,B"));
        assertThat(format(items(OrderBy.INPUT), comma)).contains("쉼표(,)로 잇습니다.");
    }

    @Test
    @DisplayName("rental: 계획과 실제가 이은 기호만 다르면 계획 줄을 실제 줄로 바꾸고, 다른 값이 섞이면 바꾸지 않는다")
    void separatorFixes() {
        var actual = List.of(new OutputCaseDto("required_5", "", true, "", "x", "조명=12000,스피커=8000"));
        Map<String, String> fixes = OutputCaseService.separatorFixes(Map.of("required_5", "조명=12000;스피커=8000"), actual);
        assertThat(fixes).containsEntry("조명=12000;스피커=8000", "조명=12000,스피커=8000");
        assertThat(OutputCaseService.applyFixes("로그: '조명=12000;스피커=8000' 을 확인했다", fixes)).isEqualTo("로그: '조명=12000,스피커=8000' 을 확인했다");
        assertThat(OutputCaseService.separatorFixes(Map.of("required_5", "조명=12000;스피커=9000"), actual)).isEmpty();

        DevWritingDto writing = new DevWritingDto(List.of("설명"), List.of("요구"), "", "", List.of(
                new DevWritingDto.Artifact("logs/a.log", "조명=12000;스피커=8000"), new DevWritingDto.Artifact("data/a.csv", "조명=12000;스피커=8000")));
        DevWritingDto fixed = writing.mapText(t -> OutputCaseService.applyFixes(t, fixes));
        assertThat(fixed.artifactList().get(0).content()).isEqualTo("조명=12000,스피커=8000");
        assertThat(fixed.artifactList().get(1).content()).isEqualTo("조명=12000;스피커=8000");
        BlueprintDto bp = blueprint(List.of(new Fact("조명=12000;스피커=8000", "logs/a.log")), List.of());
        assertThat(bp.mapText(t -> OutputCaseService.applyFixes(t, fixes)).facts().getFirst().text()).isEqualTo("조명=12000,스피커=8000");
    }

    @Test
    @DisplayName("repair 1차: 임계 시각이 입력에 있는데 사례 근거에 없으면 그 사례만 걸린다")
    void basisCoversBoundaryTimes() {
        String input = "ADD 1 2027-03-24T11:00\nADD 2 2027-03-24T17:19\nADD 3 2027-03-24T17:20\nCOUNT";
        Set<String> thresholds = Set.of("17:20", "17:19");
        var thin = List.of(new OutputCaseDto("required_4", "", true, "9시와 17시 19분 두 건, 당일 2건", input, "2"));
        assertThat(OutputCaseService.basisBoundaryProblems(thin, thresholds)).containsKey("required_4");
        assertThat(OutputCaseService.basisBoundaryProblems(thin, thresholds).get("required_4")).contains("17:20");
        var full = List.of(new OutputCaseDto("required_4", "", true, "9시, 17시 19분, 17시 20분 세 건 중 당일 2건", input, "2"));
        assertThat(OutputCaseService.basisBoundaryProblems(full, thresholds)).isEmpty();
        var colon = List.of(new OutputCaseDto("required_4", "", true, "17:19 와 17:20 접수", input, "2"));
        assertThat(OutputCaseService.basisBoundaryProblems(colon, thresholds)).isEmpty();
        var sample = List.of(new OutputCaseDto("sample_1", "", false, "", input, "2"));
        assertThat(OutputCaseService.basisBoundaryProblems(sample, thresholds)).isEmpty();
        assertThat(OutputCaseService.basisBoundaryProblems(thin, Set.of())).isEmpty();
    }

    @Test
    @DisplayName("cleaning: answer.md 의 제목에 계획이 든 절은 지우고 다른 절은 둔다")
    void answerWithoutPlanSections() {
        String md = "# 결함\n십원 단위로 절사한다.\n\n## 사례 계획의 불일치\n계획 출력은 8000 / 10000 이다.\n\n## 판단 지점\n둘 다 인정한다.";
        String cleaned = OutputCaseService.withoutPlanSections(md);
        assertThat(cleaned).contains("# 결함").contains("십원 단위로 절사한다.").contains("## 판단 지점").contains("둘 다 인정한다.")
                .doesNotContain("사례 계획").doesNotContain("8000 / 10000");
        assertThat(OutputCaseService.withoutPlanSections("# 결함\n내용")).isEqualTo("# 결함\n내용");
    }

    @Test
    @DisplayName("booth, repair: 정각이 없는 임계값 결함(72시간 이상, 17시 20분부터)과 R1, R2 태그도 임계값으로 보고, 반올림 결함은 보지 않는다")
    void widerThresholdDetection() {
        Flaw since = new Flaw("17시 20분부터 다음 날이 처리일인데 시작 코드는 접수 날짜 그대로", "Resolver", "17:20 접수는 다음 날", "required_1", "17시 20분 초과부터", "required_2");
        assertThat(OutputCaseService.thresholdFactProblems(blueprint(List.of(new Fact("17시 20분 접수는 다음 날", "data/a.csv")), List.of(since)))).hasSize(1);

        Flaw rounding = new Flaw("십원 미만 버림인데 시작 코드는 원 단위 반올림", "Policy", "12,345 x 1000/1000", "required_1", "원 단위 반올림", "required_2");
        assertThat(OutputCaseService.thresholdFactProblems(blueprint(List.of(), List.of(rounding)))).isEmpty();

        Flaw plain = new Flaw("협력업체 견적에도 세금을 더함", "QuotePricing", "단가 11,000 x 3 = 33,000", "required_1", "전부 세금", "required_2");
        BlueprintDto bp = blueprint(List.of(new Fact("33,000 지급", "logs/a.log")), List.of(plain));
        assertThat(OutputCaseService.thresholdFactProblems(bp)).isEmpty();
        assertThat(OutputCaseService.thresholdFactProblems(bp, "[R1 경계 포함 여부] 72시간 감면")).hasSize(1);
        assertThat(OutputCaseService.thresholdFactProblems(bp, "[R2 업무 기준 마감] 17시 이후")).hasSize(1);
        assertThat(OutputCaseService.thresholdFactProblems(bp, "[R3 회사 반올림] 십원 절사")).isEmpty();

        Flaw booth = new Flaw("이용 시간 72시간 이상 감면인데 정확히 72시간은 감면 안 함", "LongUsePolicy", "정유진 72시간 감면 0원", "required_1", "72시간 이상", "required_2");
        List<Fact> both = List.of(new Fact("72시간 정각 이용은 감면 0원", "issues/a.md"), new Fact("96시간 이용은 감면", "data/a.csv"), new Fact("71시간 직전 이용은 전액 청구", "issues/a.md"));
        assertThat(OutputCaseService.thresholdFactProblems(blueprint(both, List.of(booth)))).isEmpty();
    }

    @Test
    @DisplayName("lecture 등: 설명과 자료의 가운데점(·)을 쉼표로 바꾼다")
    void middleDotRemoved() {
        assertThat(OutputCaseService.withoutMiddleDot("예약번호·좌석 수·상태")).isEqualTo("예약번호, 좌석 수, 상태");
        assertThat(OutputCaseService.withoutMiddleDot("A · B")).isEqualTo("A, B");
        assertThat(OutputCaseService.withoutMiddleDot("점 없음")).isEqualTo("점 없음");
    }
}
