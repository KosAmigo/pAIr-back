package com.pair.domain.rating.service;

import com.pair.domain.auth.entity.AuthAccount;
import com.pair.domain.auth.repository.AuthAccountRepository;
import com.pair.domain.rating.dto.RankingResponse;
import com.pair.domain.rating.dto.SeasonRankingResponse;
import com.pair.domain.rating.dto.SeasonSummaryResponse;
import com.pair.domain.rating.entity.RatingEvent;
import com.pair.domain.rating.entity.SeasonResult;
import com.pair.domain.rating.entity.Tier;
import com.pair.domain.rating.repository.RatingEventRepository;
import com.pair.domain.rating.repository.SeasonResultRepository;
import com.pair.global.security.CurrentUser;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 시즌 결과 (기획안 §5.2): 시즌이 끝나면 사람마다 시즌 끝 MMR·티어·순위를 season_results 에 남기고, 지난 시즌 순위를 보여 준다.
 * <ul>
 *   <li>마감은 따로 도는 작업 없이, 지난 시즌 화면을 처음 열 때 끝난 시즌 중 아직 저장하지 않은 것을 저장한다.</li>
 *   <li>값은 원장(rating_events)에서 다시 만든다: 그 시즌에 반영된 응시가 있는 사람만, MMR 은 그 시즌 마지막 반영 뒤 값.</li>
 *   <li>티어·순위는 지금 랭킹과 같은 규칙(공개 동의 + 닉네임 + 배치 완료가 모집단). 공개 여부는 마감할 때의 설정을 쓴다.</li>
 *   <li>관리자 다시 계산으로 원장이 바뀌면 저장한 결과를 지우고 다음 조회 때 다시 만든다.</li>
 * </ul>
 */
@Service
public class SeasonResultService {

    private static final int MAX_SIZE = 100;

    private final RatingService ratings;
    private final RatingEventRepository events;
    private final SeasonResultRepository results;
    private final AuthAccountRepository accounts;
    private final com.pair.domain.credit.service.CreditService credits;

    public SeasonResultService(RatingService ratings, RatingEventRepository events, SeasonResultRepository results,
                               AuthAccountRepository accounts, com.pair.domain.credit.service.CreditService credits) {
        this.credits = credits;
        this.ratings = ratings;
        this.events = events;
        this.results = results;
        this.accounts = accounts;
    }

    /** 끝난 시즌 목록(최근 것부터). 아직 저장하지 않은 끝난 시즌이 있으면 먼저 저장한다 */
    @Transactional
    public List<SeasonSummaryResponse> seasons() {
        closeFinished();
        return results.countBySeason().stream()
                .map(c -> new SeasonSummaryResponse(c.getSeasonId(), ratings.seasonStartsAt(c.getSeasonId()),
                        ratings.seasonEndsAt(c.getSeasonId()), c.getParticipants()))
                .toList();
    }

    /** 끝난 시즌 하나의 최종 순위 */
    @Transactional
    public SeasonRankingResponse page(int season, Long userId, boolean regularUser, int page, int size) {
        closeFinished();
        List<SeasonResult> rows = results.findBySeason(season);
        if (rows.isEmpty()) throw new NoSuchElementException("끝난 시즌의 결과가 없습니다.");
        Map<Long, AuthAccount> owners = new HashMap<>();
        accounts.findAllById(rows.stream().map(SeasonResult::getUserId).toList()).forEach(a -> owners.put(a.getId(), a));

        List<SeasonResult> ranked = rows.stream().filter(r -> r.getRankNo() != null)
                .sorted(Comparator.comparing(SeasonResult::getRankNo).thenComparing(SeasonResult::getUserId)).toList();
        int safeSize = Math.clamp(size, 1, MAX_SIZE);
        int from = Math.max(0, page) * safeSize;
        List<SeasonRankingResponse.Entry> entries = new ArrayList<>();
        for (int i = from; i < Math.min(ranked.size(), from + safeSize); i++) {
            SeasonResult r = ranked.get(i);
            AuthAccount a = owners.get(r.getUserId());
            // 마감 뒤 탈퇴·닉네임 삭제·공개 철회한 사람은 목록에서 뺀다
            if (a == null || a.getNickname() == null || !a.isRankingPublic()) continue;
            entries.add(new SeasonRankingResponse.Entry(r.getRankNo(), a.getNickname(), r.getTier(), (int) Math.round(r.getMmr()),
                    r.getRatedCount(), userId != null && r.getUserId().equals(userId)));
        }
        SeasonRankingResponse.Me me = null;
        if (regularUser && userId != null) {
            me = rows.stream().filter(r -> r.getUserId().equals(userId)).findFirst()
                    .map(r -> new SeasonRankingResponse.Me((int) Math.round(r.getMmr()), r.getTier(), r.getRankNo(), r.getRatedCount(),
                            credits.tierReward(userId, season)))
                    .orElse(null);
        }
        return new SeasonRankingResponse(new RankingResponse.Season(season, ratings.seasonStartsAt(season), ratings.seasonEndsAt(season)),
                ranked.size(), me, entries, Math.max(0, page), safeSize, ranked.size(),
                (int) Math.ceil(ranked.size() / (double) safeSize));
    }

