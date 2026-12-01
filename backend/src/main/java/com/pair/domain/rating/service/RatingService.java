package com.pair.domain.rating.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pair.domain.attempt.entity.Attempt;
import com.pair.domain.attempt.entity.AttemptReport;
import com.pair.domain.attempt.repository.AttemptReportRepository;
import com.pair.domain.attempt.repository.AttemptRepository;
import com.pair.domain.auth.entity.AuthAccount;
import com.pair.domain.auth.repository.AuthAccountRepository;
import com.pair.domain.rating.dto.AttemptRatingResponse;
import com.pair.domain.rating.dto.RatingRebuildResponse;
import com.pair.domain.rating.entity.RatingEvent;
import com.pair.domain.rating.entity.TaskRating;
import com.pair.domain.rating.entity.UserRating;
import com.pair.domain.rating.repository.RatingEventRepository;
import com.pair.domain.rating.repository.TaskRatingRepository;
import com.pair.domain.rating.repository.UserRatingRepository;
import com.pair.domain.stats.service.AdminStatsService;
import com.pair.global.config.RatingProperties;
import com.pair.global.security.CurrentUser;
import jakarta.persistence.EntityManager;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 자가진단 MMR (pAIr-docs 기획/자가진단_MMR_티어_기획안.md). 사용자는 과제를 상대로 Elo 로 겨룬다.
 * <ul>
 *   <li>반영: 사용자·과제마다 처음 시작한 자가진단 응시(복기 분기 제외, 지운 응시 포함) 하나. 일반 회원만.</li>
 *   <li>과제 MMR: 응시자 평균 MMR + 400·log10(1/평균 점수 − 1), 둘 다 베이지안 보정(§4.2).</li>
 *   <li>사용자 MMR: R + K·(S − E), K 는 반영 횟수·시즌 초반에 따라(§4.3).</li>
 *   <li>시즌: 채점 완료 시각으로 정하고, 새 시즌의 첫 반영 때 반쯤 초기화한다(§5.2).</li>
 * </ul>
 * 원장(rating_events)이 attempt_id 로 유일해 같은 응시는 한 번만 반영된다.
 */
@Service
public class RatingService {

    public enum Outcome { APPLIED, ALREADY, NOT_ELIGIBLE }

    private final RatingProperties props;
    private final UserRatingRepository users;
    private final TaskRatingRepository tasks;
    private final RatingEventRepository events;
    private final AttemptRepository attempts;
    private final AttemptReportRepository reports;
    private final AuthAccountRepository accounts;
    private final ObjectMapper json;
    private final EntityManager em;

    public RatingService(RatingProperties props, UserRatingRepository users, TaskRatingRepository tasks, RatingEventRepository events,
                         AttemptRepository attempts, AttemptReportRepository reports, AuthAccountRepository accounts,
                         ObjectMapper json, EntityManager em) {
        this.props = props;
        this.users = users;
        this.tasks = tasks;
        this.events = events;
        this.attempts = attempts;
        this.reports = reports;
        this.accounts = accounts;
        this.json = json;
        this.em = em;
    }

    /** 채점이 끝난 응시를 MMR 에 반영한다. 첫 응시가 아니거나 대상이 아니면 아무것도 하지 않는다 */
    @Transactional
    public Outcome applyScored(long attemptId) {
        if (events.existsByAttemptId(attemptId)) return Outcome.ALREADY;
        Attempt a = attempts.findById(attemptId).orElse(null);
        if (a == null || a.getMode() != Attempt.Mode.SELF || a.getUserId() == null || a.getForkedFromCheckpointId() != null) {
            return Outcome.NOT_ELIGIBLE;
        }
        if (!isRegularUser(accounts.findById(a.getUserId()).orElse(null))) return Outcome.NOT_ELIGIBLE;
        List<Long> first = attempts.findSelfAttemptIdsInStartOrder(a.getUserId(), a.getTaskId(), PageRequest.of(0, 1));
        if (first.isEmpty() || !first.getFirst().equals(a.getId())) return Outcome.NOT_ELIGIBLE;
        AttemptReport r = reports.findById(attemptId).orElse(null);
        Double score = r == null ? null : AdminStatsService.scoreOf(json, r.getReport());
        if (score == null) return Outcome.NOT_ELIGIBLE;
        apply(a.getId(), a.getUserId(), a.getTaskId(), score, r.getUpdatedAt());
        return Outcome.APPLIED;
    }

