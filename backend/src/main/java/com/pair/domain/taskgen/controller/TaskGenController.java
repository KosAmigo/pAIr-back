package com.pair.domain.taskgen.controller;

import com.pair.global.error.BadRequestException;
import com.pair.domain.taskgen.dto.AutoTopicDto;
import com.pair.domain.taskgen.dto.TaskGenAutoRequest;
import com.pair.domain.taskgen.dto.TaskGenAutoResponse;
import com.pair.domain.taskgen.dto.TaskGenCapacityRequest;
import com.pair.domain.taskgen.dto.TaskGenCapacityResponse;
import com.pair.domain.taskgen.dto.TaskGenConfigResponse;
import com.pair.domain.taskgen.service.TaskGenCapacityService;
import com.pair.domain.taskgen.dto.TaskGenContentResponse;
import com.pair.global.config.TaskGenProperties;
import com.pair.domain.taskgen.dto.TaskGenCostEstimateResponse;
import com.pair.domain.taskgen.dto.TaskGenPreviewRequest;
import com.pair.domain.taskgen.dto.TaskGenStartRequest;
import com.pair.domain.taskgen.dto.TaskGenStartResponse;
import com.pair.domain.taskgen.repository.GeneratedTaskRepository;
import com.pair.domain.taskgen.service.TaskAutoService;
import com.pair.domain.taskgen.service.TaskGenContentService;
import com.pair.domain.taskgen.service.TaskGenCostService;
import com.pair.domain.taskgen.service.TaskGenJobService;
import com.pair.domain.taskgen.service.TaskSuggestionService;
import com.pair.domain.taskgen.service.VariantBackfillService;
import com.pair.domain.taskgen.dto.VariantBackfillRequest;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;

import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.pair.global.security.CurrentUser;

/** AI 과제 생성 API. 모두 관리자(ADMIN)만 쓴다 */
@Tag(name = "AI 과제 생성", description = "AI 과제 생성 작업과 자동 생성, 언어판 붙이기 (관리자 전용)")
@RestController
@RequestMapping("/api/admin")
@RequiredArgsConstructor
public class TaskGenController {

    private final TaskGenJobService jobs;
    private final GeneratedTaskRepository writer;
    private final TaskSuggestionService suggestions;
    private final TaskAutoService auto;
    private final TaskGenContentService content;
    private final TaskGenCostService cost;
    private final VariantBackfillService backfill;
    private final TaskGenProperties props;
    private final TaskGenCapacityService capacity;

    /** 이 서버가 과제를 생성하는지: {enabled}. false 면 아래 생성 API 는 모두 409 */
    @Operation(summary = "과제 생성 사용 여부 조회")
    @GetMapping("/task-gen/config")
    public TaskGenConfigResponse config(CurrentUser user) {
        user.requireAdmin();
        return new TaskGenConfigResponse(props.generationEnabled());
    }

    /** 동시 실행 최대치와 힙 기준, 지금 도는 수, 지금 힙 여유 */
    @Operation(summary = "동시 실행 한도와 현재 상태 조회")
    @GetMapping("/task-gen/capacity")
    public TaskGenCapacityResponse capacity(CurrentUser user) {
        user.requireAdmin();
        return capacityStatus();
    }

    /** 동시 실행 최대치를 재시작 없이 바꾼다(1~200, 메모리에만 저장: 재시작하면 설정값으로 돌아간다). 범위 밖이면 400 */
    @Operation(summary = "동시 실행 최대치 변경")
    @PutMapping("/task-gen/capacity")
    public TaskGenCapacityResponse setCapacity(CurrentUser user, @RequestBody TaskGenCapacityRequest req) {
        user.requireAdmin();
        if (req.max() == null) throw new BadRequestException("max 를 보내세요.");
        capacity.setMax(req.max());
        return capacityStatus();
    }

    private TaskGenCapacityResponse capacityStatus() {
        return new TaskGenCapacityResponse(capacity.max(), capacity.minFreeHeapRatio(), jobs.runningCount(), capacity.freeHeapRatio());
    }

