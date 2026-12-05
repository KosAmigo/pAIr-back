package com.pair.domain.taskgen.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.pair.domain.taskgen.dto.BlueprintDto;
import com.pair.domain.taskgen.dto.DevOutputBlueprintDto;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 생성 재시도 줄이기: 차례 이름 ID 를 코드가 번호 꼴로 바꾸고, 설계도 지시문에 M2·M5 규칙이 들어 있다 */
class RetryCutTest {

    private static DevOutputBlueprintDto withFacts(List<BlueprintDto.Fact> facts) {
        DevOutputBlueprintDto r = OutputTaskFixtures.rawBlueprint();
        return new DevOutputBlueprintDto(r.title(), r.summary(), r.code(), r.category(), r.competencies(), r.scenario(), r.api(), facts, r.flaws(), r.judgments(),
                r.trapKeywords(), r.commandList(), r.cases(), r.neededFiles(), r.fillers(), r.artifactList());
    }

    @Test
    void 차례_이름_ID를_번호_꼴로_바꾸고_기록을_남긴다() {
        DevOutputBlueprintDto raw = withFacts(List.of(new BlueprintDto.Fact("주문가 건은 6월 1일에 접수됐다", "docs/a.md"), new BlueprintDto.Fact("주문나 건은 6월 2일에 접수됐다", "docs/a.md")));
        assertThat(OutputQualityService.badIdsInText(StageCallService.json(raw))).contains("주문가", "주문나");
        List<String> notes = new ArrayList<>();

        DevOutputBlueprintDto fixed = OutputBlueprintFixService.renamedSequencedIds(raw, notes);

        String json = StageCallService.json(fixed);
        assertThat(OutputQualityService.badIdsInText(json)).doesNotContain("주문가", "주문나");
        assertThat(fixed.facts().get(0).text()).startsWith("R-").endsWith("건은 6월 1일에 접수됐다").doesNotContain("주문가");
        assertThat(fixed.facts().get(0).text().split(" ")[0]).isNotEqualTo(fixed.facts().get(1).text().split(" ")[0]);
        assertThat(notes).hasSize(1);
        assertThat(notes.getFirst()).contains("차례 이름 ID 2개");
        assertThat(fixed.cases()).isEqualTo(raw.cases());
    }

    @Test
    void 차례_이름이_없으면_그대로_돌려준다() {
        DevOutputBlueprintDto raw = OutputTaskFixtures.rawBlueprint();
        List<String> notes = new ArrayList<>();
        assertThat(OutputBlueprintFixService.renamedSequencedIds(raw, notes)).isSameAs(raw);
        assertThat(notes).isEmpty();
    }

    @Test
    void 설계도_지시문에_근거_계산과_기록_말투_규칙이_있다() {
        assertThat(OutputPromptService.CHECK_DEV_OUTPUT).contains("most plausible wrong rule").contains("value just before it");
        assertThat(TaskPromptService.bizBlueprint(20, TaskPromptService.stageDepth(true, 20, true), true)).contains("worded as a record or observation");
    }
}
