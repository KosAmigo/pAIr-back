package com.pair.domain.task.repository;

import com.pair.domain.task.entity.Task;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;

public interface TaskRepository extends JpaRepository<Task, Long> {

    Optional<Task> findByCode(String code);

    List<Task> findByCodeIn(Collection<String> codes);

    List<Task> findAllByOrderByIdAsc();

    List<Task> findByUsageAndStatusInOrderByIdAsc(Task.Usage usage, Collection<Task.Status> statuses);

    List<Task> findByBaseTaskId(Long baseTaskId);

    /** 이 과제들을 원본(parent)으로 만든 복사본 */
    List<Task> findByParentTaskIdIn(Collection<Long> parentIds);

    /** 다른 언어판 전부 */
    List<Task> findByBaseTaskIdNotNull();

    /** AI 추천이 겹침을 피하려고 보는 최근 과제 50개 (상태 무관) */
    List<Task> findTop50ByOrderByIdDesc();
}
