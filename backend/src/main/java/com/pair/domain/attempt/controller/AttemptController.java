package com.pair.domain.attempt.controller;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.pair.domain.attempt.dto.AttemptFollowUpDto;
import com.pair.domain.attempt.dto.CheckpointLabelRequest;
import com.pair.domain.attempt.dto.StartAttemptRequest;
import com.pair.domain.attempt.dto.SaveFileRequest;
import com.pair.domain.attempt.dto.ChatRequest;
import com.pair.domain.attempt.dto.RunRequest;
import com.pair.domain.attempt.dto.FollowUpRequest;
import com.pair.domain.attempt.dto.TurnResponse;
import com.pair.domain.attempt.dto.EditDecisionRequest;
import com.pair.domain.attempt.dto.DiagnosticsRequest;
import com.pair.domain.attempt.dto.CursorRequest;
import com.pair.domain.attempt.dto.AttemptStateDto;
import com.pair.domain.attempt.dto.ChangeLanguageRequest;
import com.pair.domain.attempt.entity.Attempt;
import com.pair.domain.attempt.repository.AttemptRepository;
import com.pair.domain.attempt.service.AttemptService;
import com.pair.domain.attempt.service.RescoreService;
import com.pair.domain.attempt.repository.AttemptStateRepository;
import com.pair.domain.attempt.service.ChatAttachmentService;
import com.pair.domain.attempt.dto.ChatTurnStateDto;
import com.pair.infra.sandbox.CodeRunner;
import com.pair.infra.sandbox.JavaDiagnostics;
import com.pair.domain.task.service.TaskCatalogService;
import com.pair.domain.task.dto.TaskDefDto;
import com.pair.global.error.ApiExceptionHandler;
import com.pair.global.security.CurrentUser;
import com.pair.domain.task.repository.TaskDefRepository;

import com.fasterxml.jackson.databind.JsonNode;

@Tag(name = "응시", description = "과제 풀이 시작, 저장, 실행, AI 채팅, 제출, 리포트, 복기")
@RestController
@RequestMapping("/api")
public class AttemptController {

    private final TaskDefRepository tasks;
    private final AttemptService attempts;
    private final AttemptStateRepository store;
    private final com.pair.global.config.PairProperties props;
    private final AttemptRepository records;
    private final TaskCatalogService catalog;
    private final com.pair.domain.question.service.QuestionService questions;
    private final com.pair.domain.attempt.service.CheckpointService checkpoints;
    private final com.pair.domain.attempt.service.RollbackService rollbacks;
    private final com.pair.domain.attempt.service.ReplayTreeService replayTree;
    private final com.pair.domain.attempt.service.ReplayCompareService replayCompare;
    private final ChatAttachmentService chatAttachments;
    private final RescoreService rescores;
    private final com.pair.domain.attempt.service.AttemptRegistryService registry;
    private final com.pair.domain.attempt.service.AttemptActiveTimeService activeTime;
    private final com.pair.domain.report.service.ReportCoachingService reportCoaching;
    private final com.pair.domain.report.service.ReportEvaluationService reportEvaluation;
    private final com.pair.domain.report.service.ReportAskService reportAsk;

    public AttemptController(TaskDefRepository tasks, AttemptService attempts, AttemptStateRepository store, com.pair.global.config.PairProperties props,
            AttemptRepository records, TaskCatalogService catalog, com.pair.domain.attempt.service.CheckpointService checkpoints,
            com.pair.domain.attempt.service.RollbackService rollbacks, com.pair.domain.attempt.service.ReplayTreeService replayTree,
            com.pair.domain.question.service.QuestionService questions, com.pair.domain.attempt.service.ReplayCompareService replayCompare,
            ChatAttachmentService chatAttachments,
            RescoreService rescores, com.pair.domain.attempt.service.AttemptRegistryService registry,
            com.pair.domain.attempt.service.AttemptActiveTimeService activeTime,
            com.pair.domain.report.service.ReportCoachingService reportCoaching,
            com.pair.domain.report.service.ReportEvaluationService reportEvaluation,
            com.pair.domain.report.service.ReportAskService reportAsk) {
        this.reportAsk = reportAsk;
        this.reportCoaching = reportCoaching;
        this.reportEvaluation = reportEvaluation;
        this.activeTime = activeTime;
        this.rescores = rescores;
        this.registry = registry;
        this.tasks = tasks;
        this.attempts = attempts;
        this.store = store;
        this.props = props;
        this.records = records;
        this.catalog = catalog;
        this.questions = questions;
        this.checkpoints = checkpoints;
        this.rollbacks = rollbacks;
        this.replayTree = replayTree;
        this.replayCompare = replayCompare;
        this.chatAttachments = chatAttachments;
    }

