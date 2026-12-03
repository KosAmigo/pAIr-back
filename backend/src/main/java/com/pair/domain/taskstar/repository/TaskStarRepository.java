package com.pair.domain.taskstar.repository;

import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.pair.domain.taskstar.entity.TaskStar;
import com.pair.domain.taskstar.entity.TaskStarKey;

public interface TaskStarRepository extends JpaRepository<TaskStar, TaskStarKey> {

    /** 과제별 개수와 별 합(전체 과제 한 번에): 카드 평균용 */
    interface Totals {
        Long getTaskId();
        Long getCount();
        Long getSum();
    }

    @Query("select s.id.taskId as taskId, count(s) as count, sum(s.stars) as sum from TaskStar s group by s.id.taskId")
    List<Totals> totalsByTask();

    /** 과제 하나의 점수(0~100)별 개수와 별 합: 팝업이 점수 구간으로 합친다 */
    interface ScoreTotals {
        Integer getScore();
        Long getCount();
        Long getSum();
    }

    @Query("select s.score as score, count(s) as count, sum(s.stars) as sum from TaskStar s where s.id.taskId = :taskId group by s.score")
    List<ScoreTotals> totalsByScore(@Param("taskId") Long taskId);

    @Query("select s from TaskStar s where s.id.userId = :userId and s.id.taskId = :taskId")
    Optional<TaskStar> findMine(@Param("userId") Long userId, @Param("taskId") Long taskId);
}
