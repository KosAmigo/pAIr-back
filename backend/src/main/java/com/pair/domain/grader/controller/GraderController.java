package com.pair.domain.grader.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import java.util.Map;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.pair.global.config.PairProperties;
import com.pair.domain.attempt.service.FollowUpQuestionService;
import com.pair.domain.grader.service.GraderService;
import com.pair.domain.grader.repository.PromptVersionStateRepository;
import com.pair.domain.grader.dto.PromptVersionStateDto;
import com.pair.domain.scoring.service.RubricService;

import com.fasterxml.jackson.databind.JsonNode;

/** 채점 툴 API. 관리자만 쓸 수 있다 (AuthWebConfig 가 /api/grader/** 를 AdminAccessInterceptor 로 막는다). */
@RestController
@RequestMapping("/api/grader")
@RequiredArgsConstructor
@Tag(name = "채점 툴", description = "프롬프트 버전 관리와 채점 실행(관리자 전용)")
public class GraderController {

    private final PromptVersionStateRepository prompts;
    private final GraderService grader;
    private final PairProperties props;
    private final FollowUpQuestionService followUpQuestions;

    /** key 로 버전의 checks 와 연결한다. */
    public record CheckInfo(String key, String code, String item, String itemName, String track, String method, String label,
                            int defaultPoints, String defaultHint, boolean pointsEditable) {}

    @Operation(summary = "채점 루브릭 항목 조회")
    @GetMapping("/rubric")
    public Map<String, Object> rubric() {
        List<CheckInfo> checks = RubricService.CHECKS.stream().map(c -> new CheckInfo(RubricService.key(c), c.code(), c.item(), RubricService.item(c.item()).name(),
                c.track().name().toLowerCase(), c.method().name(), c.label(), c.points(), c.judgeHint(), RubricService.pointsEditable(c))).toList();
        return Map.of("items", RubricService.ITEMS, "checks", checks,
                "defaults", Map.of("judgeRepeat", 1, "parallel", props.grader().parallel()));
    }

    /** legacy: 12-08에 쓰지 않기로 한 옛 감점식 버전(화면에서 사용 안 함으로 표시) */
    public record VersionRow(String id, String name, String note, java.time.Instant createdAt, String parent, boolean active, boolean legacy) {}

    @Operation(summary = "프롬프트 버전 목록 조회")
    @GetMapping("/versions")
    public List<VersionRow> versions() {
        String active = prompts.activeId();
        return prompts.list().stream().map(v -> new VersionRow(v.id(), v.name(), v.note(), v.createdAt(), v.parent(),
                v.id().equals(active), v.legacy())).toList();
    }

    @Operation(summary = "프롬프트 버전 상세 조회")
    @GetMapping("/versions/{id}")
    public PromptVersionStateDto version(@PathVariable String id) {
        return prompts.get(id);
    }

    @Operation(summary = "프롬프트 버전 생성")
    @PostMapping("/versions")
    public PromptVersionStateDto createVersion(@RequestBody PromptVersionStateDto draft) {
        return prompts.create(draft);
    }

    public record ActiveRequest(String id) {}

    @Operation(summary = "활성 프롬프트 버전 지정")
    @PutMapping("/active")
    public Map<String, String> setActive(@RequestBody ActiveRequest req) {
        prompts.setActive(req.id());
        return Map.of("active", req.id());
    }

    @Operation(summary = "채점 대상 응시 목록 조회")
    @GetMapping("/attempts")
    public List<GraderService.AttemptRow> attempts() {
        return grader.attempts();
    }

    public record FollowUpsRequest(List<String> ids) {}

    /** 평가용: 샘플 응시마다 대화에서 후속 질문을 뽑아 저장한다(유료 모델 호출 1~2번씩) */
    @Operation(summary = "샘플 응시 후속 질문 생성(유료 모델 호출)")
    @PostMapping("/followups")
    public List<Map<String, Object>> followUps(@RequestBody FollowUpsRequest req) {
        return req.ids().stream().map(id -> grader.buildSampleFollowUps(followUpQuestions, id)).toList();
    }

    @Operation(summary = "채점 실행 비용 추정")
    @PostMapping("/estimate")
    public GraderService.Estimate estimate(@RequestBody GraderService.RunRequest req) {
        return grader.estimate(req);
    }

    @Operation(summary = "채점 실행 시작")
    @PostMapping("/runs")
    public GraderService.RunMeta start(@RequestBody GraderService.RunRequest req) {
        return grader.start(req);
    }

    @Operation(summary = "채점 실행 목록 조회")
    @GetMapping("/runs")
    public List<GraderService.RunMeta> runs() {
        return grader.runs();
    }

    @Operation(summary = "채점 실행 상세와 결과 조회")
    @GetMapping("/runs/{id}")
    public Map<String, Object> run(@PathVariable String id) {
        return Map.of("meta", grader.meta(id), "results", grader.results(id));
    }

    @Operation(summary = "채점 실행 취소")
    @PostMapping("/runs/{id}/cancel")
    public GraderService.RunMeta cancel(@PathVariable String id) {
        return grader.cancel(id);
    }

    @Operation(summary = "채점 결과 파일 하나 조회")
    @GetMapping("/runs/{id}/results/{file}")
    public JsonNode result(@PathVariable String id, @PathVariable String file) {
        return grader.result(id, file);
    }

    @Operation(summary = "채점 실행 결과 JSON 내보내기")
    @GetMapping("/runs/{id}/export")
    public ResponseEntity<Map<String, Object>> export(@PathVariable String id) {
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"grader-run-" + id + ".json\"")
                .body(grader.export(id));
    }
}
