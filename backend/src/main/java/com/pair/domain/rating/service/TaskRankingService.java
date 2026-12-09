package com.pair.domain.rating.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pair.domain.attempt.repository.AttemptReportRepository;
import com.pair.domain.rating.dto.RankingResponse;
import com.pair.domain.rating.dto.TaskRankingResponse;
import com.pair.domain.stats.service.AdminStatsService;
import com.pair.domain.task.entity.Task;
import com.pair.domain.task.repository.TaskRepository;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import com.pair.domain.rating.exception.SeasonNotFoundException;
import com.pair.global.error.NotFoundException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 과제별 최고점 랭킹 (pAIr-docs 기획/자가진단_과제별_랭킹_기획안.md 1안, MMR 과 함께 둔다).
 * <ul>
 *   <li>그 과제의 자가진단 응시 중 <b>이번 시즌에 채점된 것</b>(채점 완료 시각 기준, MMR 시즌과 같음). 재응시·복기 분기 모두 포함.</li>
 *   <li>사람마다 최고 점수 하나. 같은 최고점이면 최근 것이 기록 갱신일. 순위는 점수만으로, 동점은 공동 순위.</li>
 *   <li>목록은 랭킹 공개 동의 + 닉네임 있는 일반 회원. 티어는 없고 순위·상위 % 만(MMR 티어와 헷갈리지 않게).</li>
 * </ul>
 * 지금은 리포트에서 바로 계산한다. 응시가 많아지면 집계 테이블로 옮긴다.
 */
@Service
@RequiredArgsConstructor
public class TaskRankingService {

    private static final int MAX_SIZE = 100;

    private final TaskRepository tasks;
    private final AttemptReportRepository reports;
    private final RatingService ratings;
    private final ObjectMapper json;

    /** 한 사람의 이번 시즌 기록 */
    record Best(long userId, String nickname, boolean rankingPublic, double best, Instant achievedAt, int attempts, int reviews) {
        boolean listed() { return rankingPublic && nickname != null; }
    }

    @Transactional(readOnly = true)
    public TaskRankingResponse page(String taskCode, Long userId, Integer seasonParam, int page, int size) {
        // 언어판으로 물으면 기준 과제의 랭킹(언어를 합친 것)을 준다
        Task task = tasks.findByCode(taskCode)
                .map(t -> t.getBaseTaskId() == null ? t : tasks.findById(t.getBaseTaskId()).orElseThrow())
                .filter(t -> t.getUsage() == Task.Usage.SELF && t.getStatus() != Task.Status.HIDDEN)
                .orElseThrow(() -> new NotFoundException("TASK_NOT_FOUND", "없는 과제입니다."));
        int current = ratings.currentSeason();
        int season = seasonParam == null ? current : seasonParam;
        if (season < 0 || season > current) throw new SeasonNotFoundException("없는 시즌입니다.");
        Instant from = season == 0 ? Instant.EPOCH : ratings.seasonStartsAt(season);
        Instant to = ratings.seasonEndsAt(season);

        List<Best> bests = bests(reports.findTaskReports(task.getId(), from, to));
        List<Best> listed = bests.stream().filter(Best::listed)
                .sorted(Comparator.comparingDouble(Best::best).reversed()
                        .thenComparing(Best::achievedAt, Comparator.reverseOrder())
                        .thenComparingLong(Best::userId))
                .toList();
        List<Integer> ranks = ranks(listed);

        int safeSize = Math.clamp(size, 1, MAX_SIZE);
        int start = Math.max(0, page) * safeSize;
        List<TaskRankingResponse.Entry> entries = new ArrayList<>();
        for (int i = start; i < Math.min(listed.size(), start + safeSize); i++) {
            Best b = listed.get(i);
            entries.add(new TaskRankingResponse.Entry(ranks.get(i), b.nickname(), b.best(), b.reviews(), b.achievedAt(),
                    userId != null && b.userId() == userId));
        }
        Best mine = userId == null ? null : bests.stream().filter(b -> b.userId() == userId).findFirst().orElse(null);
        TaskRankingResponse.Me me = null;
        if (mine != null) {
            Integer rank = null;
            for (int i = 0; i < listed.size(); i++) if (listed.get(i).userId() == userId) rank = ranks.get(i);
            long higher = listed.stream().filter(b -> b.best() > mine.best() && b.userId() != mine.userId()).count();
            int n = listed.size() + (mine.listed() ? 0 : 1);
            me = new TaskRankingResponse.Me(mine.best(), mine.attempts(), mine.reviews(), mine.achievedAt(), mine.rankingPublic(),
                    rank, Math.round((higher + 1) * 1000.0 / n) / 10.0);
        }
        return new TaskRankingResponse(task.getCode(), task.getTitle(),
                new RankingResponse.Season(season, ratings.seasonStartsAt(season), to), listed.size(), me, entries,
                Math.max(0, page), safeSize, listed.size(), (int) Math.ceil(listed.size() / (double) safeSize));
    }

    /** 리포트 줄 → 사람마다 최고점(같으면 최근), 응시 수, 복기 수. 점수 없는(구버전) 리포트는 뺀다 */
    private List<Best> bests(List<AttemptReportRepository.TaskReportRow> rows) {
        Map<Long, Best> byUser = new HashMap<>();
        for (AttemptReportRepository.TaskReportRow r : rows) {
            Double score = AdminStatsService.scoreOf(json, r.getReport());
            if (score == null) continue;
            double s = Math.round(score * 10) / 10.0;
            int review = r.getForkedFrom() != null ? 1 : 0;
            byUser.merge(r.getUserId(), new Best(r.getUserId(), r.getNickname(), r.getRankingPublic(), s, r.getScoredAt(), 1, review),
                    (a, b) -> {
                        boolean takeB = b.best() > a.best() || (b.best() == a.best() && b.achievedAt().isAfter(a.achievedAt()));
                        Best top = takeB ? b : a;
                        return new Best(a.userId(), a.nickname(), a.rankingPublic(), top.best(), top.achievedAt(),
                                a.attempts() + b.attempts(), a.reviews() + b.reviews());
                    });
        }
        return new ArrayList<>(byUser.values());
    }

    /** 점수만으로 공동 순위: 100, 90, 90, 80 → 1, 2, 2, 4 */
    static List<Integer> ranks(List<Best> sortedDesc) {
        List<Integer> out = new ArrayList<>(sortedDesc.size());
        for (int i = 0; i < sortedDesc.size(); i++) {
            boolean tie = i > 0 && sortedDesc.get(i).best() == sortedDesc.get(i - 1).best();
            out.add(tie ? out.get(i - 1) : i + 1);
        }
        return out;
    }
}
