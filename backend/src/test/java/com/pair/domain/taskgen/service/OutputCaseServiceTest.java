package com.pair.domain.taskgen.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.pair.domain.taskgen.dto.CommandListDto;
import com.pair.domain.taskgen.dto.CommandListDto.ArgType;
import com.pair.domain.taskgen.dto.CommandListDto.Command;
import com.pair.domain.taskgen.dto.CommandListDto.Kind;
import com.pair.domain.taskgen.dto.CommandListDto.Output;
import com.pair.domain.taskgen.dto.DevOutputBlueprintDto;
import com.pair.domain.taskgen.dto.DevOutputBlueprintDto.CasePlan;
import com.pair.domain.taskgen.dto.OutputCaseDto;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 출력 비교형 명령 목록·사례 규칙 검사, 입력 읽기 검사, 사례 파일과 입출력 형식 글, 프롬프트 */
class OutputCaseServiceTest {

    private static final DevOutputBlueprintDto EXAMPLE = OutputTaskFixtures.blueprint();

    @org.junit.jupiter.api.Test
    void plannedListNotationIsNormalizedToOutputRule() {
        assertThat(OutputCaseService.plannedLines("[펌프:2026-06-01] / [2, 5]")).isEqualTo("펌프:2026-06-01\n2,5");
        assertThat(OutputCaseService.normalize(OutputCaseService.plannedLines("[펌프:2026-06-01] / [2, 5]"))).isEqualTo(OutputCaseService.normalize("펌프:2026-06-01\n2,5"));
        assertThat(OutputCaseService.plannedLines("120 / true")).isEqualTo("120\ntrue");
        assertThat(OutputCaseService.plannedLines("[2, 5]")).isNotEqualTo("2,6");
    }

    private static List<String> problems(DevOutputBlueprintDto o) {
        return OutputCaseService.blueprintProblems(o, BlueprintService.normalized(o.toBlueprint(), false), 20);
    }

    private static DevOutputBlueprintDto withApi(List<String> api) {
        DevOutputBlueprintDto o = EXAMPLE;
        return new DevOutputBlueprintDto(o.title(), o.summary(), o.code(), o.category(), o.competencies(), o.scenario(), api, o.facts(), o.flaws(),
                o.judgments(), o.trapKeywords(), o.commandList(), o.cases(), o.neededFiles(), o.fillers());
    }

    private static DevOutputBlueprintDto withCases(List<CasePlan> cases) {
        DevOutputBlueprintDto o = EXAMPLE;
        return new DevOutputBlueprintDto(o.title(), o.summary(), o.code(), o.category(), o.competencies(), o.scenario(), o.api(), o.facts(), o.flaws(),
                o.judgments(), o.trapKeywords(), o.commandList(), cases, o.neededFiles(), o.fillers());
    }

    private static List<CasePlan> casesReplacing(String name, CasePlan with) {
        List<CasePlan> out = new ArrayList<>();
        for (var c : EXAMPLE.cases()) if (!c.name().equals(name)) out.add(c);
        if (with != null) out.add(with);
        return out;
    }

    @Test
    @DisplayName("정수 매개변수가 int 면 Main 이 long 을 넘겨 컴파일되지 않으니 걸린다")
    void intParameterRejected() {
        List<String> api = List.of("기존: OrderCheckout.addItem(String name, long price, int quantity): void", "기존: OrderCheckout.points(): long",
                "추가: OrderCheckout.payable(long usedPoints): long");
        assertThat(problems(withApi(api))).anyMatch(p -> p.contains("ADD") && p.contains("int"));
    }

    @Test
    @DisplayName("api 에 다른 클래스 메서드가 있거나 추가 메서드에 명령이 없으면 걸린다")
    void apiMustMatchCommands() {
        List<String> api = new ArrayList<>(EXAMPLE.api());
        api.add("추가: OrderCheckout.refund(long amount): long");
        api.add("기존: RewardPolicy.pointsFor(long total): long");
        List<String> bad = problems(withApi(api));
        assertThat(bad).anyMatch(p -> p.contains("refund") && p.contains("명령"));
        assertThat(bad).anyMatch(p -> p.contains("RewardPolicy.pointsFor"));
    }

    @Test
    @DisplayName("조회 명령의 출력 변환이 반환형과 안 맞으면 걸린다(LIST 인데 Set)")
    void outputMustFitReturnType() {
        CommandListDto l = new CommandListDto("Shop", "shop.Shop", null, null, null, null, null, List.of(),
                List.of(new Command("NAMES", Kind.QUERY, List.of(), "names", Output.LIST, new CommandListDto.Order(CommandListDto.OrderBy.NAME, ""))));
        assertThat(OutputCaseService.commandProblems(l, List.of("기존: Shop.names(): Set<String>"))).anyMatch(p -> p.contains("NAMES"));
        assertThat(OutputCaseService.commandProblems(l, List.of("기존: Shop.names(): List<String>"))).isEmpty();
    }

