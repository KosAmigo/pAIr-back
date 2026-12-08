package com.pair.domain.task.controller;

import com.pair.domain.task.service.TaskConsoleService;
import com.pair.domain.task.service.TaskReviewService;
import com.pair.domain.task.service.TaskDeleteService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.pair.domain.task.service.TaskCatalogService;
import com.pair.domain.task.dto.TaskDefDto;
import com.pair.domain.task.service.TaskMaterialService;
import com.pair.domain.task.entity.Task;
import com.pair.domain.task.service.TaskConsoleService.TaskSummary;
import com.pair.global.security.CurrentUser;
import com.pair.global.error.BadRequestException;
import com.pair.global.error.ForbiddenException;

/**
 * 관리자 과제 콘솔 API. 공개·숨기기는 관리자(ADMIN)만, 목록은 회차를 만드는 기업 매니저도 본다(공개 과제만).
 * 응시자로 보기는 기존 GET /api/tasks/{id} 와 자가진단 응시 화면을 그대로 쓴다.
 */
@Tag(name = "과제 콘솔", description = "관리자 과제 목록, 검수, 공개, 숨기기, 삭제")
@RestController
@RequestMapping("/api/console/tasks")
@RequiredArgsConstructor
public class TaskConsoleController {

    public record TaskDetail(TaskSummary summary, TaskDefDto definition) {}

    private final TaskConsoleService console;
    private final TaskCatalogService tasks;
    private final TaskMaterialService materials;
    private final TaskReviewService review;
    private final TaskDeleteService deleter;

    /** 관리자: 모든 과제(언어판은 기준 과제 줄에 묶임). 매니저: 공개한 실전(LIVE) 과제만 */
    @Operation(summary = "과제 목록 조회 (매니저는 공개 실전 과제만)")
    @GetMapping
    public List<TaskSummary> list(CurrentUser user) {
        if (user.isAdmin()) return console.list(null);
        if (user.role() != CurrentUser.Role.MANAGER) throw new ForbiddenException("과제 목록 권한이 없습니다.");
        return console.list(user.companyId()).stream()
                .filter(t -> t.status() == Task.Status.OPEN && t.usage() == Task.Usage.LIVE).toList();
    }

    @Operation(summary = "과제 상세 조회 (관리자)")
    @GetMapping("/{taskId}")
    public TaskDetail detail(CurrentUser user, @PathVariable String taskId) {
        user.requireAdmin();
        return new TaskDetail(console.get(taskId), tasks.definition(taskId));
    }

    /** 검수 대기(HIDDEN) 과제도 묶음의 모든 언어판(java | python | cpp)을 준다 */
    @Operation(summary = "과제 언어판 목록 조회")
    @GetMapping("/{taskId}/variants")
    public List<TaskCatalogService.Variant> variants(CurrentUser user, @PathVariable String taskId) {
        user.requireAdmin();
        return tasks.allVariants(taskId);
    }

    @Operation(summary = "과제 공개")
    @PostMapping("/{taskId}/publish")
    public TaskSummary publish(CurrentUser user, @PathVariable String taskId) {
        user.requireAdmin();
        return console.changeStatus(taskId, Task.Status.OPEN);
    }

    @Operation(summary = "과제 숨기기")
    @PostMapping("/{taskId}/hide")
    public TaskSummary hide(CurrentUser user, @PathVariable String taskId) {
        user.requireAdmin();
        return console.changeStatus(taskId, Task.Status.HIDDEN);
    }

    /** 기준 과제를 지우면 언어판도 같이 지운다. 공개 중·응시 기록·회차·복사본이 있으면(언어판 포함) 409, 없는 과제는 404 */
    @Operation(summary = "과제 삭제 (언어판 포함)")
    @DeleteMapping("/{taskId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(CurrentUser user, @PathVariable String taskId) {
        user.requireAdmin();
        deleter.delete(taskId);
    }

    public record UsageRequest(Task.Usage usage) {}

    /** 공개한 과제·실전 복사본은 409 */
    @Operation(summary = "과제 용도(자가진단, 실전) 변경")
    @PatchMapping("/{taskId}/usage")
    public TaskSummary changeUsage(CurrentUser user, @PathVariable String taskId, @RequestBody UsageRequest req) {
        user.requireAdmin();
        if (req == null || req.usage() == null) throw new BadRequestException("usage 는 SELF 또는 LIVE 여야 합니다.");
        return console.changeUsage(taskId, req.usage());
    }

    /** PDF 는 content 가 null (/materials 로 본다) */
    @Operation(summary = "과제 파일 목록 조회")
    @GetMapping("/{taskId}/files")
    public List<TaskReviewService.FileView> files(CurrentUser user, @PathVariable String taskId) {
        user.requireAdmin();
        return review.files(taskId);
    }

    /** 후속 질문 제외 */
    @Operation(summary = "과제 문항 목록 조회 (후속 질문 제외)")
    @GetMapping("/{taskId}/questions")
    public List<TaskReviewService.QuestionView> questions(CurrentUser user, @PathVariable String taskId) {
        user.requireAdmin();
        return review.questions(taskId);
    }

    @Operation(summary = "과제 자료 목록 조회")
    @GetMapping("/{taskId}/materials")
    public List<TaskMaterialService.Material> materials(CurrentUser user, @PathVariable String taskId) {
        user.requireAdmin();
        return materials.listForTask(taskId);
    }

    @Operation(summary = "과제 자료 PDF 파일 내려받기")
    @GetMapping("/{taskId}/materials/file")
    public org.springframework.http.ResponseEntity<byte[]> materialFile(CurrentUser user, @PathVariable String taskId,
            @org.springframework.web.bind.annotation.RequestParam String path) {
        user.requireAdmin();
        return com.pair.domain.task.service.MaterialPdfHeaderService.pdf(materials.fileForTask(taskId, path));
    }

    @Operation(summary = "과제 자료 페이지별 텍스트 조회")
    @GetMapping("/{taskId}/materials/pages")
    public List<TaskMaterialService.PageText> materialPages(CurrentUser user, @PathVariable String taskId,
            @org.springframework.web.bind.annotation.RequestParam String path,
            @org.springframework.web.bind.annotation.RequestParam(required = false) String pages) {
        user.requireAdmin();
        return materials.pagesForTask(taskId, path, pages);
    }
}
