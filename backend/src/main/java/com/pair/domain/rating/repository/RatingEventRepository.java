package com.pair.domain.rating.repository;

import com.pair.domain.rating.entity.RatingEvent;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface RatingEventRepository extends JpaRepository<RatingEvent, Long> {

    boolean existsByAttemptId(Long attemptId);

    java.util.Optional<RatingEvent> findByAttemptId(Long attemptId);

    List<RatingEvent> findByUserIdOrderByScoredAtAscIdAsc(Long userId);

    /** 시즌 마감: 그 시즌 이하의 원장 전부(사용자·시간순). 시즌 끝 MMR·누적 반영 횟수를 다시 만든다 */
    List<RatingEvent> findBySeasonIdLessThanEqualOrderByUserIdAscScoredAtAscIdAsc(int seasonId);

    /** 원장에 기록이 있는 시즌들 */
    @org.springframework.data.jpa.repository.Query("select distinct e.seasonId from RatingEvent e")
    List<Integer> findSeasonIds();
}
