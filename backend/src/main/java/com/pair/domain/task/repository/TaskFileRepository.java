package com.pair.domain.task.repository;

import com.pair.domain.task.entity.TaskFile;
import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;

public interface TaskFileRepository extends JpaRepository<TaskFile, Long> {

    List<TaskFile> findByTaskIdAndVisibilityOrderByPathAsc(Long taskId, String visibility);

    Optional<TaskFile> findByTaskIdAndPath(Long taskId, String path);

    List<TaskFile> findByPath(String path);

    List<TaskFile> findByTaskId(Long taskId);
}
