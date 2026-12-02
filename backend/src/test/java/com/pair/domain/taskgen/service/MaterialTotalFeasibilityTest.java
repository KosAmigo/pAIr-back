package com.pair.domain.taskgen.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.pair.domain.task.dto.AiLimitsDto;
import java.util.List;
import org.junit.jupiter.api.Test;

/** M6 자료 전체 하한(한도의 1.5배)이 문서 종류별 분량 상한과 함께 채워지는지 숫자로 본다(BIZ 설계도 파일 수: BlueprintService.materialRange) */
class MaterialTotalFeasibilityTest {

    private static final List<String> KINDS = List.of("공문", "메일", "정산·대조서", "보고서", "회의록");

    /** 관련 적은 문서 하나가 쓸 수 있는 평균 분량(종류 상한 × 0.9 여유, 종류 평균) */
    private static double averageFillerCap() {
        return KINDS.stream().mapToInt(k -> DocKindService.limitOf(k).chars()).average().orElseThrow() * 0.9;
    }

    /** 관련 적은 문서 수가 가장 적은 설계도(전체 파일 최소 − 필요한 파일 최대)에서 필요한 묶음이 한도의 55%일 때 채워야 하는 분량 대 채울 수 있는 분량 */
    private static boolean fillable(int minutes, double ratio, int fillers) {
        int limit = AiLimitsDto.forMinutes(minutes).contextChars();
        double need = limit * ratio - limit * MaterialGateService.NEEDED_TARGET_RATIO;
        return fillers * averageFillerCap() >= need;
    }

    @Test
    void oneAndAHalfTimesIsFillableWithTheFewestFillersTheBlueprintAllows() {
        assertThat(MaterialGateService.TOTAL_MIN_RATIO).isEqualTo(1.5);
        assertThat(MaterialGateService.TOTAL_TARGET_RATIO).isGreaterThan(MaterialGateService.TOTAL_MIN_RATIO);
        assertThat(fillable(20, MaterialGateService.TOTAL_MIN_RATIO, 4 - 2)).isTrue(); // 20분: 파일 4~6개, 필요 2 → 관련 적은 문서 2~4개
        assertThat(fillable(40, MaterialGateService.TOTAL_MIN_RATIO, 6 - 3)).isTrue(); // 40분: 파일 6~7개, 필요 3 → 3~4개
        assertThat(fillable(60, MaterialGateService.TOTAL_MIN_RATIO, 8 - 4)).isTrue(); // 60분: 파일 7~9개, 필요 3~4 → 4개 이상이면 채워진다
    }

    @Test
    void twiceWasNotFillableWithTheFewestFillers() {
        assertThat(fillable(20, 2.0, 2)).isFalse();
        assertThat(fillable(40, 2.0, 3)).isFalse();
        assertThat(fillable(60, 2.0, 4)).isFalse();
    }
}
