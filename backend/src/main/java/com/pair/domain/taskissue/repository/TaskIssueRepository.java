package com.pair.domain.taskissue.repository;

import com.pair.domain.taskissue.entity.TaskIssue;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface TaskIssueRepository extends JpaRepository<TaskIssue, Long> {
    @EntityGraph(attributePaths = { "task", "submittedBy" })
    @Query(value = """
            select i from TaskIssue i
            where (:groupId is null or coalesce(i.task.baseTaskId, i.task.id) = :groupId)
              and (:category is null or i.category = :category)
              and (:status is null or i.status = :status)
            """,
            countQuery = """
            select count(i) from TaskIssue i
            where (:groupId is null or coalesce(i.task.baseTaskId, i.task.id) = :groupId)
              and (:category is null or i.category = :category)
              and (:status is null or i.status = :status)
            """)
    /** groupId: 기준 과제 id. 언어판에서 낸 건의도 기준 과제로 모아 찾는다 */
    Page<TaskIssue> search(@Param("groupId") Long groupId, @Param("category") TaskIssue.Category category,
            @Param("status") TaskIssue.Status status, Pageable pageable);
}
