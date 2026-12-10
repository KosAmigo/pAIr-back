package com.pair.domain.taskgen.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.pair.domain.taskgen.dto.BlueprintDto;
import com.pair.domain.taskgen.dto.CommandListDto;
import com.pair.domain.taskgen.dto.DevOutputBlueprintDto;
import com.pair.domain.taskgen.dto.DevOutputBlueprintDto.CasePlan;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** 출력 비교형 설계도의 기계적 수정(사례 이름 번호, 핵심어, 명령 이름, javaImport, 넘치는 optional) */
class OutputBlueprintFixServiceTest {

    private static final DevOutputBlueprintDto RAW = OutputTaskFixtures.rawBlueprint();

    @Test
    void 모델이_지은_사례_이름을_종류별_번호로_바꾸고_결함의_참조도_따라_바꾼다() {
        List<String> notes = new ArrayList<>();
        var f = OutputBlueprintFixService.fix(RAW, 20, Map.of(), notes);

        assertThat(f.blueprint().plans()).extracting(CasePlan::name)
                .containsExactly("sample_1", "sample_2", "required_1", "required_2", "required_3", "required_4", "optional_1", "optional_2");
        BlueprintDto.Flaw flaw = f.blueprint().flaws().getFirst();
        assertThat(flaw.caughtBy()).isEqualTo("required_1");
        assertThat(flaw.separatedBy()).isEqualTo("required_2");
        assertThat(f.planNames()).containsEntry("required_1", "required_settlement_1").containsEntry("optional_2", "optional_full_points_1");
        assertThat(notes).anyMatch(n -> n.contains("사례 이름 6개"));
        // 뜻(무엇을 보는지, 결함 겨냥)은 그대로
        assertThat(f.blueprint().plans().get(2).situation()).isEqualTo(RAW.plans().get(2).situation());
        assertThat(f.blueprint().plans().get(2).targetsFlaw()).isEqualTo(RAW.plans().get(2).targetsFlaw());
        // 고친 결과는 설계도 검사의 이름 규칙을 지킨다
        assertThat(OutputCaseService.blueprintProblems(f.blueprint(), f.blueprint().toBlueprint(), 20)).noneMatch(p -> p.contains("사례 이름"));
    }

    @Test
    void 다시_고쳐도_같고_모델이_지은_이름을_기억한다() {
        var once = OutputBlueprintFixService.fix(RAW, 20, Map.of(), new ArrayList<>());
        List<String> notes = new ArrayList<>();
        var twice = OutputBlueprintFixService.fix(once.blueprint(), 20, once.planNames(), notes);
        assertThat(twice.blueprint()).isEqualTo(once.blueprint());
        assertThat(twice.planNames()).isEqualTo(once.planNames());
        assertThat(notes).isEmpty();
    }

    @Test
    void 핵심어_겹침과_넘침_명령_이름_소문자_javaImport_클래스를_고친다() {
        CommandListDto l = RAW.commandList();
        var cmd = l.commands().getFirst();
        String lower = cmd.name().toLowerCase();
        List<CommandListDto.Command> cmds = new ArrayList<>(l.commands());
        cmds.set(0, new CommandListDto.Command(lower, cmd.kind(), cmd.args(), cmd.method(), cmd.output()));
        String pkg = l.javaImport().substring(0, l.javaImport().indexOf('.'));
        CommandListDto bad = new CommandListDto(l.className(), pkg + ".Wrong", l.pythonModule(), l.cppHeader(), l.cppDateHeader(), l.cppDateType(),
                l.cppDateTimeType(), l.constructorArgs(), cmds);
        List<CasePlan> plans = RAW.plans().stream().map(p -> new CasePlan(p.name(), p.situation().replace(cmd.name(), lower), p.expected(), p.basis(), p.targetsFlaw())).toList();
        var raw = new DevOutputBlueprintDto(RAW.title(), RAW.summary(), RAW.code(), RAW.category(), RAW.competencies(), RAW.scenario(), RAW.api(), RAW.facts(),
                RAW.flaws(), RAW.judgments(), List.of("a", "a", " ", "b", "c", "d", "e", "f"), bad, plans, RAW.neededFiles(), RAW.fillers());

        var out = OutputBlueprintFixService.fix(raw, 20, Map.of(), new ArrayList<>()).blueprint();
        assertThat(out.trapKeywords()).containsExactly("a", "b", "c", "d", "e");
        assertThat(out.commandList().commands().getFirst().name()).isEqualTo(cmd.name());
        assertThat(out.commandList().javaImport()).isEqualTo(pkg + "." + l.className());
        assertThat(out.plans()).extracting(CasePlan::situation).containsExactlyElementsOf(RAW.plans().stream().map(CasePlan::situation).toList());
    }

