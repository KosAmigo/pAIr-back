package com.pair.domain.taskgen.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pair.domain.taskgen.dto.BizBlueprintDto;
import com.pair.domain.taskgen.dto.BlueprintDto;
import com.pair.domain.taskgen.dto.SoloBizAnswerDto;
import com.pair.domain.taskgen.dto.SoloBizItemDto;
import com.pair.domain.taskgen.dto.TaskGenRequest;
import com.pair.global.config.TaskGenProperties;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class BizTrapPresolveServiceTest {

    private static final ObjectMapper JSON = new ObjectMapper().configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    private static BlueprintDto example() throws Exception {
        return BlueprintService.normalized(JSON.readValue(TaskPromptService.BIZ_EXAMPLE, BizBlueprintDto.class).toBlueprint(), true);
    }

    @Test
    @DisplayName("입력은 사실, CSV, 문항(보기 번호)을 주고 정답과 결함 정보는 주지 않는다")
    void inputHasFactsTablesAndQuestionsOnly() throws Exception {
        BlueprintDto bp = example();
        String in = BizTrapPresolveService.input(bp);
        bp.facts().forEach(f -> assertThat(in).contains(f.text()));
        assertThat(in).contains("[CSV 자료/캠페인 실적.csv]").contains("Q1.").contains("1) ");
        assertThat(in).doesNotContain(bp.flaws().getFirst().what());
        assertThat(BizTrapPresolveService.trapCases(bp)).isNotEmpty();
    }

    @Test
    @DisplayName("함정 문항의 정답 보기를 고르면 맞힘, 다른 보기를 고르면 틀림(함정이 통함)으로 기록한다")
    void noteSeparatesRightAndWrong() throws Exception {
        BlueprintDto bp = example();
        List<Integer> traps = BizTrapPresolveService.trapCases(bp);
        var q = bp.cases().stream().filter(c -> c.name().equals("Q" + traps.getFirst())).findFirst().orElseThrow();
        boolean choice = !q.choices().isEmpty();
        String correct = choice ? String.valueOf(q.choices().indexOf(q.expected()) + 1) : q.expected();
        String wrong = choice ? (correct.equals("1") ? "2" : "1") : "7";

        String right = BizTrapPresolveService.note(bp, traps, new SoloBizAnswerDto(List.of(new SoloBizItemDto(traps.getFirst(), correct))));
        String fooled = BizTrapPresolveService.note(bp, traps, new SoloBizAnswerDto(List.of(new SoloBizItemDto(traps.getFirst(), wrong))));
        assertThat(right).startsWith("[shadow]").contains("맞힘 [Q" + traps.getFirst() + "]").doesNotContain("함정이 통함");
        assertThat(fooled).contains("맞힘 []").contains("함정이 통함");
        assertThat(BizTrapPresolveService.note(bp, traps, new SoloBizAnswerDto(List.of()))).contains("맞추지 못함");
    }

    @Test
    @DisplayName("켜면 설계도 직후 한 번 풀어 report 기록에 남기고, 꺼 두면(기본) 부르지 않는다")
    void pipelineRecordsOnlyWhenOn() throws Exception {
        TaskGenRequest form = new TaskGenRequest("BIZ", "캠페인 검토", "지표 정의 차이", "SELF", 20);
        var on = new TaskGenProperties(null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, true);
        var off = new TaskGenProperties(null, null, null, null, null);
        for (boolean enabled : new boolean[] {true, false}) {
            var ai = new TaskPipelineServiceTest.StageAi().add(BlueprintDto.class, TaskPipelineServiceTest.bizBlueprint())
                    .add(com.pair.domain.taskgen.dto.BizWritingDto.class, TaskPipelineServiceTest.bizWriting(""))
                    .add(com.pair.domain.taskgen.dto.BizQuestionsDto.class, TaskPipelineServiceTest.bizQuestions()).add(com.pair.domain.taskgen.dto.BizAnswerDto.class, TaskPipelineServiceTest.bizAnswer())
                    .add(SoloBizAnswerDto.class, new SoloBizAnswerDto(List.of()));
            var run = new BizPipelineService(ai, enabled ? on : off).start(form);
            run.create(s -> {});
            assertThat(ai.order.contains(SoloBizAnswerDto.class)).isEqualTo(enabled);
            assertThat(run.blueprintFixes().stream().anyMatch(n -> n.startsWith("[shadow] 함정 사전 풀이"))).isEqualTo(enabled);
        }
    }
}
