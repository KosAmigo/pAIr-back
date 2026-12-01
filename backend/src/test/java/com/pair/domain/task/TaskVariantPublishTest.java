package com.pair.domain.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.pair.domain.task.entity.Task;
import com.pair.domain.task.repository.TaskFileRepository;
import com.pair.domain.task.repository.TaskQuestionRepository;
import com.pair.domain.task.repository.TaskRepository;
import com.pair.domain.task.service.TaskCatalogService;
import com.pair.domain.task.service.TaskConsoleService;
import com.pair.global.config.ExamIntegrationTest;
import com.pair.global.error.ConflictException;
import java.time.Instant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** 공개 묶음: 기준 과제를 공개·숨기면 같은 base_task_id 의 언어판도 같이 바뀐다. 언어판만 숨기는 것은 되고, 언어판 공개는 기준 과제가 공개일 때만 된다 */
class TaskVariantPublishTest extends ExamIntegrationTest {

    private static final String VARIANT = TestTasks.SELF_DEV + "-py-publish";
    private static final long VARIANT_ID = 91L;

    @Autowired TaskConsoleService console;
    @Autowired TaskCatalogService catalog;
    @Autowired TaskRepository records;
    @Autowired TaskFileRepository files;
    @Autowired TaskQuestionRepository questions;

    @BeforeEach
    void setUp() {
        TestTasks.seed(records, files, questions);
        Task v = new Task(VARIANT_ID, VARIANT, "주문 처리 장애 원인 분석", "DEV", 60, Task.Usage.SELF, Task.Status.OPEN, null, 1L, Instant.now());
        v.setContent("설명", "요구사항", "{}");
        v.setBaseTaskId(1L);
        records.save(v);
    }

    @AfterEach
    void restore() {
        records.findByCode(VARIANT).ifPresent(records::delete);
        TestTasks.seed(records);
    }

    private Task.Status statusOf(String code) {
        return records.findByCode(code).orElseThrow().getStatus();
    }

    @Test
    void hidingTheBaseTaskHidesItsVariantsAndPublishingOpensThemAgain() {
        console.changeStatus(TestTasks.SELF_DEV, Task.Status.HIDDEN);
        assertThat(statusOf(TestTasks.SELF_DEV)).isEqualTo(Task.Status.HIDDEN);
        assertThat(statusOf(VARIANT)).isEqualTo(Task.Status.HIDDEN);

        console.changeStatus(TestTasks.SELF_DEV, Task.Status.OPEN);
        assertThat(statusOf(TestTasks.SELF_DEV)).isEqualTo(Task.Status.OPEN);
        assertThat(statusOf(VARIANT)).isEqualTo(Task.Status.OPEN);
    }

    @Test
    void variantCanBeHiddenAloneAndBaseStaysOpen() {
        console.changeStatus(VARIANT, Task.Status.HIDDEN);
        assertThat(statusOf(VARIANT)).isEqualTo(Task.Status.HIDDEN);
        assertThat(statusOf(TestTasks.SELF_DEV)).isEqualTo(Task.Status.OPEN);

        console.changeStatus(VARIANT, Task.Status.OPEN); // 기준 과제가 공개 중이면 언어판을 다시 공개할 수 있다
        assertThat(statusOf(VARIANT)).isEqualTo(Task.Status.OPEN);
    }

    @Test
    void variantCannotBeOpenedWhileBaseIsHidden() {
        console.changeStatus(TestTasks.SELF_DEV, Task.Status.HIDDEN);

        assertThatThrownBy(() -> console.changeStatus(VARIANT, Task.Status.OPEN)).isInstanceOf(ConflictException.class);
        assertThat(statusOf(VARIANT)).isEqualTo(Task.Status.HIDDEN);
    }

    @Test
    void previewListsEveryLanguageVariantEvenWhileHidden() {
        console.changeStatus(TestTasks.SELF_DEV, Task.Status.HIDDEN);

        // 기준 과제로 물어도, 언어판으로 물어도 같은 묶음(기준 과제 먼저)
        assertThat(catalog.allVariants(TestTasks.SELF_DEV)).extracting(TaskCatalogService.Variant::id).containsExactly(TestTasks.SELF_DEV, VARIANT);
        assertThat(catalog.allVariants(VARIANT)).extracting(TaskCatalogService.Variant::id).containsExactly(TestTasks.SELF_DEV, VARIANT);
    }
}
