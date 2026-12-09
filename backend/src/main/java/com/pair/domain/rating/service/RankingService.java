package com.pair.domain.rating.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pair.domain.rating.dto.RankingResponse;
import com.pair.domain.rating.entity.Tier;
import com.pair.domain.rating.entity.TierCutoff;
import com.pair.domain.rating.repository.TierCutoffRepository;
import com.pair.domain.rating.repository.UserRatingRepository;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * MMR 랭킹과 티어 (기획안 §5.1·§7).
 * <ul>
 *   <li>티어 모집단: 랭킹 공개 동의 + 닉네임 있음 + 배치 완료 + 이번 시즌 반영 1회 이상. 그 안의 상위 비율로 티어를 준다.</li>
 *   <li>경계값(티어별 최저 MMR)은 하루에 한 번 계산해 tier_cutoffs 에 남기고, 그 사이에는 저장값을 쓴다.
 *       첫 조회, 시즌이 바뀐 뒤, 관리자 다시 계산 뒤에는 새로 계산한다.</li>
 *   <li>목록: 공개 동의 + 닉네임 + 반영 1회 이상. 동점은 같은 순위(1, 2, 2, 4).</li>
 *   <li>MMR 은 시즌이 바뀐 뒤 아직 응시하지 않은 사람도 반쯤 초기화한 값으로 보여 준다.</li>
 * </ul>
 */
@Service
@RequiredArgsConstructor
public class RankingService {

    private static final Duration CUTOFF_TTL = Duration.ofDays(1);
    private static final int MAX_SIZE = 100;

    private final RatingService ratings;
    private final UserRatingRepository userRatings;
    private final TierCutoffRepository cutoffs;
    private final ObjectMapper json;

    /** 한 사람의 지금 상태 */
    record Row(long userId, String nickname, boolean rankingPublic, double mmr, int ratedCount, int seasonRatedCount) {
        boolean activeThisSeason() { return seasonRatedCount >= 1; }
        boolean listed() { return rankingPublic && nickname != null; }
    }

    @Transactional
    public RankingResponse page(Long userId, boolean regularUser, int page, int size) {
        int season = ratings.currentSeason();
        int placement = ratings.placementCount();
        List<Row> rows = rows(season);
        Map<Tier, Double> cut = cutoffs(season, rows, placement, false);
        List<Row> population = rows.stream().filter(r -> inPopulation(r, placement)).toList();

        List<Row> listed = rows.stream().filter(Row::listed)
                .sorted(Comparator.comparingDouble(Row::mmr).reversed().thenComparingLong(Row::userId)).toList();
        List<Integer> ranks = competitionRanks(listed);

        int safeSize = Math.clamp(size, 1, MAX_SIZE);
        int from = Math.max(0, page) * safeSize;
        List<RankingResponse.Entry> entries = new ArrayList<>();
        for (int i = from; i < Math.min(listed.size(), from + safeSize); i++) {
            Row r = listed.get(i);
            String status = status(r, placement);
            entries.add(new RankingResponse.Entry(ranks.get(i), r.nickname(),
                    "RANKED".equals(status) ? tierOf(r.mmr(), cut, population.size()) : null,
                    status, (int) Math.round(r.mmr()), r.ratedCount(), userId != null && r.userId() == userId));
        }
        int totalPages = (int) Math.ceil(listed.size() / (double) safeSize);
        return new RankingResponse(
                new RankingResponse.Season(season, ratings.seasonStartsAt(season), ratings.seasonEndsAt(season)),
                population.size(), regularUser ? me(userId, rows, listed, ranks, population, cut, placement) : null,
                entries, Math.max(0, page), safeSize, listed.size(), totalPages, ratings.tierRewards());
    }

    /** 이 MMR 이 지금 시즌에서 어느 티어인지(리포트의 티어 변화용). 티어를 정할 사람이 아직 없으면 null */
    @Transactional
    public String tierFor(double mmr) {
        int season = ratings.currentSeason();
        int placement = ratings.placementCount();
        List<Row> rows = rows(season);
        int population = (int) rows.stream().filter(r -> inPopulation(r, placement)).count();
        return tierOf(mmr, cutoffs(season, rows, placement, false), population);
    }

    /** tierFor 를 여러 MMR 에 한 번의 기준선 계산으로 적용한다(같은 순서, 기준선이 없으면 모두 null) */
    @Transactional
    public List<String> tiersFor(List<Double> mmrs) {
        if (mmrs.isEmpty()) return List.of();
        int season = ratings.currentSeason();
        int placement = ratings.placementCount();
        List<Row> rows = rows(season);
        int population = (int) rows.stream().filter(r -> inPopulation(r, placement)).count();
        Map<Tier, Double> cut = cutoffs(season, rows, placement, false);
        return mmrs.stream().map(m -> tierOf(m, cut, population)).toList();
    }

    /** 관리자 다시 계산 뒤처럼 MMR 이 크게 바뀌었을 때: 경계값을 지금 바로 다시 계산한다 */
    @Transactional
    public void refreshCutoffs() {
        int season = ratings.currentSeason();
        cutoffs(season, rows(season), ratings.placementCount(), true);
    }