    /** 폼(+ mode, batchDeadlineHours)을 받아 생성 작업을 대기열에 넣는다. 202 {jobId}. 입력이 잘못되면 400. 동시 상한을 넘어도 거절하지 않고 대기한다. 이 서버에서 생성을 끄면 409 */
    @Operation(summary = "과제 생성 작업 시작")
    @PostMapping("/task-gen")
    public ResponseEntity<TaskGenStartResponse> start(CurrentUser user, @RequestBody TaskGenStartRequest req) {
        user.requireAdmin();
        props.requireGenerationEnabled();
        String jobId = jobs.start(req.toForm().validated(), user.userId(), req.mode(), req.batchDeadlineHours(), null);
        return ResponseEntity.accepted().body(new TaskGenStartResponse(jobId));
    }

    /** 자동 생성 주제 미리보기: count 개 [{situation, trap, trapType, competencies}] */
    @Operation(summary = "자동 생성 주제 미리보기")
    @PostMapping("/task-gen/auto/preview")
    public List<AutoTopicDto> preview(CurrentUser user, @RequestBody TaskGenPreviewRequest req) {
        user.requireAdmin();
        props.requireGenerationEnabled();
        return auto.preview(req, user.userId());
    }

    /** 만들기 전 예상 비용: ?track=DEV|BIZ&minutes=&mode=NOW|BATCH&count= (최근 같은 조건 작업의 실제 비용 중앙값, 없으면 상한에서 어림) */
    @Operation(summary = "과제 생성 예상 비용 조회")
    @GetMapping("/task-gen/cost-estimate")
    public TaskGenCostEstimateResponse costEstimate(CurrentUser user, @RequestParam(required = false) String track,
            @RequestParam(required = false) Integer minutes, @RequestParam(required = false) String mode, @RequestParam(required = false) Integer count) {
        user.requireAdmin();
        return cost.estimate(track, minutes, mode, count);
    }

    /** 자동 생성 시작: topics 가 있으면 그대로, 없으면 서버가 고른다. 주제마다 작업 하나. 202 {batchId, jobIds} */
    @Operation(summary = "과제 자동 생성 시작")
    @PostMapping("/task-gen/auto")
    public ResponseEntity<TaskGenAutoResponse> startAuto(CurrentUser user, @RequestBody TaskGenAutoRequest req) {
        user.requireAdmin();
        props.requireGenerationEnabled();
        TaskGenJobService.Batch b = auto.start(req, user.userId());
        return ResponseEntity.accepted().body(new TaskGenAutoResponse(b.batchId(), b.jobIds()));
    }

    /** 작업 목록: ?batchId= 이면 그 묶음, 아니면(?active=true) 대기·실행 중과 최근 7일 안에 끝났는데 아직 확인하지 않은 것 */
    @Operation(summary = "생성 작업 목록 조회")
    @GetMapping("/task-gen/jobs")
    public List<TaskGenJobService.JobStatus> list(CurrentUser user, @RequestParam(required = false) String batchId,
            @RequestParam(defaultValue = "true") boolean active) {
        user.requireAdmin();
        if (batchId != null && !batchId.isBlank()) return jobs.batch(batchId);
        if (!active) throw new BadRequestException("active=true 또는 batchId 를 보내세요.");
        return jobs.active();
    }

    /** 끝난 작업 확인(목록에서 빠진다, 멱등). 아직 안 끝났으면 409, 없으면 404 */
    @Operation(summary = "끝난 작업 확인 처리")
    @PostMapping("/task-gen/{jobId}/seen")
    public TaskGenJobService.JobStatus seen(CurrentUser user, @PathVariable String jobId) {
        user.requireAdmin();
        return jobs.markSeen(jobId);
    }

    /** 끝난 작업 모두 확인: {seen: 바꾼 개수} */
    @Operation(summary = "끝난 작업 모두 확인 처리")
    @PostMapping("/task-gen/seen-all")
    public java.util.Map<String, Integer> seenAll(CurrentUser user) {
        user.requireAdmin();
        return java.util.Map.of("seen", jobs.markAllSeen());
    }

