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

        console.changeStatus(VARIANT, Task.Status.OPEN);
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

        assertThat(catalog.allVariants(TestTasks.SELF_DEV)).extracting(TaskCatalogService.Variant::id).containsExactly(TestTasks.SELF_DEV, VARIANT);
        assertThat(catalog.allVariants(VARIANT)).extracting(TaskCatalogService.Variant::id).containsExactly(TestTasks.SELF_DEV, VARIANT);
    }
}
