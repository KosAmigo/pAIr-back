package com.pair.domain.rating;

import static org.assertj.core.api.Assertions.assertThat;

import com.pair.domain.attempt.entity.Attempt;
import com.pair.domain.attempt.entity.AttemptReport;
import com.pair.domain.attempt.repository.AttemptReportRepository;
import com.pair.domain.attempt.repository.AttemptRepository;
import com.pair.domain.auth.AuthTestSupport;
import com.pair.domain.auth.service.AuthService;
import com.pair.domain.rating.dto.TaskRecommendationResponse;
import com.pair.domain.rating.entity.RatingEvent;
import com.pair.domain.rating.repository.RatingEventRepository;
import com.pair.domain.rating.service.RatingService;
import com.pair.domain.rating.service.RatingService.Outcome;
import com.pair.domain.rating.service.TaskRankingService;
import com.pair.domain.rating.service.TaskRecommendationService;
import com.pair.domain.task.TestTasks;
import com.pair.domain.task.entity.Task;
import com.pair.domain.task.repository.TaskRepository;
import com.pair.global.config.BearerIntegrationTest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** 언어를 골라 푸는 과제: MMR·랭킹·추천은 언어판 전체를 기준 과제 하나로 센다 */
class TaskLanguageRatingIntegrationTest extends BearerIntegrationTest {

    private static final long BASE = 1L;      // TestTasks.SELF_DEV
    private static final long VARIANT = 92L;
    private static final String VARIANT_CODE = TestTasks.SELF_DEV + "-rating-python";

    @Autowired AuthService auth;
    @Autowired AttemptRepository attempts;
    @Autowired AttemptReportRepository reports;
    @Autowired TaskRepository tasks;
    @Autowired RatingService ratings;
    @Autowired RatingEventRepository events;
    @Autowired TaskRankingService rankings;
    @Autowired TaskRecommendationService recommendations;

    private final List<Long> made = new ArrayList<>();

    @BeforeEach
    void seed() {
        TestTasks.seed(tasks);
        Task v = new Task(VARIANT, VARIANT_CODE, "주문 처리 장애 원인 분석", "DEV", 60, Task.Usage.SELF, Task.Status.OPEN, null, 1L, Instant.now());
        v.setBaseTaskId(BASE);
        tasks.save(v);
    }

    @AfterEach
    void removeVariant() {
        reports.deleteAllById(made.stream().filter(reports::existsById).toList());
        attempts.deleteAllById(made);
        tasks.deleteById(VARIANT);
    }

    @Test
    void 다른_언어로_다시_풀면_MMR에_반영하지_않는다() {
        long userId = signup();
        long python = scored(userId, VARIANT, 80, Instant.now().minusSeconds(300));
        long java = scored(userId, BASE, 95, Instant.now().minusSeconds(200));

        assertThat(ratings.applyScored(python)).isEqualTo(Outcome.APPLIED);
        assertThat(ratings.applyScored(java)).isEqualTo(Outcome.NOT_ELIGIBLE);
        assertThat(ratings.change(java).status()).isEqualTo("RETAKE");
        // 언어판으로 먼저 풀어도 기록은 기준 과제에 남는다
        assertThat(events.findByUserIdOrderByScoredAtAscIdAsc(userId)).extracting(RatingEvent::getTaskId).containsExactly(BASE);

        // 전체 다시 계산도 같은 결과
        ratings.rebuild();
        assertThat(events.findByUserIdOrderByScoredAtAscIdAsc(userId))
                .extracting(RatingEvent::getAttemptId, RatingEvent::getTaskId)
                .containsExactly(org.assertj.core.groups.Tuple.tuple(python, BASE));
    }

    @Test
    void 랭킹은_언어를_합치고_언어판으로_물어도_기준_과제를_준다() {
        long userId = signup();
        scored(userId, BASE, 70, Instant.now().minusSeconds(300));
        scored(userId, VARIANT, 90, Instant.now().minusSeconds(200));

        for (String code : List.of(TestTasks.SELF_DEV, VARIANT_CODE)) {
            var page = rankings.page(code, userId, null, 0, 100);
            assertThat(page.taskId()).isEqualTo(TestTasks.SELF_DEV);
            assertThat(page.me().best()).isEqualTo(90.0);
        }
    }

    @Test
    void 추천은_언어판을_따로_권하지_않고_어느_언어로_풀어도_푼_것으로_본다() {
        long userId = signup();
        assertThat(recommendations.recommend(userId, 10)).extracting(TaskRecommendationResponse::taskId)
                .contains(TestTasks.SELF_DEV).doesNotContain(VARIANT_CODE);

        long attemptId = attempts.saveAndFlush(Attempt.self(userId, VARIANT, "m", Instant.now())).getId();
        made.add(attemptId);

        List<TaskRecommendationResponse> after = recommendations.recommend(userId, 10);
        assertThat(after.getFirst().reason()).isEqualTo("RESUME");
        assertThat(after.getFirst().taskId()).isEqualTo(TestTasks.SELF_DEV);
        assertThat(after.getFirst().attemptId()).isEqualTo(String.valueOf(attemptId));
        assertThat(after.stream().skip(1)).extracting(TaskRecommendationResponse::taskId)
                .doesNotContain(TestTasks.SELF_DEV, VARIANT_CODE);
    }

    private long scored(long userId, long taskId, int total, Instant startedAt) {
        long id = attempts.saveAndFlush(Attempt.self(userId, taskId, "m", startedAt)).getId();
        reports.saveAndFlush(new AttemptReport(id, "{\"version\":2,\"total\":" + total + ",\"max\":100,\"items\":[]}", Instant.now()));
        made.add(id);
        return id;
    }

    private long signup() {
        return AuthTestSupport.signup(auth, mail, "언어", "lang-" + UUID.randomUUID() + "@example.com").user().id();
    }
}
