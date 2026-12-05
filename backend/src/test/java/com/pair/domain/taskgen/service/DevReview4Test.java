package com.pair.domain.taskgen.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.pair.domain.taskgen.dto.BlueprintDto;
import com.pair.domain.taskgen.dto.CommandListDto;
import com.pair.domain.taskgen.dto.CommandListDto.ArgType;
import com.pair.domain.taskgen.dto.CommandListDto.Command;
import com.pair.domain.taskgen.dto.CommandListDto.Kind;
import com.pair.domain.taskgen.dto.CommandListDto.Output;
import com.pair.domain.taskgen.dto.DevDraftDto.FileDraft;
import com.pair.domain.taskgen.dto.GenCheckResultDto;
import com.pair.domain.taskgen.dto.OutputCaseDto;
import java.util.List;
import java.util.Random;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 개발(출력 비교형) 4차 검토 고치기: 크기 균형 실패, C++ 이름과 날짜 include, 시연·경계 값, ID, 정답 범위, 업무 자료 이름 */
class DevReview4Test {

    private static OutputCaseDto hidden(String name, boolean flaw, String input) {
        return new OutputCaseDto(name, "", flaw, "", input, null);
    }

    @Test
    @DisplayName("필요한 파일이 크기로 가려지면 실패이고 관련 적은 자료 단계를 다시 돈다")
    void sizeBalanceFailsAndReroutes() {
        List<Integer> needed = List.of(992, 1025);
        assertThat(FillerService.neededHiddenBySize(needed, List.of(2154, 7357))).isTrue();
        String why = FillerService.sizeProblem(needed, List.of(2154, 7357));
        assertThat(why).contains("1025", "2154", "980자 안팎", "최대 1176자");
        GenCheckResultDto failed = new GenCheckResultDto(FillerService.SIZE_CHECK, false, why);
        assertThat(failed.needsRegeneration()).isTrue();
        assertThat(DevOutputRunService.owners(failed, List.of())).containsExactly(TaskPipelineService.Stage.FILLER);
    }

    @Test
    @DisplayName("C++ 파일 이름은 모두 snake_case 이고 include 가 따라가며 코드가 정한 경로는 그대로")
    void cppNamesAreOneRule() {
        CommandListDto list = new CommandListDto("OrderCheckout", "order.OrderCheckout", null, "order/order_checkout.h", "order/date.h", null, null, List.of(), List.of());
        List<FileDraft> files = List.of(
                new FileDraft("src/order/order_checkout.h", "#pragma once\nclass OrderCheckout {};\n"),
                new FileDraft("src/order/order_checkout.cpp", "#include \"order/order_checkout.h\"\n#include \"order/ReceiptMailComposer.h\"\n"),
                new FileDraft("src/order/ReceiptMailComposer.h", "#pragma once\nstruct Receipt { Date when; };\n"),
                new FileDraft("src/order/ReceiptMailComposer.cpp", "#include \"order/ReceiptMailComposer.h\"\n"),
                new FileDraft("src/order/date.h", "#pragma once\nstruct Date { int y; int m; int d; };\n"));
        List<List<FileDraft>> out = CppNameService.fixed(files, List.of(new FileDraft("src/order/ReceiptMailComposer.cpp", "#include \"order/ReceiptMailComposer.h\"\n")), list);
        List<String> paths = out.get(0).stream().map(FileDraft::path).toList();
        assertThat(paths).containsExactly("src/order/order_checkout.h", "src/order/order_checkout.cpp", "src/order/receipt_mail_composer.h", "src/order/receipt_mail_composer.cpp", "src/order/date.h");
        assertThat(out.get(0).get(1).content()).contains("#include \"order/receipt_mail_composer.h\"");
        assertThat(out.get(1).getFirst().path()).isEqualTo("src/order/receipt_mail_composer.cpp");
        assertThat(out.get(1).getFirst().content()).contains("order/receipt_mail_composer.h").doesNotContain("ReceiptMailComposer");
    }

