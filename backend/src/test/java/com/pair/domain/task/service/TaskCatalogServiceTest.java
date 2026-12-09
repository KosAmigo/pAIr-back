package com.pair.domain.task.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pair.domain.rating.entity.TaskRating;
import com.pair.domain.rating.repository.TaskRatingRepository;
import com.pair.domain.rating.service.RankingService;
import com.pair.domain.rating.service.RatingService;
import com.pair.domain.task.entity.Task;
import com.pair.domain.task.repository.TaskDefRepository;
import com.pair.domain.task.repository.TaskRepository;
import com.pair.domain.taskstar.service.TaskStarService;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** 자가진단 과제 목록의 과제 티어: 첫 응시 수와 기준선에 따라 tier 가 정해진다 (저장소는 가짜) */
class TaskCatalogServiceTest {

    private final TaskRepository records = mock(TaskRepository.class);
    private final TaskRatingRepository ratings = mock(TaskRatingRepository.class);
    private final TaskStarService stars = mock(TaskStarService.class);
    private final RatingService ratingService = mock(RatingService.class);
    private final RankingService rankings = mock(RankingService.class);
    private TaskCatalogService catalog;

    @BeforeEach
    void setUp() {
        catalog = new TaskCatalogService(records, mock(TaskDefRepository.class), ratings, stars, ratingService, rankings, new ObjectMapper());
        when(ratingService.taskTierMinRated()).thenReturn(5);
        when(stars.cards()).thenReturn(Map.of());
    }

    private static Task task(long id, String code) {
        return new Task(id, code, "과제 " + id, "DEV", 60, Task.Usage.SELF, Task.Status.OPEN, null, 1L, Instant.now());
    }

    private static TaskRating rated(long taskId, int count, double rating) {
        TaskRating r = new TaskRating(taskId, rating, Instant.now());
        for (int i = 0; i < count; i++) r.add(50, 1500, rating, Instant.now());
        return r;
    }

    private void listOf(Task... tasks) {
        when(records.findByUsageAndStatusInOrderByIdAsc(any(), any())).thenReturn(List.of(tasks));
        when(records.findAllById(any())).thenReturn(List.of());
    }

    @Test
    void 첫_응시가_기준_미만이면_티어가_없다() {
        listOf(task(1, "a"), task(2, "b"));
        when(ratings.findAllById(any())).thenReturn(List.of(rated(1, 4, 1700)));

        List<TaskCatalogService.Summary> out = catalog.selfTasks(null);

        assertThat(out).extracting(TaskCatalogService.Summary::tier).containsExactly(null, null);
        assertThat(out).extracting(TaskCatalogService.Summary::ratedCount).containsExactly(4, 0);
        verify(rankings, never()).tiersFor(any());
    }

    @Test
    void 첫_응시가_기준_이상이면_과제_MMR로_정한_티어를_담고_기준선은_한_번만_계산한다() {
        listOf(task(1, "a"), task(2, "b"), task(3, "c"));
        when(ratings.findAllById(any())).thenReturn(List.of(rated(1, 5, 1700), rated(2, 9, 1300), rated(3, 2, 1600)));
        when(rankings.tiersFor(List.of(1700.0, 1300.0))).thenReturn(List.of("GOLD", "SILVER"));

        List<TaskCatalogService.Summary> out = catalog.selfTasks(null);

        assertThat(out).extracting(TaskCatalogService.Summary::tier).containsExactly("GOLD", "SILVER", null);
        assertThat(out).extracting(TaskCatalogService.Summary::ratedCount).containsExactly(5, 9, 2);
        verify(rankings, times(1)).tiersFor(any());
    }

    @Test
    void 언어판의_응시는_기준_과제_하나로_합쳐_센다() {
        Task base = task(1, "a");
        Task python = task(2, "a-python");
        python.setBaseTaskId(1L);
        listOf(base, python);
        // 과제 MMR 은 기준 과제(groupId) 행 하나에 언어판 응시가 합쳐져 쌓인다
        when(ratings.findAllById(any())).thenReturn(List.of(rated(1, 3 + 4, 1600)));
        when(rankings.tiersFor(List.of(1600.0))).thenReturn(List.of("PLATINUM"));

        List<TaskCatalogService.Summary> out = catalog.selfTasks(null);

        assertThat(out).hasSize(1);
        assertThat(out.getFirst().ratedCount()).isEqualTo(7);
        assertThat(out.getFirst().tier()).isEqualTo("PLATINUM");
    }

    @Test
    void 기준선이_없으면_티어는_null이다() {
        listOf(task(1, "a"));
        when(ratings.findAllById(any())).thenReturn(List.of(rated(1, 8, 1700)));
        java.util.ArrayList<String> none = new java.util.ArrayList<>();
        none.add(null);
        when(rankings.tiersFor(any())).thenReturn(none);

        TaskCatalogService.Summary s = catalog.selfTasks(null).getFirst();

        assertThat(s.tier()).isNull();
        assertThat(s.ratedCount()).isEqualTo(8);
    }
}
