package com.pair.domain.rating.repository;

import com.pair.domain.rating.entity.RatingEvent;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface RatingEventRepository extends JpaRepository<RatingEvent, Long> {

    boolean existsByAttemptId(Long attemptId);

    java.util.Optional<RatingEvent> findByAttemptId(Long attemptId);

    List<RatingEvent> findByUserIdOrderByScoredAtAscIdAsc(Long userId);
}