    @Operation(summary = "자가진단 응시 시작")
    @PostMapping("/attempts")
    public Map<String, Object> start(CurrentUser user, @Valid @RequestBody StartAttemptRequest req) {
        AttemptStateDto a = attempts.startSelf(req.taskId(), user.userId());
        return Map.of("attemptId", a.id());
    }

    /**
     * 내 기록: 내 자가진단 응시 목록 (DB attempts, 최근 순). 채점이 끝난 응시는 항목 점수를 함께 준다.
     * 빈 응시는 includeEmpty=true 일 때만 empty=true 를 붙여 준다 (과제 창의 이어서 풀기용).
     */
    @Operation(summary = "내 자가진단 응시 목록 조회")
    @GetMapping("/attempts")
    public List<Map<String, Object>> list(CurrentUser user, @RequestParam(defaultValue = "false") boolean includeEmpty) {
        List<Attempt> rows = records.findByUserIdAndModeOrderByStartedAtDesc(user.userId(), Attempt.Mode.SELF)
                .stream().filter(r -> !r.isDeleted()).toList();
        Map<Long, String> codes = catalog.codes(rows.stream().map(Attempt::getTaskId).distinct().toList());
        List<Map<String, Object>> out = new java.util.ArrayList<>();
        // 같은 과제를 여러 번 푼 응시가 많아서 과제 정의는 한 번만 만든다 (응시마다 DB 에서 다시 읽지 않는다)
        Map<String, TaskDefDto> definitions = new java.util.HashMap<>();
        // 점수는 채점이 끝난 응시 것을 한꺼번에 읽는다 (응시마다 리포트를 읽으면 응시 수만큼 느려진다)
        Map<String, JsonNode> scores = store.readScores(rows.stream()
                .filter(r -> r.getStatus() == AttemptStateDto.Status.DONE).map(r -> String.valueOf(r.getId())).toList());
        // 빈 응시(풀이 중이고 AI 질문도, 파일 저장·빌드·실행도 없는 기록)를 가려내려고, 기록이 있는 응시를 한꺼번에 묻는다
        Set<String> active = store.activeIds(rows.stream()
                .filter(r -> r.getStatus() == AttemptStateDto.Status.SOLVING).map(r -> String.valueOf(r.getId())).toList());
        for (Attempt r : rows) {
            String id = String.valueOf(r.getId());
            boolean empty = r.getStatus() == AttemptStateDto.Status.SOLVING && !active.contains(id);
            if (empty && !includeEmpty) continue; // 들어갔다 아무것도 안 하고 나간 기록은 복기·대시보드에 보여 주지 않는다
            TaskDefDto task = definitions.computeIfAbsent(codes.get(r.getTaskId()), catalog::definition);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", id);
            m.put("taskId", codes.get(r.getTaskId()));
            m.put("taskTitle", task.title());
            m.put("taskType", task.type());
            m.put("startedAt", r.getStartedAt());
            m.put("status", r.getStatus());
            if (r.getLanguage() != null) m.put("language", r.getLanguage());  // 개발 과제를 푼 언어(java|python|cpp), 없으면 기준 언어
            if (empty) m.put("empty", true);
            if (r.getStatus() == AttemptStateDto.Status.DONE) {
                JsonNode rep = scores.get(id);
                if (rep != null) {
                    // version 2(감점식)만 총점이 있다. 이전 형식은 다시 채점해야 한다.
                    m.put("total", rep.path("version").asInt() >= 2 ? rep.path("total").asInt() : null);
                    m.put("legacyReport", rep.path("version").asInt() < 2);
                    for (JsonNode it : rep.path("items")) {
                        JsonNode sc = it.path("score");
                        m.put(it.path("key").asText(), sc.isNumber() ? sc.asDouble() : null);
                    }
                }
            }
            out.add(m);
        }
        return out;
    }