    @Test
    void optional_이_넘치면_결함이_가리키지_않는_뒤쪽만_뺀다() {
        List<CasePlan> plans = new ArrayList<>(RAW.plans());
        plans.add(new CasePlan("optional_extra_1", "POINTS", "0", "", false));
        var raw = new DevOutputBlueprintDto(RAW.title(), RAW.summary(), RAW.code(), RAW.category(), RAW.competencies(), RAW.scenario(), RAW.api(), RAW.facts(),
                RAW.flaws(), RAW.judgments(), RAW.trapKeywords(), RAW.commandList(), plans, RAW.neededFiles(), RAW.fillers());
        List<String> notes = new ArrayList<>();
        var out = OutputBlueprintFixService.fix(raw, 20, Map.of(), notes).blueprint();
        assertThat(out.plans()).hasSize(RAW.plans().size());
        assertThat(notes).anyMatch(n -> n.contains("optional_extra_1"));
    }

    @Test
    void 차례_이름_ID_를_바꿀_때_숫자_바로_뒤의_낱말은_건드리지_않는다_20차_meal() {
        var facts = new ArrayList<>(RAW.facts());
        facts.add(new BlueprintDto.Fact("공급처가 3건, 공급처나 5건을 냈고 할인율 입력 예시는 10공급처가 아니라 정수이다.", "docs/memo.md"));
        var raw = new DevOutputBlueprintDto(RAW.title(), RAW.summary(), RAW.code(), RAW.category(), RAW.competencies(), RAW.scenario(), RAW.api(), facts,
                RAW.flaws(), RAW.judgments(), RAW.trapKeywords(), RAW.commandList(), RAW.plans(), RAW.neededFiles(), RAW.fillers());
        List<String> notes = new ArrayList<>();
        var out = OutputBlueprintFixService.renamedSequencedIds(raw, notes);
        String text = out.facts().getLast().text();
        assertThat(text).contains("R-1001 3건").contains("10공급처가").doesNotContain("10R-");
        assertThat(notes).anyMatch(n -> n.contains("번호 꼴 ID"));
    }

    @Test
    void 종류를_알_수_없는_이름은_그대로_두어_검사가_잡게_한다() {
        List<CasePlan> plans = new ArrayList<>(RAW.plans());
        plans.set(0, new CasePlan("example_1", plans.getFirst().situation(), plans.getFirst().expected(), "", false));
        var raw = new DevOutputBlueprintDto(RAW.title(), RAW.summary(), RAW.code(), RAW.category(), RAW.competencies(), RAW.scenario(), RAW.api(), RAW.facts(),
                RAW.flaws(), RAW.judgments(), RAW.trapKeywords(), RAW.commandList(), plans, RAW.neededFiles(), RAW.fillers());
        var out = OutputBlueprintFixService.fix(raw, 20, Map.of(), new ArrayList<>()).blueprint();
        assertThat(out.plans().getFirst().name()).isEqualTo("example_1");
        assertThat(out.plans().get(1).name()).isEqualTo("sample_1");
    }
}
