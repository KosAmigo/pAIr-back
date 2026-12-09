package com.pair.domain.task.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pair.domain.rating.entity.TaskRating;
import com.pair.domain.rating.repository.TaskRatingRepository;
import com.pair.domain.rating.service.RankingService;
import com.pair.domain.rating.service.RatingService;

import com.pair.domain.task.dto.TaskDefDto;
import com.pair.domain.task.entity.Task;
import com.pair.domain.task.exception.TaskLanguageNotFoundException;
import com.pair.domain.task.exception.TaskNotFoundException;
import com.pair.domain.task.repository.TaskRepository;
import com.pair.domain.taskstar.service.TaskStarService;
import com.pair.domain.task.repository.TaskDefRepository;
import com.pair.infra.sandbox.SourceLanguage;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** 실전 복사본(order-deadlock-live)은 내용 행이 없어 원본(parent) code 로 내용을 찾는다. */
@Component
@RequiredArgsConstructor
public class TaskCatalogService {

    private final TaskRepository records;
    private final TaskDefRepository definitions;

    private final TaskRatingRepository ratings;
    private final TaskStarService taskStars;
    private final RatingService ratingService;
    private final RankingService rankings;
    private final ObjectMapper json;

    @Transactional(readOnly = true)
    public Task require(String code) {
        return records.findByCode(code).orElseThrow(() -> new TaskNotFoundException(code));
    }

    @Transactional(readOnly = true)
    public Task require(Long id) {
        return records.findById(id).orElseThrow(() -> new TaskNotFoundException(String.valueOf(id)));
    }

    /** 복사본이면 원본 code */
    @Transactional(readOnly = true)
    public String definitionCode(Task t) {
        if (definitions.has(t.getCode()) || t.getParentTaskId() == null) return t.getCode();
        return require(t.getParentTaskId()).getCode();
    }

    /** language 가 있으면 그 언어판의 내용 code(묶음에 없으면 TaskLanguageNotFoundException). null 이면 definitionCode 와 같다 */
    @Transactional(readOnly = true)
    public String definitionCode(Task t, String language) {
        String code = definitionCode(t);
        if (language == null) return code;
        return allVariants(code).stream().filter(v -> v.language().equals(language)).map(Variant::id).findFirst()
                .orElseThrow(() -> new TaskLanguageNotFoundException(language));
    }

    @Transactional(readOnly = true)
    public TaskDefDto definition(String code) {
        return definitions.get(definitionCode(require(code)));
    }

    /**
     * people: 응시하고 채점까지 받은 사람 수(사람마다 첫 응시 하나), averageScore: 그 평균 점수(0~100, 소수 한 자리, 없으면 null).
     * averageStars: 응시자가 준 별점 평균(1~5, 소수 한 자리). 별점이 TaskStarService.MIN_COUNT_FOR_CARD 개 미만이면 null, starCount: 별점 수.
     * 과제 MMR 은 보여 주지 않는다.
     * ratedCount: 언어판을 합친 기준 과제의 첫 응시 수(people 과 같다). tier: 과제 MMR 을 이번 시즌 사람 기준선에 댄 티어 이름(Tier),
     * ratedCount 가 pair.rating.task-tier-min-rated 미만이거나 기준선이 없으면 null("배치 중").
     * variants: 언어를 골라 풀 수 있는 과제만 채운다(기준 과제 포함, 응시 가능한 것). 아니면 빈 목록.
     */
    public record Summary(String id, String type, String title, int minutes, Task.Status status, int people, Double averageScore,
            Double averageStars, int starCount, List<Variant> variants, String origin, List<String> competencies,
            String tier, int ratedCount) {}

    /** 언어판 하나. id 는 이 언어로 시작할 때 쓰는 과제 code, language 는 java | python | cpp */
    public record Variant(String id, String language) {}

    /**
     * 응시자에게 보이는 자가진단 과제 목록: 용도 SELF, 상태 OPEN(응시 가능)과 CLOSED(목록에만 보임). HIDDEN(검수 대기)과 실전(LIVE) 과제는 뺀다.
     * track 이 있으면(dev | biz, 대소문자 무시) 그 직군만.
     */
    @Transactional(readOnly = true)
    public List<Summary> selfTasks(String track) {
        List<Task> visible = records.findByUsageAndStatusInOrderByIdAsc(Task.Usage.SELF, List.of(Task.Status.OPEN, Task.Status.CLOSED)).stream()
                .filter(t -> track == null || track.isBlank() || t.getTrack().equalsIgnoreCase(track))
                .toList();
        List<Task> list = visible.stream().filter(t -> t.getBaseTaskId() == null).toList();
        Map<Long, List<Task>> others = visible.stream()
                .filter(t -> t.getBaseTaskId() != null && t.getStatus() == Task.Status.OPEN)
                .collect(Collectors.groupingBy(Task::getBaseTaskId));
        // 과제마다 조회하지 않고 한 번에 읽는다
        java.util.Map<Long, TaskRating> stats = new java.util.HashMap<>();
        ratings.findAllById(list.stream().map(Task::getId).toList()).forEach(r -> stats.put(r.getTaskId(), r));
        Map<Long, TaskStarService.CardStars> starCards = taskStars.cards();
        Map<Long, Task> parents = records.findAllById(list.stream().map(Task::getParentTaskId).filter(java.util.Objects::nonNull).toList()).stream()
                .collect(Collectors.toMap(Task::getId, Function.identity()));
        Map<Long, String> tiers = tiers(list, stats);
        return list.stream().map(t -> {
            TaskRating r = stats.get(t.getId());
            TaskStarService.CardStars stars = starCards.get(t.getId());
            Double avg = r == null ? null : r.averageScore();
            return new Summary(t.getCode(), t.getTrack().toLowerCase(), t.getTitle(), t.getTimeLimitMin(), t.getStatus(),
                    r == null ? 0 : r.getScoredCount(), avg == null ? null : Math.round(avg * 10) / 10.0,
                    stars == null ? null : stars.average(), stars == null ? 0 : stars.count(),
                    variants(t, others.getOrDefault(t.getId(), List.of())), originOf(t, parents.get(t.getParentTaskId())), competenciesOf(t),
                    tiers.get(t.getId()), r == null ? 0 : r.getScoredCount());
        }).toList();
    }