    /** 복기에서 제출하지 않은 풀이 지우기 */
    @Operation(summary = "제출하지 않은 풀이 삭제")
    @DeleteMapping("/attempts/{id}")
    public Map<String, Object> delete(@PathVariable String id) {
        registry.delete(id);
        return Map.of("deleted", true);
    }

    @Operation(summary = "응시 화면 상태 조회")
    @GetMapping("/attempts/{id}")
    public Map<String, Object> attempt(@PathVariable String id) {
        // 후속 질문 단계에서 응시별 질문이 아직 만들어지는 중이면 기다리지 않고 followUpGenerating=true 로 답한다(화면이 다시 읽는다).
        // 제한 시간이 지나도 없으면 고정 질문으로 채운다
        var questions = attempts.withFollowUpQuestions(store.load(id));
        AttemptStateDto a = questions.attempt();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("attempt", new AttemptFollowUpDto(a, questions.generating()));
        var def = tasks.get(a.taskId());
        m.put("task", def);
        m.put("language", attempts.language(a));
        m.put("languages", attempts.languages(a));
        // 응시 화면이 남은 턴·첨부 한도를 보여 준다. 과제에 제한이 없으면 전역 설정
        var lim = def.aiLimits();
        Map<String, Object> ai = new LinkedHashMap<>();
        ai.put("turns", lim == null ? props.assistant().maxTurns() : lim.turns());
        ai.put("maxAttach", lim == null ? chatAttachments.defaultMaxFiles() : lim.maxAttach());
        ai.put("contextChars", lim == null ? chatAttachments.defaultMaxChars() : lim.contextChars());
        m.put("aiLimits", ai);
        m.put("files", store.readFiles(id).keySet());
        m.put("readOnlyFiles", attempts.readOnlyFiles(id));
        var edits = attempts.edits(id);
        var attached = chatAttachments.views(Long.parseLong(id));
        m.put("turns", store.turns(id).stream().map(t -> view(a, t, edits.getOrDefault(t.turn(), List.of()), attached)).toList());
        m.put("chatMaxChars", props.assistant().maxInputChars());
        // 자가진단 풀이 중이면 화면을 보고 있던 시간만(여는 것도 화면 신호로 친다), 아니면 시작부터 제출까지
        m.put("elapsedSeconds", activeTime.touch(Long.parseLong(id)));
        return m;
    }

    /** 응시 화면이 보이는 동안 30초마다 보내는 신호. 지금까지 푼 시간을 돌려준다(자리를 비운 시간은 빠진다) */
    @Operation(summary = "화면 활성 신호 전송, 풀이 시간 반환")
    @PostMapping("/attempts/{id}/active")
    public Map<String, Object> active(@PathVariable String id) {
        return Map.of("elapsedSeconds", activeTime.touch(Long.parseLong(id)));
    }

    @Operation(summary = "작업 파일 내용 조회")
    @GetMapping("/attempts/{id}/file")
    public Map<String, String> file(@PathVariable String id, @RequestParam String path) {
        String content = store.readFiles(id).get(path);
        if (content == null) throw new com.pair.global.error.NotFoundException("FILE_NOT_FOUND", "없는 파일입니다: " + path);
        return Map.of("path", path, "content", content);
    }

    @Operation(summary = "작업 파일 저장")
    @PutMapping("/attempts/{id}/file")
    public Map<String, Object> save(@PathVariable String id, @RequestParam String path, @Valid @RequestBody SaveFileRequest req) {
        attempts.saveFile(id, path, req.content());
        return Map.of("saved", true);
    }

    /** 풀이 중 언어 바꾸기: 작업 파일은 그 언어판의 시작 파일로 초기화된다 */
    @Operation(summary = "풀이 언어 변경, 작업 파일 초기화")
    @PostMapping("/attempts/{id}/language")
    public Map<String, Object> changeLanguage(@PathVariable String id, @Valid @RequestBody ChangeLanguageRequest req) {
        AttemptStateDto a = attempts.changeLanguage(id, req.language());
        return Map.of("taskId", a.taskId(), "language", attempts.language(a), "languages", attempts.languages(a));
    }

    @Operation(summary = "작업 코드 빌드")
    @PostMapping("/attempts/{id}/build")
    public CodeRunner.BuildResult build(@PathVariable String id) {
        return attempts.build(id);
    }