    @Test
    @DisplayName("Date 를 쓰는 헤더에 날짜 헤더 include 를 코드가 넣는다(이미 있으면 그대로)")
    void dateIncludeIsAdded() {
        CommandListDto list = new CommandListDto("BusinessCalendar", "repair.BusinessCalendar", null, null, "repair/date.h", null, null, List.of(), List.of());
        String header = "#pragma once\n#include <vector>\n\nclass BusinessCalendar { Date next(Date d); };\n";
        String fixed = CppNameService.withDateInclude("src/repair/business_calendar.h", header, Set.of("src/repair/business_calendar.h"), list);
        assertThat(fixed).contains("#include \"repair/date.h\"");
        assertThat(fixed.indexOf("#pragma once")).isLessThan(fixed.indexOf("repair/date.h"));
        assertThat(CppNameService.withDateInclude("src/repair/business_calendar.h", fixed, Set.of(), list)).isEqualTo(fixed);
        assertThat(CppNameService.withDateInclude("src/repair/other.h", "#pragma once\nclass Other {};\n", Set.of(), list)).doesNotContain("date.h");
        // 짝 헤더가 있는 .cpp 는 헤더가 가져온다
        String cpp = "#include \"repair/business_calendar.h\"\nDate x;\n";
        assertThat(CppNameService.withDateInclude("src/repair/business_calendar.cpp", cpp, Set.of("src/repair/business_calendar.h"), list)).isEqualTo(cpp);
    }

    @Test
    @DisplayName("설명 시연은 1개까지이고 결함 사례의 시각·날짜는 설명에 없어야 한다")
    void demosAndBoundaryValues() {
        List<BlueprintDto.Fact> facts = List.of(new BlueprintDto.Fact("고객센터는 25,000원으로 20,000원어치를 주문하려던 고객에게 결제액 0원으로 안내했다.", "description"));
        List<String> twoDemos = List.of("고객센터는 25,000원으로 20,000원어치를 주문하려던 고객에게 결제액 0원으로 안내했다.",
                "8,000원과 30,000원을 담으면 합계가 38,000원이다. 6,000원과 9,000원을 담으면 합계가 15,000원이다.");
        assertThat(OutputQualityService.demos(List.of(), twoDemos, facts).needsRegeneration()).isTrue();
        List<String> oneDemo = List.of("고객센터는 25,000원으로 20,000원어치를 주문하려던 고객에게 결제액 0원으로 안내했다.", "8,000원과 30,000원을 담으면 합계가 38,000원이다.");
        assertThat(OutputQualityService.demos(List.of(), oneDemo, facts).ok()).isTrue();
        // 결함 사례 입력의 시각이 설명에 있으면 경계 값이 새는 것
        List<OutputCaseDto> cases = List.of(hidden("optional_1", true, "REGISTER R-1 2026-06-04T17:59"));
        GenCheckResultDto leak = OutputQualityService.demos(cases, List.of("접수 상세 시안은 2026-06-04T17:59 접수 건을 담았다."), facts);
        assertThat(leak.needsRegeneration()).isTrue();
        assertThat(DevOutputRunService.owners(leak, List.of())).contains(TaskPipelineService.Stage.WRITING);
        assertThat(OutputQualityService.demos(cases, List.of("접수 상세 시안을 담았다."), facts).ok()).isTrue();
    }

    @Test
    @DisplayName("겹침 검사: 문장의 값(세 개 이상)을 같은 순서로 되풀이하면 이름만 바뀐 같은 시연으로 본다")
    void sameSequenceOverlap() {
        String log = "라온의 오전 접수 취소분과 이후의 접수 100건과 200건 그리고 300건이 인원표에 반영됐다.";
        assertThat(OutputQualityService.sameSequence("REGISTER 서진 100\nCANCEL 서진\nREGISTER 민서 200\nREPORT 300", log)).isTrue();
        assertThat(OutputQualityService.sameSequence("REGISTER 서진 300\nREGISTER 민서 200\nREPORT 100", log)).isFalse();
        assertThat(OutputQualityService.sameSequence("REGISTER 서진 100\nREPORT 200", log)).isFalse();
    }

    @Test
    @DisplayName("Q8: 낱말 어미(문의가, 문의하, 신청자, 신청서)는 ID 가 아니고 차례 이름은 여전히 걸린다")
    void idCheckIgnoresWordEndings() {
        assertThat(OutputQualityService.badIdsInText("문의가 들어왔다. 문의하는 고객에게 안내가 나갔고 안내하는 직원이 조회가 가능한 신청자와 신청서를 조회하고 확인한다")).isEmpty();
        assertThat(OutputQualityService.badIdsInText("접수가 접수나 접수다")).isNotEmpty();
        assertThat(OutputQualityService.badIdsInText("회원칠과 회원팔")).contains("회원칠", "회원팔");
    }