    /** 관리자 다시 계산 뒤: 원장이 바뀌었으니 저장한 결과를 모두 지운다(다음 조회 때 다시 만든다) */
    @Transactional
    public void clear() {
        results.deleteAllResults();
    }

    /** 끝난 시즌(1 이상, 지금 시즌 전) 중 원장 기록은 있는데 결과가 없는 시즌을 저장한다. 서버 하나라 동시 마감은 막는다 */
    synchronized void closeFinished() {
        int current = ratings.currentSeason();
        for (int s : events.findSeasonIds()) {
            if (s >= 1 && s < current && !results.existsBySeason(s)) closeSeason(s);
        }
    }

    /** 시즌 하나를 원장에서 다시 계산해 저장한다(같은 시즌의 이전 결과는 지운다) */
    @Transactional
    public int close(int season) {
        return closeSeason(season);
    }

    /** close 의 본문. seasons()/page() 가 이미 연 트랜잭션 안에서 부르므로(같은 전파·읽기 설정) 같은 클래스 호출이어도 트랜잭션이 이어진다 */
    private int closeSeason(int season) {
        results.deleteBySeason(season);
        // 사람마다 그 시즌 이하 원장을 시간순으로: 마지막 값이 시즌 끝 MMR, 개수가 누적 반영 횟수
        Map<Long, List<RatingEvent>> byUser = new LinkedHashMap<>();
        for (RatingEvent e : events.findBySeasonIdLessThanEqualOrderByUserIdAscScoredAtAscIdAsc(season)) {
            byUser.computeIfAbsent(e.getUserId(), k -> new ArrayList<>()).add(e);
        }
        Map<Long, AuthAccount> owners = new HashMap<>();
        accounts.findAllById(byUser.keySet()).forEach(a -> owners.put(a.getId(), a));

        record Final(long userId, double mmr, int ratedCount, boolean listed) {}
        int placement = ratings.placementCount();
        List<Final> finals = new ArrayList<>();
        byUser.forEach((userId, list) -> {
            RatingEvent last = list.getLast();
            AuthAccount a = owners.get(userId);
            if (last.getSeasonId() != season || a == null || a.getRole() != CurrentUser.Role.USER || !a.isActive()) return;
            finals.add(new Final(userId, last.getUserMmrAfter(), list.size(), a.isRankingPublic() && a.getNickname() != null));
        });

        List<Final> population = finals.stream().filter(f -> f.listed() && f.ratedCount() >= placement)
                .sorted(Comparator.comparingDouble(Final::mmr).reversed().thenComparingLong(Final::userId)).toList();
        Map<Tier, Double> cut = RankingService.computeCutoffs(population.stream().map(Final::mmr).toList());
        Map<Long, Integer> rankOf = new HashMap<>();
        for (int i = 0; i < population.size(); i++) {
            boolean tie = i > 0 && Math.round(population.get(i).mmr()) == Math.round(population.get(i - 1).mmr());
            rankOf.put(population.get(i).userId(), tie ? rankOf.get(population.get(i - 1).userId()) : i + 1);
        }
        Instant now = Instant.now();
        Map<String, Integer> rewards = ratings.tierRewards();
        for (Final f : finals) {
            String tier = f.ratedCount() >= placement ? RankingService.tierOf(f.mmr(), cut, population.size()) : null;
            Integer rank = rankOf.get(f.userId());
            results.save(new SeasonResult(season, f.userId(), f.mmr(), tier, rank, f.ratedCount(), now));
            // 티어 보상: 순위가 있는 사람(공개 + 배치 완료)만, 시즌당 한 번(다시 마감해도 이미 받았으면 주지 않는다)
            if (rank != null && tier != null) credits.grantTierReward(f.userId(), rewards.getOrDefault(tier, 0), season);
        }
        return finals.size();
    }
}