    private RankingResponse.Me me(Long userId, List<Row> rows, List<Row> listed, List<Integer> ranks, List<Row> population,
                                  Map<Tier, Double> cut, int placement) {
        Row mine = rows.stream().filter(r -> r.userId() == userId).findFirst().orElse(null);
        if (mine == null) return new RankingResponse.Me(null, false, null, 0, placement, 0, "NONE", null, null, null);
        Integer rank = null;
        for (int i = 0; i < listed.size(); i++) if (listed.get(i).userId() == userId) rank = ranks.get(i);
        String tier = null;
        Double top = null;
        if (!population.isEmpty() && mine.ratedCount() >= placement) {
            tier = tierOf(mine.mmr(), cut, population.size());
            long higher = population.stream().filter(p -> p.mmr() > mine.mmr() && p.userId() != mine.userId()).count();
            int n = population.size() + (inPopulation(mine, placement) ? 0 : 1);
            top = Math.round((higher + 1) * 1000.0 / n) / 10.0;
        }
        return new RankingResponse.Me(mine.nickname(), mine.rankingPublic(), (int) Math.round(mine.mmr()), mine.ratedCount(), placement,
                mine.seasonRatedCount(), status(mine, placement), tier, top, rank);
    }

    private List<Row> rows(int season) {
        return userRatings.findRankRows().stream()
                .map(r -> new Row(r.getUserId(), r.getNickname(), r.getRankingPublic(),
                        ratings.displayMmr(r.getMmr(), r.getSeasonId(), season), r.getRatedCount(),
                        r.getSeasonId() == season ? r.getSeasonRatedCount() : 0))
                .toList();
    }

    private static boolean inPopulation(Row r, int placement) {
        return r.listed() && r.ratedCount() >= placement && r.activeThisSeason();
    }

    private static String status(Row r, int placement) {
        if (r.ratedCount() < placement) return "PLACEMENT";
        return r.activeThisSeason() ? "RANKED" : "INACTIVE";
    }

    /** 경계값: 저장값이 이번 시즌·하루 안이면 그대로, 아니면 새로 계산해 남긴다 */
    private Map<Tier, Double> cutoffs(int season, List<Row> rows, int placement, boolean force) {
        if (!force) {
            TierCutoff saved = cutoffs.findFirstBySeasonIdOrderByComputedAtDesc(season).orElse(null);
            if (saved != null && saved.getComputedAt().isAfter(Instant.now().minus(CUTOFF_TTL))) return parse(saved.getCutoffs());
        }
        List<Double> mmrs = rows.stream().filter(r -> inPopulation(r, placement)).map(Row::mmr)
                .sorted(Comparator.reverseOrder()).toList();
        Map<Tier, Double> cut = computeCutoffs(mmrs);
        try {
            Map<String, Double> out = new LinkedHashMap<>();
            cut.forEach((t, v) -> out.put(t.name(), v));
            cutoffs.save(new TierCutoff(season, mmrs.size(), json.writeValueAsString(out), Instant.now()));
        } catch (Exception e) {
            throw new IllegalStateException("티어 경계값을 저장하지 못했습니다.", e);
        }
        return cut;
    }

    /**
     * 내림차순 MMR 목록 → 티어별 최저 MMR. 각 사람의 상위 비율 = (나보다 높은 사람 수 + 1) / 전체.
     * 사람이 없는 티어는 넣지 않는다(억지로 채우지 않음).
     */
    static Map<Tier, Double> computeCutoffs(List<Double> sortedDesc) {
        Map<Tier, Double> cut = new EnumMap<>(Tier.class);
        int n = sortedDesc.size();
        int higher = 0;
        for (int i = 0; i < n; i++) {
            double mmr = sortedDesc.get(i);
            if (i > 0 && mmr < sortedDesc.get(i - 1)) higher = i;
            Tier t = Tier.ofTopFraction((higher + 1) / (double) n);
            cut.merge(t, mmr, Math::min);
        }
        return cut;
    }

    /** 경계값으로 티어를 정한다. 위에서부터 그 티어 최저 MMR 이상이면 그 티어, 어디에도 못 미치면 브론즈 */
    static String tierOf(double mmr, Map<Tier, Double> cut, int population) {
        if (population == 0 || cut.isEmpty()) return null;
        for (Tier t : Tier.values()) {
            Double min = cut.get(t);
            if (min != null && mmr >= min - 1e-9) return t.name();
        }
        return Tier.BRONZE.name();
    }

    /** 동점은 같은 순위: 1, 2, 2, 4 */
    static List<Integer> competitionRanks(List<Row> sortedDesc) {
        List<Integer> ranks = new ArrayList<>(sortedDesc.size());
        for (int i = 0; i < sortedDesc.size(); i++) {
            boolean tie = i > 0 && Math.round(sortedDesc.get(i).mmr()) == Math.round(sortedDesc.get(i - 1).mmr());
            ranks.add(tie ? ranks.get(i - 1) : i + 1);
        }
        return ranks;
    }

    private Map<Tier, Double> parse(String raw) {
        try {
            Map<String, Double> in = json.readValue(raw, new TypeReference<>() {});
            Map<Tier, Double> cut = new EnumMap<>(Tier.class);
            in.forEach((k, v) -> cut.put(Tier.valueOf(k), v));
            return cut;
        } catch (Exception e) {
            return Map.of();
        }
    }
}