    @Test
    @DisplayName("ID 인자(이름이 …Id 로 끝나는 문자열)는 코드가 R-2031 꼴로 채우고, 같은 값은 같은 번호, 이미 번호 꼴이면 그대로")
    void idArgumentsAreFilled() {
        CommandListDto list = new CommandListDto("SupportDesk", "support.SupportDesk", null, null, null, null, null, List.of(),
                List.of(new Command("REGISTER", Kind.ACTION, List.of(ArgType.STRING, ArgType.INT), "register", Output.NONE),
                        new Command("COUNT", Kind.QUERY, List.of(ArgType.STRING), "countFor", Output.INT)));
        List<String> api = List.of("추가: SupportDesk.register(String applicantId, long amount): void", "기존: SupportDesk.countFor(String team): long");
        List<OutputCaseDto> cases = List.of(hidden("required_1", false, "REGISTER 우선하나 100\nREGISTER 우선둘 200\nREGISTER 우선하나 300\nCOUNT 영업"),
                hidden("required_2", false, "REGISTER M-4829 10\nREGISTER 우선하나 5\nCOUNT 영업"));
        List<OutputCaseDto> out = OutputIdService.filled(list, api, cases);
        String[] lines = out.getFirst().input().split("\n");
        assertThat(lines[0]).matches("REGISTER [A-Z]{1,3}-\\d{4} 100");
        assertThat(lines[0].split(" ")[1]).isEqualTo(lines[2].split(" ")[1]).isNotEqualTo(lines[1].split(" ")[1]);
        assertThat(lines[3]).isEqualTo("COUNT 영업");
        String second = out.get(1).input();
        String prefix = lines[0].split(" ")[1].split("-")[0]; // 14차: 번호 꼴이어도 접두어가 다르면 같은 접두어로 맞추고 숫자는 살린다
        assertThat(second).contains("REGISTER " + prefix + "-4829 10").doesNotContain("우선하나");
        assertThat(second.split("\n")[1].split(" ")[1]).isEqualTo(lines[0].split(" ")[1]);
        // ID 인자가 없으면 그대로
        List<OutputCaseDto> same = OutputIdService.filled(list, List.of("기존: SupportDesk.countFor(String team): long"), cases);
        assertThat(same).isEqualTo(cases);
    }

    @Test
    @DisplayName("정답 변경은 문장 수로 센다: 여러 줄 문구를 한 줄로 합쳐도 변경이 부풀지 않는다")
    void statementsIgnoreLineWrapping() {
        String before = "class A {\n  void f() {\n    throw new IllegalArgumentException(\n        \"The birth date for applicant \"\n            + id);\n  }\n}\n";
        String after = "class A {\n  void f() {\n    throw new IllegalArgumentException(\"The birth date for applicant \" + id);\n  }\n}\n";
        assertThat(AnswerScopeService.changedStatements(before, after)).isZero();
        assertThat(AnswerScopeService.changedStatements(before, before.replace("applicant", "member"))).isEqualTo(2);
        assertThat(AnswerScopeService.statements("a; b = \"x;y\"; if (c) { d(); }")).containsExactly("a", "b=\"x;y\"", "if(c)", "d()");
    }

    @Test
    @DisplayName("정답이 결함 메서드와 추가 메서드 밖의 기존 메서드를 고치면 걸린다(새 도우미와 결함 메서드는 허용)")
    void answerStaysInScope() {
        String start = "package a;\nclass Calendar {\n  long effective(long t) {\n    return t + 1;\n  }\n  long label(long t) {\n    String s = \"x\";\n    String m = \"y\";\n    long n = t;\n    n += 1;\n    n += 2;\n    n += 3;\n    n += 4;\n    n += 5;\n    n += 6;\n    n += 7;\n    return n;\n  }\n}\n";
        String ok = start.replace("return t + 1;", "return t + helper(t);").replace("  long label", "  long helper(long t) {\n    return 2;\n  }\n  long label");
        String tidy = start.replace("n += 1;\n    n += 2;\n    n += 3;\n    n += 4;\n    n += 5;\n    n += 6;\n    n += 7;", "n += 28;");
        BlueprintDto bp = new BlueprintDto("t", "s", "c", "기능 구현", List.of(), "상황", List.of("기존: Calendar.effective(long t): long"), List.of(), List.of(),
                List.of(new BlueprintDto.Flaw("w", "Calendar.effective (src/a/Calendar.java)", "e", "required_1")), List.of(), List.of(), null, List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of());
        List<FileDraft> startFiles = List.of(new FileDraft("src/a/Calendar.java", start));
        assertThat(AnswerScopeService.check(bp, startFiles, List.of(new FileDraft("src/a/Calendar.java", ok))).ok()).isTrue();
        GenCheckResultDto bad = AnswerScopeService.check(bp, startFiles, List.of(new FileDraft("src/a/Calendar.java", tidy)));
        assertThat(bad.needsRegeneration()).isTrue();
        assertThat(bad.detail()).contains("Calendar.label");
        assertThat(DevOutputRunService.owners(bad, List.of())).contains(TaskPipelineService.Stage.ANSWER);
    }

