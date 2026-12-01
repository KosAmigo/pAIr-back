package com.pair.domain.rating.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pair.domain.attempt.dto.AttemptStateDto;
import com.pair.domain.attempt.entity.Attempt;
import com.pair.domain.attempt.entity.AttemptReport;
import com.pair.domain.attempt.repository.AttemptReportRepository;
import com.pair.domain.attempt.repository.AttemptRepository;
import com.pair.domain.rating.dto.TaskRecommendationResponse;
import com.pair.domain.rating.entity.TaskRating;
import com.pair.domain.rating.entity.UserRating;
import com.pair.domain.rating.repository.TaskRatingRepository;
import com.pair.domain.rating.repository.UserRatingRepository;
import com.pair.domain.stats.service.AdminStatsService;
import com.pair.domain.task.entity.Task;
import com.pair.domain.task.repository.TaskRepository;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * MMR 에 맞는 과제 추천 (대시보드 오른쪽 위, 과제 화면 RECOMMENDED).
 * <ol>
 *   <li>풀던(제출 전) 응시가 있으면 그 과제를 "이어서 풀기"로 맨 앞에 하나.</li>
 *   <li>한 번도 시작하지 않은 공개 과제 중 기대 점수가 목표(기본 60점)에 가까운 것부터. MMR 은 첫 응시만 반영하므로 안 푼 과제를 권한다.
 *       최근에 푼 직군을 조금 앞에 두고(다른 직군도 섞임), 같으면 응시자가 많은(평균을 믿을 만한) 과제를 앞에 둔다.</li>
 *   <li>안 푼 과제가 없으면 "다시 도전": 내 최고점이 그 과제 평균보다 가장 낮은 과제(과제별 최고점 랭킹을 올릴 기회).</li>
 * </ol>
 * 요청마다 계산한다(과제 수·내 응시 수만큼만 읽는다).
 */
@Service
public class TaskRecommendationService {

    /** 최근 직군이 아닌 과제에 더하는 거리(기대 점수 0~1 단위). 직군을 섞되 최근 직군을 조금 앞에 */
    private static final double OTHER_TRACK_PENALTY = 0.05;

    private final TaskRepository tasks;
    private final TaskRatingRepository taskRatings;
    private final UserRatingRepository userRatings;
    private final AttemptRepository attempts;
    private final AttemptReportRepository reports;
    private final RatingService ratings;
    private final ObjectMapper json;

    public TaskRecommendationService(TaskRepository tasks, TaskRatingRepository taskRatings, UserRatingRepository userRatings,
                                     AttemptRepository attempts, AttemptReportRepository reports, RatingService ratings,
                                     ObjectMapper json) {
        this.tasks = tasks;
        this.taskRatings = taskRatings;
        this.userRatings = userRatings;
        this.attempts = attempts;
        this.reports = reports;
        this.ratings = ratings;
        this.json = json;
    }

    /** 추천 후보 하나(계산용) */
    record Candidate(Task task, double rating, Double average, int people, double expected) {}

