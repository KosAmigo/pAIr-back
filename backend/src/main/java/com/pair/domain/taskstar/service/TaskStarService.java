package com.pair.domain.taskstar.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pair.domain.attempt.dto.AttemptStateDto;
import com.pair.domain.attempt.entity.Attempt;
import com.pair.domain.attempt.repository.AttemptReportRepository;
import com.pair.domain.attempt.repository.AttemptRepository;
import com.pair.domain.stats.service.AdminStatsService;
import com.pair.domain.task.entity.Task;
import com.pair.domain.task.repository.TaskRepository;
import com.pair.domain.taskstar.dto.TaskStarDetailResponse;
import com.pair.domain.taskstar.dto.TaskStarStateResponse;
import com.pair.domain.taskstar.entity.TaskStar;
import com.pair.domain.taskstar.exception.TaskNotRatableException;
import com.pair.domain.taskstar.repository.TaskStarRepository;
import com.pair.domain.attempt.exception.AttemptNotFoundException;
import com.pair.global.error.BadRequestException;
import com.pair.global.error.NotFoundException;
import com.pair.global.security.CurrentUser;

import lombok.RequiredArgsConstructor;

/**
 * 과제 별점. 채점까지 끝낸 일반 회원이 자기 자가진단 응시에서 과제마다 1~5점 하나를 준다(언어판이면 기준 과제에 모은다).
 * 과제 카드에는 평균만 보이고(별점이 MIN_COUNT_FOR_CARD 개 이상일 때), 팝업은 점수 구간 5개별 평균을 보여 준다.
 */
@Service
@RequiredArgsConstructor
public class TaskStarService {

    /** 카드에 평균을 보여 주기 시작하는 별점 수: 한두 명 의견이 과제 평가처럼 보이지 않게 */
    public static final int MIN_COUNT_FOR_CARD = 3;
    /** 점수 구간 하나의 폭: 0~19, 20~39, 40~59, 60~79, 80~100 */
    private static final int BUCKET_WIDTH = 20;
    private static final int BUCKETS = 5;

    /** 카드용: 별점 수와 평균(MIN_COUNT_FOR_CARD 미만이면 평균 null) */
    public record CardStars(int count, Double average) {}

    private final TaskStarRepository stars;
    private final AttemptRepository attempts;
    private final AttemptReportRepository reports;
    private final TaskRepository tasks;
    private final ObjectMapper json;
    private final Clock clock;

    /** 이 응시에서 별점을 줄 수 있는지와 내가 준 별점 */
    @Transactional(readOnly = true)
    public TaskStarStateResponse state(CurrentUser user, long attemptId) {
        Attempt a = require(attemptId);
        Integer mine = stars.findMine(user.userId(), groupId(a)).map(TaskStar::getStars).orElse(null);
        return new TaskStarStateResponse(statusOf(user, a), mine);
    }

    /** 별점을 주거나 고친다. 점수는 서버가 채점 결과에서 읽는다 */
    @Transactional
    public TaskStarStateResponse rate(CurrentUser user, long attemptId, int value) {
        if (value < 1 || value > 5) throw new BadRequestException("별점은 1~5점입니다.");
        Attempt a = require(attemptId);
        if (!"RATABLE".equals(statusOf(user, a))) throw new TaskNotRatableException();
        int score = (int) Math.max(0, Math.min(100, Math.round(Objects.requireNonNull(scoreOf(a)))));
        Long groupId = groupId(a);
        var now = clock.instant();
        TaskStar existing = stars.findMine(user.userId(), groupId).orElse(null);
        if (existing == null) stars.save(new TaskStar(user.userId(), groupId, value, a.getId(), score, now));
        else existing.change(value, a.getId(), score, now);
        return new TaskStarStateResponse("RATABLE", value);
    }

    /** 팝업: 전체 평균과 점수 구간 5개별 평균. 별점이 없어도 구간 5개는 항상 돌려준다 */
    @Transactional(readOnly = true)
    public TaskStarDetailResponse detail(String taskCode) {
        Task t = tasks.findByCode(taskCode)
                .filter(x -> x.getUsage() == Task.Usage.SELF && x.getStatus() != Task.Status.HIDDEN)
                .orElseThrow(() -> new NotFoundException("TASK_NOT_FOUND", "없는 과제입니다: " + taskCode));
        long[] count = new long[BUCKETS];
        long[] sum = new long[BUCKETS];
        for (var s : stars.totalsByScore(t.groupId())) {
            int bucket = Math.min(BUCKETS - 1, s.getScore() / BUCKET_WIDTH); // 100점은 마지막 구간
            count[bucket] += s.getCount();
            sum[bucket] += s.getSum();
        }
        long allCount = 0;
        long allSum = 0;
        List<TaskStarDetailResponse.Bucket> buckets = new ArrayList<>(BUCKETS);
        for (int i = 0; i < BUCKETS; i++) {
            allCount += count[i];
            allSum += sum[i];
            int from = i * BUCKET_WIDTH;
            int to = i == BUCKETS - 1 ? 100 : from + BUCKET_WIDTH - 1;
            buckets.add(new TaskStarDetailResponse.Bucket(from, to, (int) count[i], average(sum[i], count[i])));
        }
        return new TaskStarDetailResponse((int) allCount, average(allSum, allCount), buckets);
    }

    /** 과제 카드용: 기준 과제 ID → 별점 수와 평균. 별점이 하나도 없는 과제는 없다 */
    @Transactional(readOnly = true)
    public Map<Long, CardStars> cards() {
        Map<Long, CardStars> out = new HashMap<>();
        for (var t : stars.totalsByTask()) {
            long count = t.getCount();
            out.put(t.getTaskId(), new CardStars((int) count, count >= MIN_COUNT_FOR_CARD ? average(t.getSum(), count) : null));
        }
        return out;
    }

    private Attempt require(long attemptId) {
        return attempts.findById(attemptId).orElseThrow(() -> new AttemptNotFoundException("없는 응시입니다: " + attemptId));
    }

    private Long groupId(Attempt a) {
        return tasks.findById(a.getTaskId()).orElseThrow(() -> new NotFoundException("TASK_NOT_FOUND", "없는 과제입니다: " + a.getTaskId())).groupId();
    }

    private String statusOf(CurrentUser user, Attempt a) {
        if (user.role() != CurrentUser.Role.USER || !Objects.equals(a.getUserId(), user.userId()) || a.getMode() != Attempt.Mode.SELF
                || a.getForkedFromCheckpointId() != null || a.getDeletedAt() != null) {
            return "NOT_ELIGIBLE";
        }
        if (a.getStatus() != AttemptStateDto.Status.DONE) return "PENDING";
        return scoreOf(a) == null ? "PENDING" : "RATABLE";
    }

    /** 채점 결과의 점수(0~100). 리포트가 없거나 점수를 못 읽으면 null */
    private Double scoreOf(Attempt a) {
        return reports.findById(a.getId()).map(r -> AdminStatsService.scoreOf(json, r.getReport())).orElse(null);
    }

    /** 별 합 ÷ 개수, 소수 한 자리(반올림). 개수가 0이면 null */
    private static Double average(long sum, long count) {
        if (count == 0) return null;
        return BigDecimal.valueOf(sum).divide(BigDecimal.valueOf(count), 1, RoundingMode.HALF_UP).doubleValue();
    }
}