    /**
     * MMR 을 모두 지우고 기존 응시 기록으로 처음부터 다시 계산한다(수치 보정·규칙 변경 뒤, 관리자).
     * 순서는 채점 완료 시각, 같으면 응시 ID 라 누가 언제 돌려도 같다.
     */
    @Transactional
    public RatingRebuildResponse rebuild() {
        events.deleteAllInBatch();
        users.deleteAllInBatch();
        tasks.deleteAllInBatch();
        em.flush();
        em.clear();

        // 사용자·과제마다 처음 시작한 응시만
        Set<String> seen = new HashSet<>();
        List<AttemptRepository.SelfStart> firsts = new ArrayList<>();
        for (AttemptRepository.SelfStart s : attempts.findSelfStartsInOrder()) {
            if (seen.add(s.getUserId() + ":" + s.getTaskId())) firsts.add(s);
        }
        Map<Long, AuthAccount> owners = new HashMap<>();
        accounts.findAllById(firsts.stream().map(AttemptRepository.SelfStart::getUserId).distinct().toList())
                .forEach(acc -> owners.put(acc.getId(), acc));
        Map<Long, AttemptReport> byAttempt = new HashMap<>();
        reports.findAllById(firsts.stream().map(AttemptRepository.SelfStart::getId).toList())
                .forEach(rep -> byAttempt.put(rep.getAttemptId(), rep));

        record Item(AttemptRepository.SelfStart start, double score, Instant scoredAt) {}
        List<Item> items = new ArrayList<>();
        for (AttemptRepository.SelfStart s : firsts) {
            if (!isRegularUser(owners.get(s.getUserId()))) continue;
            AttemptReport rep = byAttempt.get(s.getId());
            Double score = rep == null ? null : AdminStatsService.scoreOf(json, rep.getReport());
            if (score != null) items.add(new Item(s, score, rep.getUpdatedAt()));
        }
        items.sort(Comparator.comparing(Item::scoredAt).thenComparing(i -> i.start().getId()));
        for (Item i : items) apply(i.start().getId(), i.start().getUserId(), i.start().getTaskId(), i.score(), i.scoredAt());
        return new RatingRebuildResponse(items.size(),
                (int) items.stream().map(i -> i.start().getUserId()).distinct().count(),
                (int) items.stream().map(i -> i.start().getTaskId()).distinct().count());
    }

    private void apply(Long attemptId, Long userId, Long taskId, double score, Instant scoredAt) {
        Instant now = Instant.now();
        int season = seasonOf(scoredAt);
        UserRating user = users.lockById(userId)
                .orElseGet(() -> users.saveAndFlush(new UserRating(userId, props.initial(), season, now)));
        if (season > user.getSeasonId()) {
            user.enterSeason(season, resetMmr(user.getMmr(), season - user.getSeasonId()));
        }
        double mu = globalMean();
        TaskRating task = tasks.lockById(taskId)
                .orElseGet(() -> tasks.saveAndFlush(new TaskRating(taskId, taskRating(0, 0, 0, mu), now)));

        double before = user.getMmr();
        double taskBefore = task.getRating();
        double expected = expected(before, taskBefore);
        double k = k(user.getRatedCount(), user.getSeasonRatedCount());
        double after = before + k * (score / 100.0 - expected);
        user.apply(after, now);
        double newTaskRating = taskRating(task.getScoredCount() + 1, task.getScoreSum() + score, task.getTakerMmrSum() + before, mu);
        task.add(score, before, newTaskRating, now);
        events.save(new RatingEvent(attemptId, RatingEvent.Type.FIRST_ATTEMPT, userId, taskId, Math.max(season, user.getSeasonId()),
                score, expected, k, before, after, taskBefore, scoredAt, now));
    }

    /** 응시 하나의 MMR 변화(리포트 화면). 반영되지 않았으면 왜 아닌지 */
    @Transactional(readOnly = true)
    public AttemptRatingResponse change(long attemptId) {
        int needed = props.placementCount();
        RatingEvent e = events.findByAttemptId(attemptId).orElse(null);
        if (e != null) {
            List<RatingEvent> mine = events.findByUserIdOrderByScoredAtAscIdAsc(e.getUserId());
            int order = 0;
            for (int i = 0; i < mine.size(); i++) if (mine.get(i).getAttemptId().equals(attemptId)) order = i + 1;
            int before = (int) Math.round(e.getUserMmrBefore());
            int after = (int) Math.round(e.getUserMmrAfter());
            return new AttemptRatingResponse("APPLIED", e.getScore(),
                    Math.round(e.getExpected() * 1000) / 10.0, before, after, after - before, e.getK(), order, needed, e.getSeasonId());
        }
        Attempt a = attempts.findById(attemptId).orElse(null);
        if (a == null || a.getMode() != Attempt.Mode.SELF || a.getUserId() == null
                || !isRegularUser(accounts.findById(a.getUserId()).orElse(null))) {
            return AttemptRatingResponse.of("NOT_RATED", needed);
        }
        if (a.getForkedFromCheckpointId() != null) return AttemptRatingResponse.of("REVIEW", needed);
        List<Long> first = attempts.findSelfAttemptIdsInStartOrder(a.getUserId(), a.getTaskId(), PageRequest.of(0, 1));
        if (!first.isEmpty() && !first.getFirst().equals(a.getId())) return AttemptRatingResponse.of("RETAKE", needed);
        return AttemptRatingResponse.of("PENDING", needed);
    }

