package com.pair.domain.taskgen.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.pair.domain.taskgen.dto.GenCheckResultDto;
import com.pair.domain.taskgen.dto.StageUsageDto;
import com.pair.global.config.TaskGenProperties;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** 같은 실패 반복이면 남은 시도를 쓰지 않고 멈춤(sameFailStop) */
class RegenBudgetServiceTest {

    private static final TaskGenProperties PRICES = new TaskGenProperties(null, null, null, null, null, null, null, null, null, null, null,
            null, null, null, null, null, null, null, null, null);

    private static RegenBudgetService budget(Integer sameFailStop) {
        TaskGenProperties props = new TaskGenProperties(null, null, null, null, null, null, null, null, null, null, null,
                null, null, null, null, null, null, null, null, sameFailStop);
        return new RegenBudgetService(props, 1.0, 1.0, "BATCH");
    }

    private static GenCheckResultDto fail(String name, String detail) {
        return new GenCheckResultDto(name, false, detail);
    }

    @Test
    void 같은_검사가_같은_이유로_두_번_연달아_실패하면_멈춘다() {
        RegenBudgetService b = budget(null); // 기본 2
        assertThat(b.sameFailureAgain(List.of(fail("정답", "required_2 불일치")))).isFalse();
        assertThat(b.sameFailureAgain(List.of(fail("정답", "required_2  불일치 ")))).isTrue();
        assertThat(b.sameFailDetail()).contains("2번 연달아").contains("정답");
        assertThat(b.budgetRecord()).containsKey("sameFailStopped");
    }

    @Test
    void 이유가_다르거나_실패가_줄면_멈추지_않는다() {
        RegenBudgetService b = budget(2);
        assertThat(b.sameFailureAgain(List.of(fail("정답", "required_2 불일치"), fail("오답", "약함")))).isFalse();
        assertThat(b.sameFailureAgain(List.of(fail("정답", "required_3 불일치"), fail("오답", "약함")))).isFalse(); // 이유가 바뀜
        assertThat(b.sameFailureAgain(List.of(fail("오답", "약함")))).isFalse(); // 실패가 줄었다(직전 실패가 다 나오지 않음)
        assertThat(b.sameFailDetail()).isNull();
    }

    @Test
    void 직전_실패가_그대로_있고_새_실패가_더해져도_같은_실패로_본다() {
        RegenBudgetService b = budget(2);
        b.sameFailureAgain(List.of(fail("정답", "required_2 불일치")));
        assertThat(b.sameFailureAgain(List.of(fail("정답", "required_2 불일치"), fail("오답", "약함")))).isTrue();
    }

    @Test
    void 기준을_3으로_올리면_세_번째에_멈추고_0이면_끈다() {
        RegenBudgetService three = budget(3);
        List<GenCheckResultDto> f = List.of(fail("정답", "x"));
        assertThat(three.sameFailureAgain(f)).isFalse();
        assertThat(three.sameFailureAgain(f)).isFalse();
        assertThat(three.sameFailureAgain(f)).isTrue();

        RegenBudgetService off = budget(0);
        for (int i = 0; i < 5; i++) assertThat(off.sameFailureAgain(f)).isFalse();
    }

    private static StageUsageDto usage(String stage, long out) {
        return new StageUsageDto(stage, "claude-sonnet-5-5", "medium", 0, out, 1);
    }

    @Test
    void 필러만_다시_돌_때는_이미_쓴_설계도_비용을_상한에_세지_않는다() {
        // 출력 100만 토큰 $10: 설계도 약 $0.9, 부분 수정 약 $0.05, 필러 약 $0.01. 상한 $1.0
        List<StageUsageDto> usage = List.of(usage("BLUEPRINT", 90_000), usage("BLUEPRINT:PATCH", 5_000), usage("FILLER", 1_000));
        double spent = StageCallService.cost(PRICES, usage);
        List<GenCheckResultDto> failed = List.of(fail("필러 점검", "x"));

        RegenBudgetService fillerOnly = budget(null);
        assertThat(fillerOnly.overCap(1, List.of("FILLER"), usage, 0, 0.0, spent, failed)).isFalse();
        assertThat(fillerOnly.costEstimates().getFirst()).containsKey("blueprintExcludedUsd");

        RegenBudgetService withBlueprint = budget(null);
        assertThat(withBlueprint.overCap(1, List.of("BLUEPRINT", "FILLER"), usage, 0, 0.0, spent, failed)).isTrue();
        assertThat(withBlueprint.capStopped()).isTrue();
    }

    @Test
    void 다시_돌_단계_비용만_어림에_들어간다() {
        List<StageUsageDto> usage = List.of(usage("BLUEPRINT", 1_000), usage("WRITING", 2_000), usage("FILLER", 3_000));
        RegenBudgetService b = budget(null);
        b.overCap(1, List.of("FILLER"), usage, 9.0, 0.0, 0.0, List.of(fail("필러 점검", "x")));
        Map<String, Object> est = b.costEstimates().getFirst();
        assertThat(est.get("stages")).isEqualTo(List.of("FILLER"));
        assertThat((Double) est.get("regenUsd")).isLessThan(0.05); // createCost(9.0)나 설계도 비용을 세지 않는다
    }

    @Test
    void 기준_1은_첫_실패에_멈추므로_2로_바꾼다() {
        RegenBudgetService b = budget(1);
        assertThat(b.sameFailureAgain(List.of(fail("정답", "x")))).isFalse();
    }
}