    /**
     * 입력 중인 코드의 오류 밑줄. files 는 화면의 저장 전 내용(경로 → 내용), 서버에 저장된 나머지 파일과 합쳐 분석한다.
     * C++ 검사가 바빠 이번엔 분석하지 못했으면 204(본문 없음): 화면은 이전 밑줄을 그대로 둔다.
     */
    @Operation(summary = "입력 중인 코드의 오류 진단")
    @PostMapping("/attempts/{id}/diagnostics")
    public ResponseEntity<Map<String, List<CodeRunner.CompileDiagnostic>>> diagnostics(@PathVariable String id, @Valid @RequestBody DiagnosticsRequest req) {
        List<CodeRunner.CompileDiagnostic> found = attempts.diagnostics(id, req.files());
        return found == null ? ResponseEntity.noContent().build() : ResponseEntity.ok(Map.of("diagnostics", found));
    }

    @Operation(summary = "코드 자동완성 후보 조회")
    @PostMapping("/attempts/{id}/complete")
    public Map<String, List<JavaDiagnostics.Completion>> complete(@PathVariable String id, @Valid @RequestBody CursorRequest req) {
        return Map.of("items", attempts.complete(id, req.files(), req.path(), req.offset()));
    }

    /** 커서 위치 이름의 정의. 작업 파일 안에 없으면 definition 은 null. */
    @Operation(summary = "커서 위치 이름의 정의 조회")
    @PostMapping("/attempts/{id}/definition")
    public java.util.Map<String, JavaDiagnostics.Definition> definition(@PathVariable String id, @Valid @RequestBody CursorRequest req) {
        var d = attempts.definition(id, req.files(), req.path(), req.offset());
        var out = new java.util.HashMap<String, JavaDiagnostics.Definition>();
        out.put("definition", d);
        return out;
    }

    @Operation(summary = "작업 코드 실행")
    @PostMapping("/attempts/{id}/run")
    public CodeRunner.RunResult run(@PathVariable String id, @Valid @RequestBody(required = false) RunRequest req) {
        return attempts.run(id, req == null ? null : req.cases());
    }

    @Operation(summary = "AI 어시스턴트에게 질문")
    @PostMapping("/attempts/{id}/chat")
    public List<TurnResponse> chat(@PathVariable String id, @Valid @RequestBody ChatRequest req) {
        AttemptStateDto a = store.load(id);
        var at = attempts.checkChatRate(id);
        List<ChatTurnStateDto> added;
        try {
            added = attempts.chat(id, req.message(), req.attachments(), null);
        } catch (RuntimeException e) {
            attempts.refundChatRate(id, at);
            throw e;
        }
        var edits = attempts.edits(id);
        var attached = chatAttachments.views(Long.parseLong(id));
        return added.stream().map(t -> view(a, t, edits.getOrDefault(t.turn(), List.of()), attached)).toList();
    }

    private final java.util.concurrent.ExecutorService streams = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor();

    /**
     * 채팅 스트리밍 (Server-Sent Events). 답변 글자가 오는 대로 "delta" 이벤트로 보내고,
     * 다 받아 기록에 저장한 뒤 "done" 이벤트로 새 턴 2개(질문, 답변)를 보낸다. 실패하면 "error" 이벤트.
     */
    @Operation(summary = "AI 어시스턴트 질문(스트리밍 SSE)")
    @PostMapping(value = "/attempts/{id}/chat/stream", produces = org.springframework.http.MediaType.TEXT_EVENT_STREAM_VALUE)
    public org.springframework.web.servlet.mvc.method.annotation.SseEmitter chatStream(@PathVariable String id, @Valid @RequestBody ChatRequest req) {
        AttemptStateDto a = store.load(id);
        var at = attempts.checkChatRate(id); // 스트림을 열기 전에: 넘으면 429(오류 이벤트가 아니라)
        var emitter = new org.springframework.web.servlet.mvc.method.annotation.SseEmitter(6 * 60 * 1000L);
        streams.submit(() -> {
            try {
                List<ChatTurnStateDto> added;
                try {
                    added = attempts.chat(id, req.message(), req.attachments(), delta -> {
                        try {
                            emitter.send(org.springframework.web.servlet.mvc.method.annotation.SseEmitter.event().name("delta").data(Map.of("t", delta)));
                        } catch (java.io.IOException e) {
                            throw new java.io.UncheckedIOException(e); // 응시자가 화면을 닫으면 받기를 멈춘다
                        }
                    });
                } catch (RuntimeException e) {
                    attempts.refundChatRate(id, at); // 답을 못 받은 질문은 분당 횟수에서 뺀다
                    throw e;
                }
                var edits = attempts.edits(id);
                var attached = chatAttachments.views(Long.parseLong(id));
                emitter.send(org.springframework.web.servlet.mvc.method.annotation.SseEmitter.event().name("done")
                        .data(added.stream().map(t -> view(a, t, edits.getOrDefault(t.turn(), List.of()), attached)).toList()));
                emitter.complete();
            } catch (Exception e) {
                try {
                    emitter.send(org.springframework.web.servlet.mvc.method.annotation.SseEmitter.event().name("error").data(ApiExceptionHandler.streamError(e)));
                    emitter.complete();
                } catch (Exception ignored) {
                    emitter.completeWithError(e);
                }
            }
        });
        return emitter;
    }

