package com.pair.domain.report.service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pair.domain.attempt.dto.AttemptStateDto;
import com.pair.domain.attempt.entity.Attempt;
import com.pair.domain.attempt.repository.AttemptRepository;
import com.pair.domain.attempt.repository.AttemptReportRepository;
import com.pair.domain.rating.dto.AttemptRatingResponse;
import com.pair.domain.rating.service.RankingService;
import com.pair.domain.rating.service.RatingService;
import com.pair.domain.report.dto.CoachingResponse;
import com.pair.domain.report.service.CoachingPickService.Score;
import com.pair.domain.report.service.CoachingPickService.TaskCandidate;
import com.pair.domain.task.entity.Task;
import com.pair.domain.task.repository.TaskRepository;
import com.pair.domain.task.service.TaskCatalogService;

/**
 * 자가진단 리포트의 coaching 칸(응시자 본인용)을 만든다. 점수, 감점, 과제, 평점은 읽을 때 계산하고,
 * 문장(한 것/왜 중요/다음엔, 키울 이유, 연습)은 채점 때 저장해 둔 report.coachingText 에서 꺼낸다(없으면 null).
 */
@Service
@Slf4j
@RequiredArgsConstructor
public class ReportCoachingService {

    private static final int HISTORY_SIZE = 5;

    private final AttemptRepository attempts;
    private final TaskRepository tasks;
    private final AttemptReportRepository reportRows;
    private final RatingService ratings;
    private final RankingService rankings;
    private final CoachingPickService picker;
    private final ObjectMapper json;

    /** 자가진단 응시가 아니거나 채점이 안 끝났으면 null. 계산이 실패해도 리포트를 막지 않고 null */
    public CoachingResponse coaching(long attemptId, JsonNode report) {
        try {
            Attempt a = attempts.findById(attemptId).orElse(null);
            if (a == null || a.getMode() != Attempt.Mode.SELF || a.getUserId() == null || report == null || !report.path("items").isArray()) {
                return null;
            }
            return build(a, report);
        } catch (RuntimeException e) {
            log.warn("코칭 칸을 만들지 못해 비웁니다 attempt={}: {}", attemptId, e.toString());
            return null;
        }
    }

    private CoachingResponse build(Attempt a, JsonNode report) {
        List<Score> current = new ArrayList<>();
        for (JsonNode it : report.path("items")) current.add(new Score(it.path("key").asText(), it.path("score").asInt(), it.path("max").asInt()));
        JsonNode text = report.path("coachingText");

        List<Attempt> mine = attempts.findByUserIdAndModeOrderByStartedAtDesc(a.getUserId(), Attempt.Mode.SELF);
        List<Attempt> recent = recentDone(mine, a);
        Map<Long, JsonNode> recentReports = reportsOf(recent);
        List<CoachingResponse.History> history = history(recent, recentReports);
        Map<String, Integer> repeats = repeats(recentReports);

        List<CoachingResponse.Grow> grow = new ArrayList<>();
        List<TaskCandidate> candidates = candidates(mine);
        for (String key : picker.pickGrow(current, repeats)) {
            JsonNode t = text.path(key);
            List<String> practice = null;
            if (t.path("practice").isArray()) {
                practice = new ArrayList<>();
                for (JsonNode p : t.path("practice")) practice.add(p.asText());
            }
            List<CoachingResponse.TaskRef> refs = picker.pickTasks(key, candidates).stream()
                    .map(c -> new CoachingResponse.TaskRef(c.code(), c.title(), c.track(), c.minutes(), c.origin())).toList();
            grow.add(new CoachingResponse.Grow(key, textOrNull(t, "reason"), practice, refs));
        }

        List<CoachingResponse.Item> items = null;
        if (text.isObject() && !text.isEmpty()) {
            items = new ArrayList<>();
            for (Score s : current) {
                JsonNode t = text.path(s.key());
                if (t.isObject()) items.add(new CoachingResponse.Item(s.key(), textOrNull(t, "did"), textOrNull(t, "why"), textOrNull(t, "next")));
            }
        }
        return new CoachingResponse(grow, items, rating(a.getId()), history);
    }

    private static String textOrNull(JsonNode n, String field) {
        JsonNode v = n.path(field);
        return v.isTextual() && !v.asText().isBlank() ? v.asText() : null;
    }

    /**
     * 보고 있는 응시보다 먼저 끝난, 이 사용자의 채점 끝난 자가진단 응시를 최신순으로 HISTORY_SIZE 개.
     * 보고 있는 응시 자신과 그 뒤에 친 응시는 뺀다(넣으면 최신 리포트가 자기 자신과 비교되고, 예전 리포트가 나중 응시와 비교된다)
     */
    static List<Attempt> recentDone(List<Attempt> mine, Attempt viewing) {
        Instant viewingEnd = finishedAt(viewing);
        return mine.stream()
                .filter(x -> x.getDeletedAt() == null && x.getStatus() == AttemptStateDto.Status.DONE)
                .filter(x -> !x.getId().equals(viewing.getId()))
                .filter(x -> {
                    Instant end = finishedAt(x);
                    return end != null && viewingEnd != null && end.isBefore(viewingEnd);
                })
                .limit(HISTORY_SIZE).toList();
    }

    /** 응시가 끝난 시각: 후속 질문까지 끝났으면 그 시각, 아니면 제출 시각, 둘 다 없으면 시작 시각 */
    private static Instant finishedAt(Attempt x) {
        if (x.getFollowupsDoneAt() != null) return x.getFollowupsDoneAt();
        return x.getSubmittedAt() != null ? x.getSubmittedAt() : x.getStartedAt();
    }

