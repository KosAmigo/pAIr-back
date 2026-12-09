package com.pair.domain.rating.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.pair.domain.rating.entity.Tier;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/** 티어 경계값·티어·동점 순위 (기획안 §5.1) */
class RankingServiceTest {

    private static List<Double> descending(int n, double top, double step) {
        List<Double> out = new ArrayList<>();
        for (int i = 0; i < n; i++) out.add(top - i * step);
        return out;
    }

    @Test
    void topFractionPicksTier() {
        assertThat(Tier.ofTopFraction(0.0001)).isEqualTo(Tier.CHALLENGER);
        assertThat(Tier.ofTopFraction(0.0002)).isEqualTo(Tier.MASTER);
        assertThat(Tier.ofTopFraction(0.06)).isEqualTo(Tier.DIAMOND);
        assertThat(Tier.ofTopFraction(0.5)).isEqualTo(Tier.GOLD);
        assertThat(Tier.ofTopFraction(1.0)).isEqualTo(Tier.BRONZE);
    }

    @Test
    void smallPopulationLeavesTopTiersEmpty() {
        // 50명: 1등도 상위 2% 라 챌린저·마스터는 비고 다이아몬드부터
        Map<Tier, Double> cut = RankingService.computeCutoffs(descending(50, 2000, 10));
        assertThat(cut).doesNotContainKeys(Tier.CHALLENGER, Tier.MASTER);
        assertThat(cut.get(Tier.DIAMOND)).isEqualTo(1980.0);   // 1~3등 (상위 2·4·6%)
        assertThat(RankingService.tierOf(2000, cut, 50)).isEqualTo("DIAMOND");
        assertThat(RankingService.tierOf(1970, cut, 50)).isEqualTo("PLATINUM");
        assertThat(RankingService.tierOf(1510, cut, 50)).isEqualTo("BRONZE");
        // 모집단보다 낮아도 브론즈
        assertThat(RankingService.tierOf(1000, cut, 50)).isEqualTo("BRONZE");
    }

    @Test
    void bigPopulationHasChallenger() {
        Map<Tier, Double> cut = RankingService.computeCutoffs(descending(10_000, 3000, 0.1));
        assertThat(RankingService.tierOf(3000, cut, 10_000)).isEqualTo("CHALLENGER");
        assertThat(RankingService.tierOf(2999.9, cut, 10_000)).isEqualTo("MASTER");
    }

    @Test
    void tiesShareRankAndNoPopulationHasNoTier() {
        List<RankingService.Row> rows = List.of(row(1, 1800), row(2, 1700), row(3, 1700), row(4, 1600));
        assertThat(RankingService.competitionRanks(rows)).containsExactly(1, 2, 2, 4);
        Map<Tier, Double> cut = RankingService.computeCutoffs(List.of(1800.0, 1700.0, 1700.0, 1600.0));
        assertThat(cut.values()).contains(1700.0);
        assertThat(RankingService.tierOf(1500, Map.of(), 0)).isNull();
    }

    private static RankingService.Row row(long id, double mmr) {
        return new RankingService.Row(id, "n" + id, true, mmr, 6, 1);
    }

    @Test
    void tiersAmongSplitsTasksByRelativeRankEvenWhenAllBelowUsers() {
        // 과제 30개가 전부 1500 보다 한참 낮아도(사용자 기준선에 대면 전부 브론즈) 과제끼리는 비율대로 나뉜다
        List<String> tiers = RankingService.tiersAmong(descending(30, 1392, 2));

        Map<String, Long> count = tiers.stream().collect(Collectors.groupingBy(t -> t, Collectors.counting()));
        assertThat(count).containsEntry("DIAMOND", 1L).containsEntry("PLATINUM", 7L).containsEntry("GOLD", 9L)
                .containsEntry("SILVER", 7L).containsEntry("BRONZE", 6L);
        assertThat(tiers.getFirst()).isEqualTo("DIAMOND");
        assertThat(tiers.getLast()).isEqualTo("BRONZE");
    }

    @Test
    void tiersAmongKeepsInputOrderAndTiesShareTier() {
        assertThat(RankingService.tiersAmong(List.of(1300.0, 1400.0, 1400.0))).containsExactly("BRONZE", "GOLD", "GOLD");
    }
}
