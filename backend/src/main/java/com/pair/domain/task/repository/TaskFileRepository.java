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

    /** 과제가 읽기 전용으로 정한 파일의 경로(내용은 읽지 않는다) */
    @org.springframework.data.jpa.repository.Query("select f.path from TaskFile f where f.taskId = :taskId and f.readOnly = true")
    List<String> findReadOnlyPaths(@org.springframework.data.repository.query.Param("taskId") Long taskId);
}
