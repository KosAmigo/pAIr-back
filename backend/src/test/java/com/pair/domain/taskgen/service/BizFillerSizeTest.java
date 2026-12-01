package com.pair.domain.taskgen.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.pair.domain.task.dto.AiLimitsDto;
import com.pair.domain.taskgen.dto.BlueprintDto;
import java.util.List;
import org.junit.jupiter.api.Test;

/** BIZ 관련 적은 자료 분량: 헷갈리는 자료는 필요한 파일 하나 크기, 나머지가 남는 분량을 나눈다(크기로 필요한 파일을 고르지 못하게, 2026-11-27) */
class BizFillerSizeTest {

    private static BlueprintDto bp(List<BlueprintDto.Filler> fillers) {
        return TaskPipelineServiceTest.bizBlueprint().withMaterials(List.of("자료/검토 안내.pdf", "자료/운영 메모.pdf"), fillers);
    }

    @Test
    void g34_필러가_충분하면_헷갈리는_자료는_평균의_1점5배_나머지는_2배_안이다() {
        var limits = AiLimitsDto.forMinutes(20); // 한도 8000자, 목표 전체 18400자
        var b = bp(List.of(new BlueprintDto.Filler("자료/6월 매출 검산 정리.pdf", "같은 지표의 다른 지점 검산", true), new BlueprintDto.Filler("자료/6월 지점 비교.pdf", "다른 지점 비교", true),
                new BlueprintDto.Filler("자료/시설 점검 기록.pdf", "시설 점검"), new BlueprintDto.Filler("자료/행사 운영 기록.pdf", "사내 행사"), new BlueprintDto.Filler("자료/교대 기록.pdf", "교대")));
        var chars = MaterialGateService.bizFillerChars(b, 4400, limits); // 필요한 파일 평균 2200자
        assertThat(chars.get("자료/6월 매출 검산 정리.pdf")).isEqualTo(3300);
        assertThat(chars.get("자료/시설 점검 기록.pdf")).isEqualTo(2500).isLessThanOrEqualTo(4400);
        int total = 4400 + chars.values().stream().mapToInt(Integer::intValue).sum();
        assertThat(total).isGreaterThanOrEqualTo((int) (limits.contextChars() * MaterialGateService.TOTAL_MIN_RATIO));
    }

    @Test
    void g34_필러가_적어_상한으로는_전체_목표에_모자라면_필러_모두_같은_분량이다() {
        var limits = AiLimitsDto.forMinutes(20);
        var b = bp(List.of(new BlueprintDto.Filler("자료/6월 매출 검산 정리.pdf", "같은 지표의 다른 지점 검산", true),
                new BlueprintDto.Filler("자료/시설 점검 기록.pdf", "사무실 시설 점검"), new BlueprintDto.Filler("자료/행사 운영 기록.pdf", "사내 행사")));
        var chars = MaterialGateService.bizFillerChars(b, 4400, limits);
        assertThat(chars.values()).containsOnly(4700); // (18400-4400)/3
        int total = 4400 + chars.values().stream().mapToInt(Integer::intValue).sum();
        assertThat(total).isGreaterThanOrEqualTo((int) (limits.contextChars() * MaterialGateService.TOTAL_MIN_RATIO));
    }

    @Test
    void 헷갈리는_자료만_있거나_없으면_고르게_나눈다() {
        var limits = AiLimitsDto.forMinutes(20);
        var onlyConfusing = bp(List.of(new BlueprintDto.Filler("자료/a.pdf", "a", true), new BlueprintDto.Filler("자료/b.pdf", "b", true)));
        int even = MaterialGateService.perFillerChars(onlyConfusing, 4400, limits);
        assertThat(MaterialGateService.bizFillerChars(onlyConfusing, 4400, limits).values()).containsOnly(even);
        var none = bp(List.of(new BlueprintDto.Filler("자료/a.pdf", "a"), new BlueprintDto.Filler("자료/b.pdf", "b")));
        assertThat(MaterialGateService.bizFillerChars(none, 4400, limits).values()).containsOnly(MaterialGateService.perFillerChars(none, 4400, limits));
    }
}
