package com.pair.domain.taskgen.repository;

import static org.assertj.core.api.Assertions.assertThat;

import com.pair.domain.task.entity.TaskFile;
import java.sql.SQLException;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 6차 검토: 같은 경로 파일 때문에 마지막 저장에서 터지고 code 재시도로 id 만 낭비하던 일 */
class GeneratedTaskSaveGuardTest {

    @Test
    @DisplayName("task_files 경로 중복 위반은 code 겹침이 아니라 재시도하지 않는다(tasks_code_key 만 재시도)")
    void taskFilesPathConflictIsNotRetried() {
        var pathDup = new SQLException("ERROR: duplicate key value violates unique constraint \"task_files_task_id_path_key\" Detail: Key (task_id, path)=(274, src/supplies/date.h) already exists", "23505");
        var codeDup = new SQLException("ERROR: duplicate key value violates unique constraint \"tasks_code_key\"", "23505");
        assertThat(GeneratedTaskRepository.isCodeConflict(new RuntimeException(pathDup))).isFalse();
        assertThat(GeneratedTaskRepository.isCodeConflict(new RuntimeException(codeDup))).isTrue();
    }

    @Test
    @DisplayName("같은 경로 행은 뒤의 것만 남기고 처음 나온 자리를 지킨다")
    void rowsAreDistinctByPath() {
        var a = new TaskFile(1L, "src/x/date.h", "old", "text/plain", 3, "VISIBLE", false);
        var b = new TaskFile(1L, "src/x/other.h", "o", "text/plain", 1, "VISIBLE", false);
        var c = new TaskFile(1L, "src/x/date.h", "newer", "text/plain", 5, "VISIBLE", false);
        List<TaskFile> out = GeneratedTaskRepository.distinctByPath(List.of(a, b, c));
        assertThat(out).hasSize(2);
        assertThat(out.getFirst().getPath()).isEqualTo("src/x/date.h");
        assertThat(out.getFirst().getContent()).isEqualTo("newer");
    }
}