    private List<CoachingResponse.History> history(List<Attempt> recent, Map<Long, JsonNode> reports) {
        Map<Long, Task> taskById = new HashMap<>();
        tasks.findAllById(recent.stream().map(Attempt::getTaskId).distinct().toList()).forEach(t -> taskById.put(t.getId(), t));
        List<CoachingResponse.History> out = new ArrayList<>();
        for (Attempt x : recent) {
            JsonNode node = reports.get(x.getId());
            if (node == null) continue;
            Map<String, Integer> byKey = new LinkedHashMap<>();
            for (JsonNode it : node.path("items")) byKey.put(it.path("key").asText(), it.path("score").asInt());
            Task t = taskById.get(x.getTaskId());
            out.add(new CoachingResponse.History(String.valueOf(x.getId()), t == null ? null : t.getTitle(),
                    x.getFollowupsDoneAt() != null ? x.getFollowupsDoneAt() : x.getSubmittedAt(), byKey));
        }
        return out;
    }

    /** 역량 key → 지난 응시들(recentDone, 이번 응시와 이후 응시는 이미 빠짐) 중 그 역량에서 감점이 있었던 응시 수 */
    private static Map<String, Integer> repeats(Map<Long, JsonNode> reports) {
        Map<String, Integer> out = new HashMap<>();
        reports.values().forEach(report -> {
            for (JsonNode it : report.path("items")) {
                for (JsonNode c : it.path("checks")) {
                    if (c.path("deducted").asInt() > 0) {
                        out.merge(it.path("key").asText(), 1, Integer::sum);
                        break;
                    }
                }
            }
        });
        return out;
    }

    /** 최근 응시의 저장된 리포트(점수와 체크)를 쿼리 한 번으로 읽는다. 응시마다 읽으면 리포트를 볼 때마다 쿼리가 응시 수만큼 늘어난다 */
    private Map<Long, JsonNode> reportsOf(List<Attempt> recent) {
        Map<Long, JsonNode> out = new LinkedHashMap<>();
        Map<Long, String> stored = new HashMap<>();
        reportRows.findAllById(recent.stream().map(Attempt::getId).toList()).forEach(r -> stored.put(r.getAttemptId(), r.getReport()));
        for (Attempt x : recent) {
            try {
                String raw = stored.get(x.getId());
                JsonNode r = raw == null ? null : json.readTree(raw);
                if (r != null && r.path("items").isArray()) out.put(x.getId(), r);
            } catch (java.io.IOException e) {
                log.warn("저장된 리포트를 읽지 못해 비교에서 뺍니다 attempt={}", x.getId());
            }
        }
        return out;
    }

    /** 공개 자가진단 기준 과제(언어판 제외) 중 후보. solved: 이 사용자가 어느 언어로든 푼 과제 */
    private List<TaskCandidate> candidates(List<Attempt> mine) {
        List<Task> open = tasks.findByUsageAndStatusInOrderByIdAsc(Task.Usage.SELF, List.of(Task.Status.OPEN)).stream()
                .filter(t -> t.getBaseTaskId() == null).toList();
        if (open.isEmpty()) return List.of();
        Map<Long, Long> baseOf = new HashMap<>();
        tasks.findByBaseTaskIdNotNull().forEach(t -> baseOf.put(t.getId(), t.getBaseTaskId()));
        Set<Long> solved = new HashSet<>();
        mine.forEach(x -> solved.add(baseOf.getOrDefault(x.getTaskId(), x.getTaskId())));
        Map<Long, Task> parents = new HashMap<>();
        tasks.findAllById(open.stream().map(Task::getParentTaskId).filter(java.util.Objects::nonNull).distinct().toList())
                .forEach(t -> parents.put(t.getId(), t));
        return open.stream().map(t -> new TaskCandidate(t.getId(), t.getCode(), t.getTitle(), t.getTrack().toLowerCase(), t.getTimeLimitMin(),
                TaskCatalogService.originOf(t, t.getParentTaskId() == null ? null : parents.get(t.getParentTaskId())),
                competenciesOf(t), solved.contains(t.getId()))).toList();
    }

    private List<String> competenciesOf(Task t) {
        if (t.getSettings() == null) return List.of();
        try {
            List<String> out = new ArrayList<>();
            JsonNode arr = json.readTree(t.getSettings()).get("competencies");
            if (arr != null && arr.isArray()) for (JsonNode n : arr) if (n.isTextual()) out.add(n.asText());
            return out;
        } catch (Exception e) {
            return List.of();
        }
    }

    /** 이번 응시로 바뀐 평점과 티어. 반영되지 않은 응시(재응시, 복기, 아직 반영 전)는 null. 티어는 배치가 끝난 뒤부터 */
    private CoachingResponse.Rating rating(Long attemptId) {
        AttemptRatingResponse r = ratings.change(attemptId);
        if (!"APPLIED".equals(r.status()) || r.before() == null || r.after() == null) return null;
        int order = r.placementCount() == null ? 0 : r.placementCount();
        String tier = order >= r.placementNeeded() ? rankings.tierFor(r.after()) : null;
        String tierBefore = order - 1 >= r.placementNeeded() ? rankings.tierFor(r.before()) : null;
        return new CoachingResponse.Rating(r.before(), r.after(), tier, tierBefore);
    }
}
