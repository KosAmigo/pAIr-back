package com.pair.domain.task.controller;

import com.pair.domain.task.service.MaterialPdfHeaderService;
import java.util.List;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.pair.domain.task.service.TaskMaterialService;
import com.pair.domain.task.service.TaskMaterialService.Material;
import com.pair.domain.task.service.TaskMaterialService.PageText;

/** 응시 주인 검사는 AttemptOwnerInterceptor(/api/attempts/{id}/**)가 하고, 응시 상태와 무관하게 읽을 수 있다(제출 후 복기·리포트). */
@Tag(name = "참고 자료", description = "응시 과제의 참고 자료 목록, 파일, 페이지 텍스트")
@RestController
@RequestMapping("/api/attempts/{id}/materials")
@RequiredArgsConstructor
public class MaterialController {

    private final TaskMaterialService materials;

    @Operation(summary = "참고 자료 목록 조회")
    @GetMapping
    public List<Material> list(@PathVariable long id) {
        return materials.listForAttempt(id);
    }

    @Operation(summary = "참고 자료 PDF 파일 내려받기")
    @GetMapping("/file")
    public ResponseEntity<byte[]> file(@PathVariable long id, @RequestParam String path) {
        return MaterialPdfHeaderService.pdf(materials.fileForAttempt(id, path));
    }

    @Operation(summary = "참고 자료 페이지별 텍스트 조회")
    @GetMapping("/pages")
    public List<PageText> pages(@PathVariable long id, @RequestParam String path, @RequestParam(required = false) String pages) {
        return materials.pagesForAttempt(id, path, pages);
    }
}