    @Transactional(readOnly = true)
    public List<TaskRecommendationResponse> recommend(Long userId, int limit) {
        int max = Math.max(1, Math.min(10, limit));
        List<Task> open = tasks.findByUsageAndStatusInOrderByIdAsc(Task.Usage.SELF, List.of(Task.Status.OPEN));
        if (open.isEmpty()) return List.of();
        Map<Long, TaskRating> stats = new HashMap<>();
        taskRatings.findAllById(open.stream().map(Task::getId).toList()).forEach(r -> stats.put(r.getTaskId(), r));
        double myMmr = myMmr(userId);
        double fallbackRating = ratings.defaultTaskRating();

        List<Attempt> mine = attempts.findByUserIdAndModeOrderByStartedAtDesc(userId, Attempt.Mode.SELF);
        Set<Long> started = new HashSet<>();
        mine.forEach(a -> started.add(a.getTaskId()));
        Map<Long, Task> byId = new HashMap<>();
        open.forEach(t -> byId.put(t.getId(), t));

        List<TaskRecommendationResponse> out = new ArrayList<>();
        // 1. 풀던 응시(가장 최근 것 하나)
        mine.stream()
                .filter(a -> a.getDeletedAt() == null && a.getSubmittedAt() == null && a.getStatus() == AttemptStateDto.Status.SOLVING)
                .filter(a -> byId.containsKey(a.getTaskId()))
                .findFirst()
                .ifPresent(a -> out.add(view(candidate(byId.get(a.getTaskId()), stats, fallbackRating, myMmr), "RESUME",
                        String.valueOf(a.getId()), null)));

        // 2. 처음 풀 과제
        String recentTrack = mine.stream().map(a -> byId.get(a.getTaskId())).filter(java.util.Objects::nonNull)
                .map(Task::getTrack).findFirst().orElse(null);
        double target = ratings.recommendTarget();
        List<Candidate> fresh = open.stream().filter(t -> !started.contains(t.getId()))
                .map(t -> candidate(t, stats, fallbackRating, myMmr))
                .sorted(Comparator.comparingDouble((Candidate c) -> distance(c, target, recentTrack))
                        .thenComparing(Comparator.comparingInt(Candidate::people).reversed())
                        .thenComparing(c -> c.task().getId()))
                .toList();
        for (Candidate c : fresh) {
            if (out.size() >= max) break;
            out.add(view(c, "NEW", null, null));
        }

        // 3. 다 풀었으면 다시 도전: 내 최고점이 평균보다 가장 낮은 과제
        if (fresh.isEmpty() && out.size() < max) {
            Map<Long, Double> best = bestScores(mine);
            open.stream().filter(t -> best.containsKey(t.getId()) && best.get(t.getId()) < 100)
                    .map(t -> candidate(t, stats, fallbackRating, myMmr))
                    .sorted(Comparator.comparingDouble((Candidate c) -> best.get(c.task().getId()) - (c.average() == null ? 0 : c.average()))
                            .thenComparing(c -> c.task().getId()))
                    .filter(c -> out.stream().noneMatch(o -> o.taskId().equals(c.task().getCode())))
                    .limit(max - out.size())
                    .forEach(c -> out.add(view(c, "RETRY", null, best.get(c.task().getId()))));
        }
        return out;
    }

    /** 기대 점수가 목표에서 얼마나 먼지. 최근 직군이 아니면 조금 더 멀게 본다 */
    static double distance(Candidate c, double target, String recentTrack) {
        double d = Math.abs(c.expected() - target);
        return recentTrack != null && !recentTrack.equalsIgnoreCase(c.task().getTrack()) ? d + OTHER_TRACK_PENALTY : d;
    }

    private Candidate candidate(Task t, Map<Long, TaskRating> stats, double fallbackRating, double myMmr) {
        TaskRating r = stats.get(t.getId());
        double rating = r == null ? fallbackRating : r.getRating();
        return new Candidate(t, rating, r == null ? null : r.averageScore(), r == null ? 0 : r.getScoredCount(),
                ratings.expectedScore(myMmr, rating));
    }

    /** 지금 보여 줄 내 MMR(시즌이 바뀌었으면 반쯤 초기화한 값). 없으면 처음 MMR */
    private double myMmr(Long userId) {
        UserRating u = userRatings.findById(userId).orElse(null);
        return u == null ? ratings.initialMmr() : ratings.displayMmr(u.getMmr(), u.getSeasonId(), ratings.currentSeason());
    }

    /** 과제별 내 최고 점수(채점된 자가진단 응시, 복기 포함) */
    private Map<Long, Double> bestScores(List<Attempt> mine) {
        Map<Long, Long> taskOf = new HashMap<>();
        mine.stream().filter(a -> a.getDeletedAt() == null).forEach(a -> taskOf.put(a.getId(), a.getTaskId()));
        Map<Long, Double> best = new HashMap<>();
        for (AttemptReport r : reports.findAllById(taskOf.keySet())) {
            Double s = AdminStatsService.scoreOf(json, r.getReport());
            if (s != null) best.merge(taskOf.get(r.getAttemptId()), s, Math::max);
        }
        return best;
    }

    private TaskRecommendationResponse view(Candidate c, String reason, String attemptId, Double bestScore) {
        Task t = c.task();
        Double avg = c.average() == null ? null : Math.round(c.average() * 10) / 10.0;
        return new TaskRecommendationResponse(t.getCode(), t.getTitle(), t.getTrack().toLowerCase(), t.getTimeLimitMin(), reason,
                Math.round(c.expected() * 1000) / 10.0, avg, c.people(), attemptId,
                bestScore == null ? null : Math.round(bestScore * 10) / 10.0);
    }
}