    /** 첫 응시가 충분한 과제만 과제 MMR(없으면 기본값)을 한 번에 티어로 바꾼다. 기준선 계산은 목록 전체에서 한 번 */
    private Map<Long, String> tiers(List<Task> list, Map<Long, TaskRating> stats) {
        int min = ratingService.taskTierMinRated();
        List<Task> rated = list.stream().filter(t -> stats.containsKey(t.getId()) && stats.get(t.getId()).getScoredCount() >= min).toList();
        if (rated.isEmpty()) return Map.of();
        List<String> names = rankings.tiersFor(rated.stream().map(t -> stats.get(t.getId()).getRating()).toList());
        Map<Long, String> out = new java.util.HashMap<>();
        for (int i = 0; i < rated.size(); i++) if (names.get(i) != null) out.put(rated.get(i).getId(), names.get(i));
        return out;
    }

    /** settings.competencies(과제 행에 이미 있어 따로 조회하지 않는다). 없거나 읽을 수 없으면 빈 목록 */
    public List<String> competenciesOf(Task t) {
        if (t.getSettings() == null) return List.of();
        try {
            List<String> out = new ArrayList<>();
            JsonNode arr = json.readTree(t.getSettings()).get("competencies");
            if (arr != null && arr.isArray()) for (JsonNode n : arr) if (n.isTextual()) out.add(n.asText());
            return out;
        } catch (JsonProcessingException e) {
            return List.of();
        }
    }

    /** 실전에서 은퇴해 옮긴 자가진단 복사본이면 "LIVE_RETIRED", 아니면 null. 복사본의 원본(parent)이 실전(LIVE)인지로 정한다 */
    public static String originOf(Task t, Task parent) {
        return t.getUsage() == Task.Usage.SELF && parent != null && parent.getUsage() == Task.Usage.LIVE ? TaskDefDto.LIVE_RETIRED : null;
    }

    private List<Variant> variants(Task base, List<Task> others) {
        if (others.isEmpty()) return List.of();
        return Stream.concat(Stream.of(base), others.stream()).map(this::variant).toList();
    }

    /** id 는 이 과제 자신의 code, 언어는 내용을 가진 원본(복사본이면 parent)의 파일로 정한다. 내용이 없으면 java 로 본다 */
    private Variant variant(Task t) {
        String content = definitionCode(t);
        String language = definitions.has(content)
                ? SourceLanguage.of(definitions.visibleFiles(content).keySet()).name().toLowerCase(Locale.ROOT)
                : SourceLanguage.JAVA.name().toLowerCase(Locale.ROOT);
        return new Variant(t.getCode(), language);
    }

    /** 기준 과제와 언어판의 언어(java|python|cpp), 기준 과제가 먼저 */
    List<String> languages(Task base, List<Task> others) {
        return Stream.concat(Stream.of(base), others.stream()).map(this::languageOf).toList();
    }

    /** 내용이 없는 과제(실전 복사본 등)는 파일이 없으니 java 로 본다 */
    public String languageOf(Task t) {
        return variant(t).language();
    }

    /** 상태(검수 대기 포함)와 관계없이 묶음의 모든 언어판. 기준 과제가 먼저, 언어판이 없으면 자기 하나 */
    @Transactional(readOnly = true)
    public List<Variant> allVariants(String code) {
        Task base = require(require(code).groupId());
        return Stream.concat(Stream.of(base), records.findByBaseTaskId(base.getId()).stream()).map(this::variant).toList();
    }

    /** 응시자에게 보여 줄 과제 상세. 목록에 나오지 않는 과제(실전 복사본, 검수 대기)는 없는 과제로 본다 */
    @Transactional(readOnly = true)
    public TaskDefDto publicSelfDefinition(String code) {
        Task t = require(code);
        if (t.getUsage() != Task.Usage.SELF || t.getStatus() == Task.Status.HIDDEN) {
            throw new TaskNotFoundException(code);
        }
        Task parent = t.getParentTaskId() == null ? null : require(t.getParentTaskId());
        String origin = originOf(t, parent);
        return origin == null ? definition(code) : definition(code).forCopy(code, origin);
    }

    /** 순서 유지. 없는 code 면 TaskNotFoundException */
    @Transactional(readOnly = true)
    public List<Task> requireAll(List<String> codes) {
        Map<String, Task> byCode = records.findByCodeIn(codes).stream()
                .collect(Collectors.toMap(Task::getCode, Function.identity()));
        List<Task> out = new ArrayList<>();
        for (String c : codes) {
            Task t = byCode.get(c);
            if (t == null) throw new TaskNotFoundException(c);
            out.add(t);
        }
        return out;
    }

    @Transactional(readOnly = true)
    public Map<Long, String> codes(Collection<Long> ids) {
        if (ids.isEmpty()) return Map.of();
        return records.findAllById(ids).stream().collect(Collectors.toMap(Task::getId, Task::getCode));
    }

    @Transactional(readOnly = true)
    public List<String> codesInOrder(List<Long> ids) {
        Map<Long, String> m = codes(ids);
        return ids.stream().map(m::get).toList();
    }
}