    /** 질문에 붙였던 첨부의 원문(그때 AI 에게 실제로 보낸 글자). 응시 주인만(복기 화면에서 펼쳐 본다) */
    @Operation(summary = "질문 첨부 원문 조회")
    @GetMapping("/attempts/{id}/attachments/{attachmentId}")
    public ChatAttachmentService.Detail attachment(@PathVariable String id, @PathVariable long attachmentId) {
        return chatAttachments.detail(Long.parseLong(id), attachmentId);
    }

    @Operation(summary = "AI 코드 수정 제안 적용, 거절")
    @PostMapping("/attempts/{id}/edits")
    public AttemptService.EditDecision decideEdit(@PathVariable String id, @Valid @RequestBody EditDecisionRequest req) {
        return attempts.decideEdit(id, req.turn(), req.index(), "apply".equals(req.action()));
    }

    /** 복기 트리: 이 응시의 체크포인트(질문마다 하나) 목록 */
    @Operation(summary = "응시의 체크포인트 목록 조회")
    @GetMapping("/attempts/{id}/checkpoints")
    public List<com.pair.domain.attempt.service.CheckpointService.View> checkpoints(@PathVariable String id) {
        return checkpoints.list(id);
    }

    /** 체크포인트 이름 붙이기(복기 트리에서). 빈 값이면 이름을 지운다. 내 체크포인트만 */
    @Operation(summary = "체크포인트 이름 붙이기")
    @PatchMapping("/checkpoints/{checkpointId}")
    public com.pair.domain.attempt.service.CheckpointService.View renameCheckpoint(CurrentUser user, @PathVariable Long checkpointId,
            @Valid @RequestBody CheckpointLabelRequest req) {
        return checkpoints.rename(user.userId(), checkpointId, req.label());
    }

    /** 복기 트리: 이 응시가 속한 트리의 모든 응시(부모, 갈라진 질문 시점 포함). 내 응시만 */
    @Operation(summary = "복기 트리 조회")
    @GetMapping("/attempts/{id}/tree")
    public List<com.pair.domain.attempt.service.ReplayTreeService.Node> tree(CurrentUser user, @PathVariable String id) {
        return replayTree.tree(user.userId(), id);
    }

    /** 복기 비교: 두 풀이의 감점 근거를 항목·체크별로 나란히 준다(채점이 끝난 내 풀이만) */
    @Operation(summary = "두 풀이의 감점 근거 비교")
    @GetMapping("/attempts/{id}/compare")
    public com.pair.domain.attempt.service.ReplayCompareService.Result compare(CurrentUser user, @PathVariable String id, @RequestParam("with") String with) {
        return replayCompare.compare(user.userId(), id, with);
    }

    /** 복기 비교: 과제 원본과 두 풀이의 최종 코드(코드 변경 비교용). 원본·A·B 가 모두 같은 파일은 뺀다. 내 자가진단 응시만 */
    @Operation(summary = "두 풀이의 최종 코드 비교")
    @GetMapping("/attempts/{id}/compare/files")
    public List<com.pair.domain.attempt.service.ReplayCompareService.FileDiff> compareFiles(CurrentUser user, @PathVariable String id,
            @RequestParam("with") String with) {
        return replayCompare.files(user.userId(), id, with);
    }

