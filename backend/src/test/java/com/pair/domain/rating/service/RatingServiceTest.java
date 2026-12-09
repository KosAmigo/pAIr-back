package com.pair.domain.rating.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import com.pair.global.config.RatingProperties;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;

/** MMR 계산식 (기획안 §4·§5). 저장소 없이 식만 본다 */
class RatingServiceTest {

    private static final Instant SEASON_1 = Instant.parse("2026-11-29T15:00:00Z");
    private final RatingService rating = new RatingService(
            new RatingProperties(1500, 120, 60, 40, 5, 30, 100, 3, 10, 60, 0.01, 0.5, SEASON_1, 21, null, 0.6, 5),
            null, null, null, null, null, null, null, null, null);

    @Test
    void expectedScoreFollowsEloCurve() {
        assertThat(RatingService.expected(1500, 1500)).isCloseTo(0.5, within(1e-9));
        // 과제 MMR 이 100 낮으면 기대 점수 약 64점
        assertThat(RatingService.expected(1500, 1400)).isCloseTo(0.640, within(0.001));
    }

    @Test
    void kDependsOnPlacementExperienceAndSeasonStart() {
        assertThat(rating.k(0, 0)).isEqualTo(120);   // 배치 중이면 시즌 초반이어도 배치 K
        assertThat(rating.k(4, 4)).isEqualTo(120);
        assertThat(rating.k(5, 0)).isEqualTo(100);   // 배치 뒤 시즌 첫 3회는 시즌 초반 K
        assertThat(rating.k(5, 3)).isEqualTo(60);
        assertThat(rating.k(30, 5)).isEqualTo(40);
        assertThat(rating.k(30, 2)).isEqualTo(100);
    }

    @Test
    void taskRatingComesFromAverageScoreAndTakers() {
        // 응시자가 없으면 전체 평균 60점, 응시자 MMR 1500 으로 본다: 1500 + 400·log10(1/0.6 − 1)
        assertThat(rating.taskRating(0, 0, 0, 60)).isCloseTo(1500 + 400 * Math.log10(1 / 0.6 - 1), within(1e-6));
        // 응시자가 아주 많으면 실제 평균(64점)에 가까워진다 → 약 1400
        int n = 100_000;
        assertThat(rating.taskRating(n, 64.0 * n, 1500.0 * n, 60)).isCloseTo(1400, within(1.0));
        // 같은 평균이라도 응시자 MMR 이 높으면 더 어려운 과제
        assertThat(rating.taskRating(n, 64.0 * n, 1700.0 * n, 60)).isGreaterThan(rating.taskRating(n, 64.0 * n, 1500.0 * n, 60) + 150);
        // 한 명이 100점을 받아도 보정 덕분에 끝없이 쉬운 과제가 되지 않는다
        assertThat(rating.taskRating(1, 100, 1500, 60)).isGreaterThan(1200);
    }

    @Test
    void seasonResetPullsHalfwayTowardInitial() {
        assertThat(rating.resetMmr(1900, 1)).isEqualTo(1700);
        assertThat(rating.resetMmr(1900, 2)).isEqualTo(1600);
        assertThat(rating.resetMmr(1300, 1)).isEqualTo(1400);
    }

    @Test
    void seasonNumberIsThreeWeeksFromStart() {
        assertThat(rating.seasonOf(SEASON_1.minusSeconds(1))).isZero();
        assertThat(rating.seasonOf(SEASON_1)).isEqualTo(1);
        assertThat(rating.seasonOf(SEASON_1.plus(Duration.ofDays(21)).minusSeconds(1))).isEqualTo(1);
        assertThat(rating.seasonOf(SEASON_1.plus(Duration.ofDays(21)))).isEqualTo(2);
    }
}