    @Test
    @DisplayName("사례 개수가 제한 시간 기준과 다르면 걸린다")
    void countsChecked() {
        assertThat(problems(withCases(casesReplacing("optional_2", null)))).anyMatch(p -> p.contains("optional 2개"));
        assertThat(OutputCaseService.counts(40)).containsExactly(2, 6, 3);
        assertThat(OutputCaseService.counts(60)).containsExactly(3, 8, 4);
    }

    @Test
    @DisplayName("결함을 겨누는 sample, 추가 명령을 쓰는 결함 사례, 결함 겨냥 required 없음, 이름 꼴이 틀리면 걸린다")
    void casePlanRules() {
        var flawSample = new CasePlan("sample_2", "ADD 가방 23456 1, POINTS", "230", "", true);
        assertThat(problems(withCases(casesReplacing("sample_2", flawSample)))).anyMatch(p -> p.contains("sample_2") && p.contains("결함"));

        var flawWithAdded = new CasePlan("required_4", "ADD 가방 23456 1, PAYABLE 0", "23456", EXAMPLE.cases().get(4).basis(), true);
        assertThat(problems(withCases(casesReplacing("required_4", flawWithAdded)))).anyMatch(p -> p.contains("required_4") && p.contains("PAYABLE"));

        List<CasePlan> noFlaw = EXAMPLE.cases().stream().map(c -> new CasePlan(c.name(), c.situation(), c.expected(), c.basis(), false)).toList();
        assertThat(problems(withCases(noFlaw))).anyMatch(p -> p.contains("targetsFlaw=true"));

        var badName = new CasePlan("Required-Payable", "ADD 노트 1000 1, PAYABLE 0", "1000", EXAMPLE.cases().get(4).basis(), false);
        assertThat(problems(withCases(casesReplacing("required_4", badName)))).anyMatch(p -> p.contains("Required-Payable"));
    }

    @Test
    @DisplayName("추가 명령을 쓰는 sample 이 없으면 걸린다")
    void addedCommandNeedsSample() {
        var noPayable = new CasePlan("sample_2", "ADD 펜 3000 1, POINTS", "30", "", false);
        List<CasePlan> cases = casesReplacing("sample_1", new CasePlan("sample_1", "ADD 노트 10000 2, POINTS", "200", "", false));
        cases = new ArrayList<>(cases.stream().filter(c -> !c.name().equals("sample_2")).toList());
        cases.add(noPayable);
        assertThat(problems(withCases(cases))).anyMatch(p -> p.contains("PAYABLE") && p.contains("sample"));
    }

    @Test
    @DisplayName("입력 읽기: 모르는 명령, 값 수, 정수 모양, 날짜, 닫히지 않은 따옴표, 조회 없음")
    void inputProblems() {
        CommandListDto l = new CommandListDto("Desk", "desk.Desk", null, null, "desk/date.h", null, null, List.of(),
                List.of(new Command("BOOK", Kind.ACTION, List.of(ArgType.STRING, ArgType.DATE), "book", null),
                        new Command("AT", Kind.ACTION, List.of(ArgType.DATETIME, ArgType.BOOL), "at", null),
                        new Command("COUNT", Kind.QUERY, List.of(), "count", Output.INT)));
        assertThat(OutputCaseService.inputProblems(l, "BOOK \"회의실 A\" 2026-03-01\n# 메모\n\nAT 2026-03-01T09:30 true\nCOUNT")).isEmpty();
        assertThat(OutputCaseService.inputProblems(l, "MOVE 1\nCOUNT")).anyMatch(p -> p.contains("없는 명령"));
        assertThat(OutputCaseService.inputProblems(l, "BOOK a\nCOUNT")).anyMatch(p -> p.contains("값 2개"));
        assertThat(OutputCaseService.inputProblems(l, "BOOK a 2026-02-30\nCOUNT")).anyMatch(p -> p.contains("DATE"));
        assertThat(OutputCaseService.inputProblems(l, "AT 2026-03-01T24:00 true\nCOUNT")).anyMatch(p -> p.contains("DATETIME"));
        assertThat(OutputCaseService.inputProblems(l, "BOOK \"회의실 2026-03-01\nCOUNT")).anyMatch(p -> p.contains("따옴표"));
        assertThat(OutputCaseService.inputProblems(l, "BOOK a 2026-03-01")).anyMatch(p -> p.contains("조회 명령"));
    }

