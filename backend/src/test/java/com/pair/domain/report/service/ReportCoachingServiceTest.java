package com.pair.domain.report.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import com.pair.domain.attempt.dto.AttemptStateDto;
import com.pair.domain.attempt.entity.Attempt;

/** 지난 응시와 비교: 보고 있는 응시 자신과 그 뒤에 친 응시는 비교 대상에서 빠진다 */
class ReportCoachingServiceTest {

    private static final Instant T0 = Instant.parse("2026-12-01T00:00:00Z");

    private static Attempt done(long id, int hour) {
        Attempt a = Attempt.self(1L, 100L + id, "m", T0.plusSeconds(hour * 3600L));
        ReflectionTestUtils.setField(a, "id", id);
        ReflectionTestUtils.setField(a, "status", AttemptStateDto.Status.DONE);
        ReflectionTestUtils.setField(a, "submittedAt", T0.plusSeconds(hour * 3600L + 1800));
        return a;
    }

    /** 최신순(시작 시각 내림차순), 저장소가 주는 순서와 같다 */
    private final Attempt first = done(1, 1);
    private final Attempt second = done(2, 2);
    private final Attempt third = done(3, 3);
    private final List<Attempt> mine = List.of(third, second, first);

    private static List<Long> ids(List<Attempt> xs) {
        return xs.stream().map(Attempt::getId).toList();
    }

    @Test
    void latestReportComparesOnlyWithEarlierAttempts() {
        assertThat(ids(ReportCoachingService.recentDone(mine, third))).containsExactly(2L, 1L);
    }

    @Test
    void middleReportSkipsItselfAndLaterAttempts() {
        assertThat(ids(ReportCoachingService.recentDone(mine, second))).containsExactly(1L);
    }

    @Test
    void firstReportHasNothingToCompare() {
        assertThat(ReportCoachingService.recentDone(mine, first)).isEmpty();
    }

    @Test
    void unfinishedAndDeletedAttemptsAreSkipped() {
        Attempt running = done(4, 0);
        ReflectionTestUtils.setField(running, "status", AttemptStateDto.Status.SCORING);
        Attempt deleted = done(5, 0);
        ReflectionTestUtils.setField(deleted, "deletedAt", T0);
        assertThat(ids(ReportCoachingService.recentDone(List.of(third, running, deleted, first), third))).containsExactly(1L);
    }

    @Test
    void keepsAtMostFiveMostRecent() {
        List<Attempt> many = List.of(done(17, 17), done(16, 16), done(15, 15), done(14, 14), done(13, 13), done(12, 12), done(11, 11));
        assertThat(ids(ReportCoachingService.recentDone(many, many.getFirst()))).containsExactly(16L, 15L, 14L, 13L, 12L);
    }
}