    /** 롤백: 체크포인트에서 갈라진 새 응시를 만든다 */
    @Operation(summary = "체크포인트로 롤백, 새 응시 생성")
    @PostMapping("/checkpoints/{checkpointId}/rollback")
    public com.pair.domain.attempt.service.RollbackService.Result rollback(CurrentUser user, @PathVariable Long checkpointId) {
        return rollbacks.rollback(user.userId(), checkpointId);
    }

    @Operation(summary = "풀이 제출")
    @PostMapping("/attempts/{id}/submit")
    public AttemptStateDto submit(@PathVariable String id) {
        return attempts.submit(id);
    }

    @Operation(summary = "후속 질문 답변 제출")
    @PostMapping("/attempts/{id}/followups")
    public AttemptStateDto followUps(@PathVariable String id, @Valid @RequestBody FollowUpRequest req) {
        return attempts.followUps(id, req.answers());
    }

    @Operation(summary = "응시 다시 채점")
    @PostMapping("/attempts/{id}/rescore")
    public AttemptStateDto rescore(@PathVariable String id) {
        return rescores.rescore(id);
    }

    @Operation(summary = "채점 리포트 조회")
    @GetMapping("/attempts/{id}/report")
    public Map<String, Object> report(CurrentUser user, @PathVariable String id) {
        AttemptStateDto a = store.load(id);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("status", a.status());
        m.put("error", a.error());
        m.put("taskCode", a.taskId());  // 푼 언어판의 과제 code(언어를 고르지 않았으면 기준 과제)
        JsonNode report = a.status() == AttemptStateDto.Status.DONE ? withAttachments(store.readReport(id), Long.parseLong(id)) : null;
        m.put("report", report);
        // 문항(객관식·단답형) 점수는 6개 역량 점수와 따로 보여 준다. 문항이 없으면 null. 정답은 제출 뒤 리포트에서만 나간다.
        m.put("questions", a.status() == AttemptStateDto.Status.DONE ? questions.report(Long.parseLong(id)) : null);
        // 자가진단은 응시자 본인용 coaching, 실전은 기업 담당자용 evaluation 만 채운다(다른 쪽은 null)
        m.put("coaching", report == null ? null : reportCoaching.coaching(Long.parseLong(id), report));
        m.put("evaluation", report == null ? null : reportEvaluation.evaluation(Long.parseLong(id), report));
        // 리포트 근거 질문을 지금 사용자가 할 수 있는지와 응시자 모드의 크레딧 비용
        m.put("reportAsk", report == null ? com.pair.domain.report.dto.ReportAskDto.OFF : reportAsk.availability(user, Long.parseLong(id)));
        return m;
    }

    /**
     * 리포트의 대화 기록(transcript)은 채점 때 저장한 사본이라 첨부 정보가 없다. 복기 화면이 붙였던 파일을 보여 줄 수 있게
     * 질문 턴마다 첨부 목록(attachments)을 읽을 때 얹는다. 저장된 리포트는 바꾸지 않는다.
     */
    private JsonNode withAttachments(JsonNode report, long attemptId) {
        if (report == null || !report.path("transcript").isArray()) return report;
        var attached = chatAttachments.views(attemptId);
        if (attached.isEmpty()) return report;
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        JsonNode copy = report.deepCopy();
        for (JsonNode t : copy.get("transcript")) {
            var list = attached.get(t.path("turn").asInt(-1));
            if (list != null && t instanceof com.fasterxml.jackson.databind.node.ObjectNode o) o.set("attachments", mapper.valueToTree(list));
        }
        return copy;
    }

    private static TurnResponse view(AttemptStateDto a, ChatTurnStateDto t, List<AttemptService.EditView> edits,
            Map<Integer, List<ChatAttachmentService.View>> attached) {
        long s = Math.max(0, Duration.between(a.startedAt(), t.at()).toSeconds());
        return new TurnResponse(t.turn(), t.role(), String.format("%02d:%02d:%02d", s / 3600, (s % 3600) / 60, s % 60), t.text(), edits,
                attached.getOrDefault(t.turn(), List.of()));
    }
}