    @Test
    @DisplayName("빈 칸 정리: 모델이 낸 \"\" 는 null, 날짜 인자가 있으면 C++ 날짜 헤더를 패키지 폴더에 둔다, ACTION 출력은 없앤다")
    void normalized() {
        CommandListDto raw = new CommandListDto("Desk", "desk.Desk", "", " ", "", "", "", List.of(),
                List.of(new Command("BOOK", Kind.ACTION, List.of(ArgType.DATE), "book", Output.NONE)));
        CommandListDto n = OutputCaseService.normalized(raw);
        assertThat(n.pythonModule()).isNull();
        assertThat(n.cppHeader()).isNull();
        assertThat(n.cppDateHeader()).isEqualTo("desk/date.h");
        assertThat(n.commands().getFirst().output()).isNull();
    }

    @Test
    @DisplayName("사례 파일: 공개 사례와 빈 my_1.in 은 보이고(읽기 전용은 Main·공개 사례만), 숨은 사례는 따로")
    void caseFiles() {
        List<OutputCaseDto> cases = List.of(new OutputCaseDto("sample_1", "", false, "", "ADD a 1 1\r\nPOINTS  \n\n", "0\n"),
                new OutputCaseDto("required_x_1", "", true, "b", "POINTS", "5"));
        assertThat(OutputCaseService.visibleFiles(cases)).extracting(f -> f.path() + "=" + f.content())
                .containsExactly("cases/sample_1.in=ADD a 1 1\nPOINTS\n", "cases/sample_1.out=0\n", "cases/my_1.in=");
        assertThat(OutputCaseService.hiddenFiles(cases)).extracting(f -> f.path() + "=" + f.content())
                .containsExactly("cases/required_x_1.in=POINTS\n", "cases/required_x_1.out=5\n");
        assertThat(OutputCaseService.readOnly("src/Main.java")).isTrue();
        assertThat(OutputCaseService.readOnly("cases/sample_1.out")).isTrue();
        assertThat(OutputCaseService.readOnly("cases/my_1.in")).isFalse();
        assertThat(OutputCaseService.readOnly("src/order/OrderCheckout.java")).isFalse();
    }

    @Test
    @DisplayName("프롬프트: 출력 비교형 단계 프롬프트에 테스트형 말이 없고 사례 개수·명령 규칙이 들어 있다")
    void promptsHaveNoTestWords() {
        String bp = TaskPromptService.devOutputBlueprint(40, TaskPromptService.outputDepth(40, true), true);
        assertThat(bp).contains("[Cases]\nsample: 2, required: 6, optional: 3", "commandList", "targetsFlaw", "INT=long")
                .doesNotContain("JUnit", "public test test/", "hidden tests)", "XTest.java");
        assertThat(TaskPromptService.outputDepth(20, false)).doesNotContain("hidden tests", "E6");
        for (String p : List.of(OutputPromptService.writing(), TaskPromptService.outputCode("작게", false, 40, 1000), OutputPromptService.answer(40), OutputPromptService.CASES,
                TaskPromptService.outputCode("작게", true, 40, 1000))) {
            assertThat(p).doesNotContainIgnoringCase("junit").doesNotContainIgnoringCase("hidden test").doesNotContain("assert", "@Test", "test/");
        }
        assertThat(OutputPromptService.writing()).contains(OutputPromptService.WRITING_TO, OutputPromptService.WRITING_TABLE_TO);
    }

    @Test
    @DisplayName("캐시: 시작 코드 프롬프트는 과제별 값(규모, src 글자 수)이 끝 [Task parameters] 에만 있어 과제가 달라도 앞부분이 같다")
    void codePromptKeepsTaskValuesAtTheEnd() {
        for (boolean e6 : List.of(false, true)) {
            String a = TaskPromptService.outputCode(TaskPromptService.outputDepth(20, e6), e6, 20, 800);
            String b = TaskPromptService.outputCode(TaskPromptService.outputDepth(60, e6), e6, 60, 3000);
            int cut = a.indexOf("\n[Task parameters]");
            assertThat(cut).isPositive();
            assertThat(b).startsWith(a.substring(0, cut + "\n[Task parameters]".length()));
            assertThat(a.substring(cut)).contains("Size: ");
        }
        assertThat(TaskPromptService.outputCode("x", true, 40, 1000)).contains("src characters: ");
    }

    @Test
    @DisplayName("1차 품질 규칙이 출력 비교형에도: 판단 요청 문구 다양화, 설명 말투 ~다, 마감 사이 값 금지(사례), 같은 값 반복 방어 코드 금지")
    void firstQualityRulesCarryOver() {
        String writing = OutputPromptService.writing();
        assertThat(writing).contains("정하고 선택한 이유를 설명하세요", "One ending style in the description");
        assertThat(TaskPromptService.devOutputBlueprint(40, TaskPromptService.outputDepth(40, false), false))
                .contains("Cutoff rules", "A case input must be at or before the latest recorded value");
        for (boolean e6 : List.of(false, true)) {
            assertThat(TaskPromptService.outputCode("x", e6, 40, 1000)).contains("Never guard the same value again and again", "Long.MAX_VALUE");
        }
    }
}
