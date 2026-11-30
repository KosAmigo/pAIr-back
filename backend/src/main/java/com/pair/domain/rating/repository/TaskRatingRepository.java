package com.pair.domain.rating.repository;

import com.pair.domain.rating.entity.TaskRating;
import jakarta.persistence.LockModeType;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface TaskRatingRepository extends JpaRepository<TaskRating, Long> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select t from TaskRating t where t.taskId = :taskId")
    Optional<TaskRating> lockById(@Param("taskId") Long taskId);

    /** 전체 첫 응시 수와 점수 합: 전체 평균 μ */
    interface Totals {
        Long getCount();
        Double getSum();
    }

    @Query("select sum(t.scoredCount) as count, sum(t.scoreSum) as sum from TaskRating t")
    Totals totals();
}
