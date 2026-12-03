package com.pair.domain.taskgen.dto;

import java.util.List;
import java.util.Objects;

/**
 * 출력 비교형 DEV 설계도 단계가 모델에게 받는 모양. 테스트형 설계도(DevBlueprintDto)에서 예(examples) 칸을 빼고
 * 명령 목록(commandList)과 사례 계획(cases: sample, required, optional)을 더했다. 공개 예시는 sample 사례가 맡는다.
 * toBlueprint() 는 숨은 사례(required, optional)만 공통 설계도의 cases 로 옮긴다(sample 은 화면에 그대로 보이므로 근거 문장이 필요 없다)
 */
public record DevOutputBlueprintDto(
        String title,
        String summary,
        String code,
        String category,
        List<String> competencies,
        String scenario,
        List<String> api,
        List<BlueprintDto.Fact> facts,
        List<BlueprintDto.Flaw> flaws,
        List<BlueprintDto.Judgment> judgments,
        List<String> trapKeywords,
        CommandListDto commandList,
        List<CasePlan> cases,
        List<String> neededFiles,
        List<BlueprintDto.Filler> fillers,
        List<Artifact> artifacts) {

    /**
     * 업무 자료 하나(현업 저장소에 있을 법한 파일). path 는 형태별 경로(issues/ISSUE-142.md, logs/2026-06-orders.log, data/settlement-2026-06.csv,
     * docs/support-policy.md, docs/meeting-0612.md, CHANGELOG.md), kind 는 ISSUE·LOG·DATA_CSV·POLICY_DOC·MEETING·CHANGELOG,
     * role 은 EVIDENCE(결함 근거가 들어 있음), CONFUSING(같은 영역이지만 근거 없음), BACKGROUND(그냥 배경)
     */
    public record Artifact(String path, String kind, String role) {}

    /** 업무 자료 없이 만든다(옛 코드·테스트용) */
    public DevOutputBlueprintDto(String title, String summary, String code, String category, List<String> competencies, String scenario, List<String> api,
            List<BlueprintDto.Fact> facts, List<BlueprintDto.Flaw> flaws, List<BlueprintDto.Judgment> judgments, List<String> trapKeywords,
            CommandListDto commandList, List<CasePlan> cases, List<String> neededFiles, List<BlueprintDto.Filler> fillers) {
        this(title, summary, code, category, competencies, scenario, api, facts, flaws, judgments, trapKeywords, commandList, cases, neededFiles, fillers, List.of());
    }

    /**
     * 사례 계획 하나. name = sample_N / required_규칙_N / optional_경계_N(받은 뒤 코드가 sample_N, required_N, optional_N 으로 번호만 다시 붙인다), situation = 어떤 입력으로 무엇을 보는지(명령과 핵심 값),
     * expected = 기대하는 출력(계획. 실제 .out 은 정답 실행으로 만든다), basis = 기대 결과를 정하는 사실 문장(sample 은 빈 값),
     * targetsFlaw = 결함을 겨누는가(시작 코드에서 출력이 달라야 함)
     */
    public record CasePlan(String name, String situation, String expected, String basis, boolean targetsFlaw) {}

    public BlueprintDto toBlueprint() {
        List<BlueprintDto.Case> hidden = plans().stream().filter(c -> c.name() == null || !c.name().startsWith(OutputCaseDto.SAMPLE))
                .map(c -> new BlueprintDto.Case(c.name(), c.situation(), c.expected(), c.basis())).toList();
        return new BlueprintDto(title, summary, code, category, competencies, scenario, api, facts, List.of(), flaws, judgments, trapKeywords, null,
                List.of(), List.of(), nz(artifacts).stream().map(a -> new BlueprintDto.Doc(a.path(), a.role())).toList(), List.of(), hidden, neededFiles, fillers, List.of(), "");
    }

    /** null 원소를 뺀 업무 자료 목록 */
    public List<Artifact> artifactList() {
        return nz(artifacts);
    }

    private static List<Artifact> nz(List<Artifact> l) {
        return l == null ? List.of() : l.stream().filter(a -> a != null && a.path() != null).toList();
    }

    /** null 원소를 뺀 사례 계획 */
    public List<CasePlan> plans() {
        return cases == null ? List.of() : cases.stream().filter(Objects::nonNull).toList();
    }
}