    /** 대기·실행 중 작업 취소(배치 결과를 기다리는 중이어도 됨). 이미 취소됐으면 그대로 200, 성공·실패로 끝났으면 409 */
    @Operation(summary = "대기, 실행 중인 작업 취소")
    @PostMapping("/task-gen/{jobId}/cancel")
    public TaskGenJobService.JobStatus cancel(CurrentUser user, @PathVariable String jobId) {
        user.requireAdmin();
        return jobs.cancel(jobId);
    }

    /** 자동 생성 묶음에서 아직 안 끝난 작업을 모두 취소: {canceled: 취소한 개수} */
    @Operation(summary = "자동 생성 묶음 전체 취소")
    @PostMapping("/task-gen/batches/{batchId}/cancel")
    public java.util.Map<String, Integer> cancelBatch(CurrentUser user, @PathVariable String batchId) {
        user.requireAdmin();
        return java.util.Map.of("canceled", jobs.cancelBatch(batchId));
    }

    /** 실패·취소된 작업을 다시 대기시켜 저장된 호출을 재사용하며 이어 간다. 다른 상태면 409 */
    @Operation(summary = "실패, 취소된 작업 재시도")
    @PostMapping("/task-gen/jobs/{jobId}/retry")
    public TaskGenJobService.JobStatus retry(CurrentUser user, @PathVariable String jobId) {
        user.requireAdmin();
        return jobs.retry(jobId);
    }

    /** 주제·함정 후보 3개를 AI 가 추천한다(동기 호출). 400 입력 오류, 429 분당 한도, 503 AI 실패 */
    @Operation(summary = "AI 주제, 함정 후보 추천")
    @PostMapping("/task-gen/suggestions")
    public TaskSuggestionService.Result suggest(CurrentUser user, @RequestBody TaskSuggestionService.Request req) {
        user.requireAdmin();
        return suggestions.suggest(req, user.userId());
    }

    @Operation(summary = "생성 작업 상태 조회")
    @GetMapping("/task-gen/{jobId}")
    public TaskGenJobService.JobStatus status(CurrentUser user, @PathVariable String jobId) {
        user.requireAdmin();
        return jobs.status(jobId);
    }

    /** 만드는 중인 과제의 중간 결과 요약(설계도·글·코드 파일 목록 등). 없는 작업이면 404 */
    @Operation(summary = "생성 중인 과제의 중간 결과 조회")
    @GetMapping("/task-gen/{jobId}/content")
    public TaskGenContentResponse content(CurrentUser user, @PathVariable String jobId) {
        user.requireAdmin();
        return content.content(jobId);
    }

    /** 과제 콘솔이 보여 줄 확인 결과(_gen/report.json). 없으면 404 */
    @Operation(summary = "과제 생성 확인 결과 조회")
    @GetMapping(value = "/tasks/{code}/gen-report", produces = MediaType.APPLICATION_JSON_VALUE)
    public String genReport(CurrentUser user, @PathVariable String code) {
        user.requireAdmin();
        return writer.report(code);
    }

    /** 이미 저장된 Java 개발 과제에 Python·C++ 언어판을 붙인다(백그라운드, 차례로). 202. 진행 중이면 409, 실행 방식이 local 이면 400 */
    @Operation(summary = "개발 과제에 Python, C++ 언어판 붙이기")
    @PostMapping("/task-gen/variants")
    public ResponseEntity<VariantBackfillService.Progress> startVariants(CurrentUser user, @RequestBody VariantBackfillRequest req) {
        user.requireAdmin();
        props.requireGenerationEnabled();
        backfill.start(req.codes(), user.userId());
        return ResponseEntity.accepted().body(backfill.progress());
    }

    /** 언어판 붙이기 진행 상황: code 별 PENDING/RUNNING/SUCCEEDED/FAILED/SKIPPED + 이유 */
    @Operation(summary = "언어판 붙이기 진행 상황 조회")
    @GetMapping("/task-gen/variants")
    public VariantBackfillService.Progress variants(CurrentUser user) {
        user.requireAdmin();
        return backfill.progress();
    }
}