    // ── 시즌·표시 (랭킹 화면) ─────────────

    /** 지금 시즌 번호 */
    public int currentSeason() {
        return seasonOf(Instant.now());
    }

    /** 시즌 시작 시각. 시즌 0(시즌 1 이전)은 없음 */
    public Instant seasonStartsAt(int season) {
        return season <= 0 ? null : props.seasonStart().plus(Duration.ofDays((long) (season - 1) * props.seasonDays()));
    }

    /** 시즌이 끝나는 시각(다음 시즌 시작) */
    public Instant seasonEndsAt(int season) {
        return season <= 0 ? props.seasonStart() : seasonStartsAt(season).plus(Duration.ofDays(props.seasonDays()));
    }

    /** 지금 보여 줄 MMR: 마지막 반영 뒤 시즌이 바뀌었으면 반쯤 초기화한 값(저장값은 다음 반영 때 바뀐다) */
    public double displayMmr(double mmr, int lastSeason, int current) {
        return current > lastSeason ? resetMmr(mmr, current - lastSeason) : mmr;
    }

    public int placementCount() {
        return props.placementCount();
    }

    /** 처음 MMR(반영된 응시가 없는 사람) */
    public double initialMmr() {
        return props.initial();
    }

    /** 응시자가 아직 없는 과제의 MMR(전체 평균으로 보정한 값) */
    public double defaultTaskRating() {
        return taskRating(0, 0, 0, globalMean());
    }

    /** 과제 추천 목표 기대 점수(0~1) */
    public double recommendTarget() {
        return props.recommendTarget();
    }

    /** 기대 점수(0~1): 내 MMR 로 이 과제 MMR 에서 받을 점수 */
    public double expectedScore(double userMmr, double taskRating) {
        return expected(userMmr, taskRating);
    }

    /** 티어별 시즌 보상 크레딧(설정값) */
    public java.util.Map<String, Integer> tierRewards() {
        return props.tierRewards();
    }

    // ── 계산 (단위 테스트용으로 패키지 공개) ─────────────

    /** 기대 점수 E = 1 / (1 + 10^((과제 − 사용자) / 400)) */
    static double expected(double userMmr, double taskRating) {
        return 1.0 / (1.0 + Math.pow(10, (taskRating - userMmr) / 400.0));
    }

    /** 반영 횟수에 따른 K. 배치 중이 아니면 시즌 첫 몇 번은 시즌 초반 K 와 비교해 큰 쪽 */
    double k(int ratedCount, int seasonRatedCount) {
        if (ratedCount < props.placementCount()) return props.kPlacement();
        double base = ratedCount < props.midUntil() ? props.kMid() : props.kLate();
        return seasonRatedCount < props.seasonBoostCount() ? Math.max(base, props.seasonBoostK()) : base;
    }

    /**
     * 과제 MMR: 보정 응시자 MMR + 400·log10(1/보정 평균 − 1).
     * @param n 첫 응시 수, scoreSum 0~100 점수 합, takerSum 응시자 MMR 합, mu 전체 평균(0~100)
     */
    double taskRating(int n, double scoreSum, double takerSum, double mu) {
        double m = props.priorWeight();
        double weight = n + m;
        double avg = weight == 0 ? mu / 100.0 : (scoreSum + m * mu) / weight / 100.0;
        double clamp = props.scoreClamp();
        avg = Math.min(1 - clamp, Math.max(clamp, avg));
        double takers = weight == 0 ? props.initial() : (takerSum + m * props.initial()) / weight;
        return takers + 400.0 * Math.log10(1.0 / avg - 1.0);
    }

    /** 반쯤 초기화(시즌을 여러 개 건너뛰었으면 그만큼 거듭한다) */
    double resetMmr(double mmr, int seasonsPassed) {
        return props.initial() + (mmr - props.initial()) * Math.pow(props.resetFactor(), seasonsPassed);
    }

    /** 시즌 번호: 시즌 1 시작 전은 0, 이후 seasonDays 마다 1씩 */
    int seasonOf(Instant at) {
        if (at.isBefore(props.seasonStart())) return 0;
        return (int) (Duration.between(props.seasonStart(), at).toDays() / props.seasonDays()) + 1;
    }

    /** 지금까지 모든 과제 첫 응시의 평균 점수. 없으면 설정값 */
    private double globalMean() {
        TaskRatingRepository.Totals t = tasks.totals();
        return t == null || t.getCount() == null || t.getCount() == 0 || t.getSum() == null
                ? props.priorMean() : t.getSum() / t.getCount();
    }

    /** MMR 은 일반 회원만(관리자·기업 계정 제외). 탈퇴한 회원의 지난 기록은 과제 평균 때문에 그대로 계산한다 */
    private static boolean isRegularUser(AuthAccount account) {
        return account != null && account.getRole() == CurrentUser.Role.USER;
    }
}