    @Test
    @DisplayName("숨은 사례의 근거가 설명에 보이는 문장이면 설계도 문제")
    void hiddenCaseBasisMustBeAWorkRecord() {
        var facts = List.of(new BlueprintDto.Fact("고객센터는 25,000원으로 안내했다.", "description"), new BlueprintDto.Fact("김서연: 12,345원은 120원이다.", "issues/ISSUE-4821.md"));
        var plans = List.of(new com.pair.domain.taskgen.dto.DevOutputBlueprintDto.CasePlan("required_a_1", "ADD 1", "1", "고객센터는 25,000원으로 안내했다.", false),
                new com.pair.domain.taskgen.dto.DevOutputBlueprintDto.CasePlan("required_b_1", "ADD 2", "2", "김서연: 12,345원은 120원이다.", false));
        CommandListDto list = new CommandListDto("Order", "a.Order", null, null, null, null, null, List.of(), List.of());
        var o = new com.pair.domain.taskgen.dto.DevOutputBlueprintDto("t", "s", "c", "기능 구현", List.of(), "상황", List.of(), facts,
                List.of(), List.of(), List.of(), list, plans, List.of(), List.of(), List.of());
        BlueprintDto b = o.toBlueprint();
        List<String> problems = OutputCaseService.blueprintProblems(o, b, 20);
        assertThat(problems).anyMatch(p -> p.contains("required_a_1") && p.contains("설명에 보이는 문장"));
        assertThat(problems).noneMatch(p -> p.contains("required_b_1") && p.contains("설명에 보이는 문장"));
    }

    @Test
    @DisplayName("업무 자료 이름은 코드가 과제마다 정하고 형태의 경로 모양을 지키며, 정한 경로가 없으면 설계도 문제")
    void artifactNamesVaryAndAreRequired() {
        List<String> kinds = List.of(ArtifactService.ISSUE, ArtifactService.LOG, ArtifactService.MEETING, ArtifactService.POLICY_DOC, ArtifactService.DATA_CSV);
        java.util.Set<String> seen = new java.util.HashSet<>();
        List<String> before = ArtifactService.forcedKinds; // 다른 테스트가 형태를 고정해 둘 수 있다
        ArtifactService.forcedKinds = null;
        try {
            for (int seed = 0; seed < 30; seed++) {
                ArtifactService.Names n = ArtifactService.pickNames(kinds, new Random(seed));
                for (String k : kinds) {
                    assertThat(ArtifactService.kindOf(n.paths().get(k))).isEqualTo(k);
                    seen.add(n.paths().get(k));
                }
                assertThat(n.paths().get(ArtifactService.ISSUE)).isNotEqualTo("issues/ISSUE-142.md");
                assertThat(n.monthDay()).matches("\\d{2}-\\d{2}");
            }
            assertThat(seen.size()).isGreaterThan(40);
            assertThat(ArtifactService.pickNames(List.of(ArtifactService.CHANGELOG), new Random(1)).paths().get(ArtifactService.CHANGELOG)).isEqualTo("CHANGELOG.md");
        } finally {
            ArtifactService.forcedKinds = before;
        }
    }

    @Test
    @DisplayName("판단 지점 수용 기준 줄의 맺음말은 과제마다 코드가 정한 말 중 하나이고 모두 허용된다")
    void judgmentTailVaries() {
        java.util.Set<String> tails = new java.util.HashSet<>();
        for (int i = 0; i < 50; i++) tails.add(TicketService.tailFor("task-" + i));
        assertThat(tails.size()).isGreaterThanOrEqualTo(4);
        assertThat(TicketService.JUDGMENT_TAILS).containsAll(tails);
    }
}
