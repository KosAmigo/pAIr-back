package com.pair.domain.attempt.service;

import com.pair.domain.attempt.dto.AttemptStateDto;
import com.pair.domain.attempt.dto.ChatTurnStateDto;
import com.pair.domain.attempt.entity.Attempt;
import com.pair.domain.attempt.exception.AttemptNotFoundException;
import com.pair.domain.attempt.exception.AttemptStateException;
import com.pair.domain.attempt.exception.ChatTurnLimitException;
import com.pair.domain.attempt.exception.FileNotEditableException;
import com.pair.domain.attempt.repository.AttemptStateRepository;
import com.pair.global.error.BadRequestException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeSet;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import com.pair.infra.ai.AiUnavailableException;
import com.pair.infra.ai.AssistantClient;
import com.pair.domain.attempt.dto.ChatTurnStateDto.AssistantRequest;
import com.pair.domain.attempt.dto.ChatTurnStateDto.Message;
import com.pair.global.config.PairProperties;
import com.pair.domain.credit.service.CreditService;
import com.pair.domain.attempt.service.ChatAttachmentService.Ref;
import com.pair.domain.attempt.service.ChatAttachmentService.Resolved;
import com.pair.domain.attempt.repository.ChatTurnRepository;
import com.pair.infra.sandbox.CodeRunner;
import com.pair.infra.sandbox.JavaDiagnostics;
import com.pair.infra.sandbox.OutputCases;
import com.pair.infra.sandbox.SourceLanguage;
import com.pair.domain.task.service.TaskMaterialService;
import com.pair.domain.scoring.service.ScoringService;
import com.pair.domain.task.service.TaskCatalogService;
import com.pair.domain.task.dto.AiLimitsDto;
import com.pair.domain.task.dto.TaskDefDto;
import com.pair.domain.task.entity.Task;
import com.pair.domain.task.repository.TaskDefRepository;

import com.fasterxml.jackson.databind.JsonNode;

@Slf4j
@Service
@RequiredArgsConstructor
public class AttemptService {

    private final AttemptStateRepository store;
    private final TaskDefRepository tasks;
    private final CodeRunner runner;
    private final AssistantClient assistant;
    private final ScoringService scoring;
    private final PairProperties props;
    private final TaskCatalogService catalog;
    private final AttemptRegistryService registry;
    private final CheckpointService checkpoints;
    private final CreditService credits;
    private final ChatTurnRepository chatRecords;
    private final TransactionTemplate transactions;
    private final ChatAttachmentService attachments;
    private final JavaDiagnostics diagnostics;
    private final TaskMaterialService materials;
    private final RunRateLimitService runRateLimit;
    private final ChatRateLimitService chatRateLimit;
    private final AttemptDeadlineService deadline;
    private final FollowUpQuestionService followUpQuestions;

    /** 공개한 자가진단(SELF) 과제만. 응시 행(DB)을 먼저 만들고 그 ID 로 파일을 만든다 */
    @Transactional
    public AttemptStateDto startSelf(String taskCode, Long userId) {
        Task t = catalog.require(taskCode);
        if (t.getUsage() != Task.Usage.SELF) throw new BadRequestException("자가진단 과제가 아닙니다: " + taskCode);
        // 다른 언어판은 기준 과제도 공개 중이어야 한다
        if (t.getStatus() != Task.Status.OPEN
                || t.getBaseTaskId() != null && catalog.require(t.getBaseTaskId()).getStatus() != Task.Status.OPEN) {
            throw new BadRequestException("TASK_NOT_OPEN", "지금은 응시할 수 없는 과제입니다.");
        }
        credits.checkAttempt(userId);
        Instant now = Instant.now();
        Attempt r = registry.save(Attempt.self(userId, t.getId(), props.assistant().model(), now));
        credits.chargeAttempt(userId, r.getId());
        return createFiles(r, catalog.definitionCode(t));
    }

    /** 이미 만든 응시 행(DB)에 작업 파일을 만든다 */
    public AttemptStateDto createFiles(Attempt r, String definitionCode) {
        TaskDefDto task = tasks.get(definitionCode);
        String id = String.valueOf(r.getId());
        AttemptStateDto a = new AttemptStateDto(id, task.id(), props.assistant().provider(), r.getAssistantModel(),
                r.getStartedAt(), null, null, null, AttemptStateDto.Status.SOLVING, List.of(), null, null);
        store.create(a, tasks.visibleFiles(task.id()));
        store.appendEvent(id, "start", Map.of("taskId", task.id()));
        return a;
    }

    /** 응시에서 고를 수 있는 언어(기준 판 먼저). 자가진단은 시작할 때 고른 언어 하나뿐이고, 실전만 언어판 전체 */
    public List<String> languages(AttemptStateDto a) {
        if (!isLive(a.id())) return List.of(language(a));
        return catalog.allVariants(a.taskId()).stream().map(TaskCatalogService.Variant::language).toList();
    }

    private boolean isLive(String id) {
        return registry.find(id).map(r -> r.getMode() == Attempt.Mode.LIVE).orElse(false);
    }

    /** 지금 쓰는 언어(java | python | cpp) */
    public String language(AttemptStateDto a) {
        return SourceLanguage.of(tasks.visibleFiles(a.taskId()).keySet()).name().toLowerCase(java.util.Locale.ROOT);
    }

    /**
     * 풀이 중인 실전 개발 과제의 언어를 바꾼다. 작업 파일은 그 언어판의 시작 파일로 초기화한다(쓰던 코드는 버린다).
     * 같은 언어를 다시 고르면 아무것도 하지 않는다.
     */
    public AttemptStateDto changeLanguage(String id, String language) {
        var lock = lock(id);
        lock.lock();
        try {
            AttemptStateDto a = store.load(id);
            if (!isLive(id)) throw new BadRequestException("자가진단은 시작할 때 고른 언어로 풉니다.");
            if (a.status() != AttemptStateDto.Status.SOLVING) {
                throw new com.pair.global.error.ConflictException("이미 제출한 응시는 언어를 바꿀 수 없습니다.");
            }
            if (!tasks.get(a.taskId()).isDev()) throw new BadRequestException("개발 과제만 언어를 바꿀 수 있습니다.");
            String target = language == null ? "" : language.toLowerCase(java.util.Locale.ROOT);
            if (target.equals(language(a))) return a;
            if (!languages(a).contains(target)) throw new BadRequestException("이 과제에서 고를 수 없는 언어입니다: " + language);
            Attempt r = registry.find(id).orElseThrow(() -> new AttemptNotFoundException("없는 응시입니다: " + id));
            String code = catalog.definitionCode(catalog.require(r.getTaskId()), target);
            transactions.executeWithoutResult(s -> {
                store.replaceWorkspace(id, target, tasks.visibleFiles(code));
                store.appendEvent(id, "language", Map.of("language", target, "taskId", code));
            });
            return store.load(id);
        } finally {
            lock.unlock();
        }
    }

    public String assistantModel() {
        return props.assistant().model();
    }

    public void saveFile(String id, String path, String content) {
        deadline.requireOpen(id);
        AttemptStateDto a = requireStatus(id, AttemptStateDto.Status.SOLVING);
        requireWritable(id, path);
        store.writeWorkspaceFile(id, path, content);
        store.appendEvent(id, "save", Map.of("path", path, "length", content.length(), "content", content));
        TaskDefDto task = tasks.get(a.taskId());
        if (!task.isDev() && path.equals(task.editableFile()) && content.length() >= 300
                && task.requiredHeadings().stream().allMatch(content::contains)
                && sectionsFilled(content, task.requiredHeadings())) {
            markFirstValid(a);
        }
    }

    public CodeRunner.RunResult run(String id) {
        return run(id, null);
    }

    /** selected 가 null 이면 모든 사례, 아니면 그 이름의 사례만(출력 비교형). 일부만 돌린 결과는 첫 유효 결과로 세지 않는다 */
    public CodeRunner.RunResult run(String id, List<String> selected) {
        deadline.requireOpen(id);
        AttemptStateDto a = requireStatus(id, AttemptStateDto.Status.SOLVING);
        Map<String, String> original = tasks.visibleFiles(a.taskId());
        Map<String, String> sources = runSources(id, original, selected);
        if (selected != null && OutputCases.isOutputTask(original.keySet()) && sources.keySet().stream().noneMatch(OutputCases::isInput)) {
            throw new BadRequestException("실행할 사례가 없습니다. 비어 있지 않은 사례를 골라 주세요.");
        }
        checkRunRate(id);
        CodeRunner.RunResult r = runner.run(sources);
        // 출력 비교형: 공개 예시의 기대 출력은 과제 원본에서 읽는다
        if (OutputCases.isOutputTask(original.keySet())) r = OutputCases.judge(r, original, sources, true);
        Map<String, Object> ev = new HashMap<>(CodeRunner.summary(r));
        store.appendEvent(id, "run", ev);
        // 첫 유효 결과: src 코드를 원본에서 고친 뒤 테스트가 전부 통과한 첫 실행.
        // (원본 코드도 보이는 테스트 1개는 통과하므로 src 변경을 함께 본다. 테스트 추가 여부는 따지지 않는다.)
        boolean srcChanged = sources.entrySet().stream()
                .anyMatch(e -> e.getKey().startsWith("src/") && !e.getValue().equals(original.get(e.getKey())));
        if (r.allPassed() && srcChanged && selected == null) markFirstValid(a);
        return r;
    }

    /** 실행할 파일: 작업 폴더의 src/, test/ 중 과제 언어의 소스. 출력 비교형은 비어 있지 않은 cases/*.in 도 */
    private Map<String, String> runSources(String id, Map<String, String> original, List<String> selected) {
        SourceLanguage language = SourceLanguage.of(original.keySet());
        Map<String, String> sources = new HashMap<>();
        boolean outputTask = OutputCases.isOutputTask(original.keySet());
        store.readFiles(id).forEach((k, v) -> {
            if ((k.startsWith("src/") || k.startsWith("test/")) && language.isSource(k)
                    || outputTask && OutputCases.isInput(k) && !v.isBlank() && (selected == null || selected.contains(OutputCases.caseName(k)))) sources.put(k, v);
        });
        return sources;
    }

    /** 빌드·실행 횟수 제한. 자가진단은 회원 1명, 실전(회원 없음)은 응시 1건 단위로 센다 */
    private void checkRunRate(String id) {
        runRateLimit.check(rateKey(id));
    }

    /**
     * AI 채팅 분당 호출 제한(1인·서비스 전체). 스트리밍은 답을 다른 스레드에서 받으므로, 컨트롤러가 스트림을 열기 전에
     * 이것을 불러야 넘었을 때 오류 이벤트가 아니라 429 로 돌려줄 수 있다
     */
    public String checkChatRate(String id) {
        deadline.requireOpen(id); // 스트림을 열기 전에 마감 오류(409)로 돌려준다
        return chatRateLimit.check(rateKey(id));
    }

    /** 답을 못 받은 질문의 횟수를 되돌린다. countId 는 {@link #checkChatRate} 가 돌려준 값 */
    public void refundChatRate(String id, String countId) {
        chatRateLimit.refund(rateKey(id), countId);
    }

    private String rateKey(String id) {
        Long userId = registry.find(id).map(Attempt::getUserId).orElse(null);
        return userId != null ? "user:" + userId : "attempt:" + id;
    }

    public CodeRunner.BuildResult build(String id) {
        deadline.requireOpen(id);
        AttemptStateDto a = requireStatus(id, AttemptStateDto.Status.SOLVING);
        checkRunRate(id);
        Map<String, String> sources = runSources(id, tasks.visibleFiles(a.taskId()), null);
        CodeRunner.BuildResult r = runner.build(sources);
        store.appendEvent(id, "build", Map.of("compiled", r.compiled(), "diagnostics", r.diagnostics().size(), "millis", r.millis()));
        return r;
    }

    /**
     * 입력 중인 코드의 오류 밑줄. 저장된 파일 위에 화면에서 아직 저장하지 않은 내용(overrides)을 덮어 분석한다.
     * 파일을 저장하거나 기록을 남기지 않는다.
     */
    public List<CodeRunner.CompileDiagnostic> diagnostics(String id, Map<String, String> overrides) {
        if (isSandboxCheckRequest(overrides)) return sandboxCheck(id, overrides);
        return diagnostics.check(editorSources(id, overrides));
    }

    /** 화면이 보낸 파일이 Python·C++ 뿐이면 샌드박스 검사로 본다. 과제 언어가 아니면 아래에서 보낸 파일이 쓰이지 않아 해가 없다 */
    private static boolean isSandboxCheckRequest(Map<String, String> overrides) {
        return overrides != null
                && overrides.keySet().stream().anyMatch(k -> SourceLanguage.CPP.isSource(k) || SourceLanguage.PYTHON.isSource(k))
                && overrides.keySet().stream().noneMatch(SourceLanguage.JAVA::isSource);
    }

    /**
     * Python·C++ 입력 중 오류: 저장된 파일 위에 화면의 저장 전 내용을 덮어 샌드박스 서버의 컴파일러로 검사한다.
     * 서버가 바쁘거나 닿지 않으면 null(이번엔 분석하지 못함). 파일을 저장하거나 기록을 남기지 않는다.
     */
    private List<CodeRunner.CompileDiagnostic> sandboxCheck(String id, Map<String, String> overrides) {
        AttemptStateDto a = requireStatus(id, AttemptStateDto.Status.SOLVING);
        runRateLimit.checkLive(rateKey(id));
        Map<String, String> sources = runSources(id, tasks.visibleFiles(a.taskId()), null);
        // 새 파일은 받지 않는다: 이미 있는 작업 파일의 수정본만 덮어쓴다
        overrides.forEach((k, v) -> {
            if (v != null && sources.containsKey(k)) sources.put(k, v);
        });
        try {
            return runner.check(sources).diagnostics();
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** 커서 앞 "식." 의 멤버 자동 완성. offset 은 path 파일 안의 글자 위치. */
    public List<JavaDiagnostics.Completion> complete(String id, Map<String, String> overrides, String path, int offset) {
        return diagnostics.complete(editorSources(id, overrides), path, offset);
    }

    /** 커서 위치 이름의 정의. 작업 파일 안에 없으면 null. */
    public JavaDiagnostics.Definition definition(String id, Map<String, String> overrides, String path, int offset) {
        return diagnostics.definition(editorSources(id, overrides), path, offset);
    }

    /** 편집기 도우미(오류·완성·정의)가 분석할 파일: 저장된 .java 위에 화면의 저장 전 내용을 덮는다. */
    private Map<String, String> editorSources(String id, Map<String, String> overrides) {
        requireStatus(id, AttemptStateDto.Status.SOLVING);
        Map<String, String> sources = new HashMap<>();
        store.readFiles(id).forEach((k, v) -> {
            if (isJavaSource(k)) sources.put(k, v);
        });
        if (overrides != null) {
            overrides.forEach((k, v) -> {
                // 새 파일은 받지 않는다: 이미 있는 작업 파일의 수정본만 덮어쓴다
                if (v != null && sources.containsKey(k)) sources.put(k, v);
            });
        }
        return sources;
    }

    private static boolean isJavaSource(String path) {
        return (path.startsWith("src/") || path.startsWith("test/")) && path.endsWith(".java");
    }

    /**
     * 응시마다 잠금. 같은 응시의 채팅과 수정 제안 결정은 한 번에 하나씩, 다른 응시끼리는 동시에 처리한다.
     * AI 답을 기다리는 동안 쥐므로 synchronized 가 아니라 ReentrantLock 이다(가상 스레드가 실제 스레드에 고정되지 않게).
     */
    private final java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.locks.ReentrantLock> locks = new java.util.concurrent.ConcurrentHashMap<>();

    private java.util.concurrent.locks.ReentrantLock lock(String id) {
        return locks.computeIfAbsent(id, k -> new java.util.concurrent.locks.ReentrantLock());
    }

    public List<ChatTurnStateDto> chat(String id, String message) {
        return chat(id, message, null);
    }

    /** onDelta 가 있으면 답변을 스트리밍으로 받으며 글자가 오는 대로 넘긴다. 다 받은 뒤에 대화 기록에 저장한다. */
    public List<ChatTurnStateDto> chat(String id, String message, java.util.function.Consumer<String> onDelta) {
        return chat(id, message, List.of(), onDelta);
    }

    /** refs: 질문에 붙인 첨부(파일 트리에서 끌어온 작업 파일·과제 PDF 쪽). 없으면 빈 목록 */
    public List<ChatTurnStateDto> chat(String id, String message, List<Ref> refs, java.util.function.Consumer<String> onDelta) {
        var lock = lock(id);
        // 앞 질문의 답을 받는 중이면 기다리지 않고 거절한다(느린 답 하나가 뒤 요청을 줄줄이 붙잡지 않게)
        if (!lock.tryLock()) throw new com.pair.global.error.ConflictException("앞 질문의 답변을 받는 중입니다. 답이 끝난 뒤에 다시 질문해 주세요.");
        try {
            return chatLocked(id, message, refs, onDelta);
        } finally {
            lock.unlock();
        }
    }

    /**
     * AI 에게 묻는다. OpenAI 가 안 되면(연결·시간 초과·오류) 대체 모델(Claude)로 한 번 더 묻는다.
     * 스트리밍에서 이미 글자를 화면에 보냈다면 이어 붙일 수 없어 그대로 실패시킨다.
     */
    private AssistantClient.Reply ask(AssistantRequest req, java.util.function.Consumer<String> onDelta) {
        boolean[] streamed = {false};
        java.util.function.Consumer<String> tracked = onDelta == null ? null : t -> {
            streamed[0] = true;
            onDelta.accept(t);
        };
        try {
            return tracked == null ? assistant.send(req) : assistant.stream(req, tracked);
        } catch (com.pair.infra.ai.AiUnavailableException e) {
            if (streamed[0] || !assistant.hasFallback()) throw e;
            log.warn("AI 채팅이 실패해 대체 모델로 다시 묻습니다: {}", e.getMessage());
            return onDelta == null ? assistant.sendFallback(req) : assistant.streamFallback(req, onDelta);
        }
    }

    /**
     * 질문 하나의 처리는 세 단계다. AI 호출(수 초~수 분)은 트랜잭션 밖에 두어 DB 연결과 회원 행 잠금을 잡지 않는다.
     * 1) 크레딧 미리 차감(짧은 트랜잭션, 잠그고 잔액 확인)  2) AI 호출  3) 질문·답 저장 + 체크포인트 + 차감 확정을 짧은 트랜잭션 하나로
     * (2, 3 이 실패하면 미리 차감한 크레딧을 돌려준다)
     */
    private List<ChatTurnStateDto> chatLocked(String id, String message, List<Ref> refs, java.util.function.Consumer<String> onDelta) {
        deadline.requireOpen(id);
        AttemptStateDto a = requireStatus(id, AttemptStateDto.Status.SOLVING);
        int limit = props.assistant().maxInputChars();
        if (limit > 0 && message.length() > limit) {
            throw new BadRequestException("질문은 " + limit + "자 이하로 입력하세요. (현재 " + message.length() + "자)");
        }
        Attempt record = registry.find(id).orElseThrow(() -> new AttemptNotFoundException("없는 응시입니다: " + id));
        // 첨부는 AI 를 부르기 전에 검증하고 글자를 읽는다. 틀리면 AI 도 크레딧도 건드리지 않는다
        Map<String, String> filesAtAsk = store.readFiles(id);
        AiLimitsDto limits = tasks.get(a.taskId()).aiLimits();
        List<Resolved> resolved = attachments.resolve(record.getId(), filesAtAsk, refs, limits);
        List<ChatTurnStateDto> history = store.turns(id);
        int maxTurns = limits == null ? props.assistant().maxTurns() : limits.turns();
        if (history.size() / 2 >= maxTurns) {
            throw new ChatTurnLimitException(maxTurns);
        }
        ChatAttachmentService.Built built = attachments.build(record.getId(), history, message, resolved);
        List<Message> msgs = built.messages();
        // 질문을 보낸 순간의 파일 상태(위에서 읽은 filesAtAsk)는 체크포인트에 저장한다
        String system = props.assistant().systemPrompt() + editGuide(new TreeSet<>(filesAtAsk.keySet()))
                + (built.hasAttachments() ? ChatAttachmentService.systemNote() : "");
        AssistantRequest req = new AssistantRequest(a.model(), props.assistant().maxOutputTokens(),
                props.assistant().reasoningEffort(), system, List.copyOf(msgs));
        Instant askedAt = Instant.now();
        // AI 를 부르기 전에 크레딧을 먼저 차감한다(잠그고 잔액 확인): 동시에 질문해도 잔액만큼만 답이 나간다. 답을 못 만들면 아래에서 돌려준다
        Long userId = record.getUserId();
        Long holdId = userId == null ? null : transactions.execute(status -> credits.holdChat(userId, resolved.size()));
        try {
            return answer(id, a, record, req, onDelta, history, message, resolved, filesAtAsk, askedAt, holdId);
        } catch (RuntimeException e) {
            refundChatHold(userId, holdId);
            throw e;
        }
    }

    /** 미리 차감한 채팅 크레딧을 돌려준다. 돌려주기가 실패하면 오류 로그를 남기고 원래 오류를 그대로 던지게 둔다 */
    private void refundChatHold(Long userId, Long holdId) {
        if (holdId == null) return;
        try {
            transactions.executeWithoutResult(status -> credits.refundChat(userId, holdId));
        } catch (RuntimeException refundFailure) {
            log.error("채팅 크레딧 환불에 실패했습니다: userId={} holdId={}", userId, holdId, refundFailure);
        }
    }

    private List<ChatTurnStateDto> answer(String id, AttemptStateDto a, Attempt record, AssistantRequest req, java.util.function.Consumer<String> onDelta,
                                          List<ChatTurnStateDto> history, String message, List<Resolved> resolved,
                                          Map<String, String> filesAtAsk, Instant askedAt, Long holdId) {
        // 실패하면 예외 → 질문도 저장하지 않는다
        AssistantClient.Reply reply = ask(req, onDelta);
        if (reply.text().isBlank()) {
            // 추론 모델이 한도 안에서 답을 끝내지 못하면 빈 답이 온다. 저장하지 않고 다시 보내게 한다.
            store.appendEvent(id, "chatEmpty", Map.of("finishReason", reply.finishReason(), "outputTokens", reply.outputTokens()));
            throw AiUnavailableException.forUser("AI가 답변을 끝내지 못했습니다(" + reply.finishReason()
                    + "). 질문을 조금 나누거나 범위를 좁혀 다시 보내 주세요. 이 실패는 채점에 반영되지 않습니다.");
        }
        int n = history.size();
        ChatTurnStateDto user = new ChatTurnStateDto(n + 1, "user", askedAt, message, null, null, null, null, null, null);
        ChatTurnStateDto ai = new ChatTurnStateDto(n + 2, "ai", Instant.now(), reply.text(), a.provider(), reply.model(), req,
                reply.inputTokens(), reply.outputTokens(), reply.latencyMs());
        // 하나라도 실패하면 질문·답·체크포인트·차감 확정이 모두 취소되고, 호출한 쪽이 미리 차감한 크레딧을 돌려준다
        transactions.executeWithoutResult(status -> {
            checkpoints.appendQuestion(id, user, filesAtAsk);
            store.appendTurn(id, ai);
            Long userTurnId = chatRecords.findByAttemptIdAndTurnNo(record.getId(), user.turn())
                    .orElseThrow(() -> new IllegalStateException("질문 대화 기록을 찾을 수 없습니다.")).getId();
            attachments.save(userTurnId, resolved);
            if (holdId != null) {
                Long turnId = chatRecords.findByAttemptIdAndTurnNo(record.getId(), ai.turn())
                        .orElseThrow(() -> new IllegalStateException("AI 대화 기록을 찾을 수 없습니다.")).getId();
                credits.confirmChat(holdId, turnId);
            }
            store.appendEvent(id, "chat", Map.of("turn", ai.turn(), "inputTokens", reply.inputTokens(), "outputTokens", reply.outputTokens()));
        });
        return List.of(user, ai);
    }

    /** 어시스턴트에 알려 주는 파일 목록과 수정 제안 형식. 요청 원문(systemPrompt)에 함께 남는다. */
    static String editGuide(java.util.Collection<String> files) {
        return "\n\n" + EDIT_GUIDE + "\n응시자 작업 폴더의 파일: " + String.join(", ", files);
    }

    static final String EDIT_GUIDE = """
            파일을 고치거나 새로 만들자고 제안할 때는 설명 뒤에 아래 형식의 수정 블록을 붙이세요. 응시자가 [적용]을 누르면 파일에 반영되고, [거절]하면 반영되지 않습니다.
            ```edit path=파일 경로
            <<<<<<< SEARCH
            바꿀 원래 내용
            =======
            새 내용
            >>>>>>> REPLACE
            ```
            - SEARCH 에는 응시자가 대화에 붙여 넣은 내용 중 바꿀 줄을 한 글자도 바꾸지 말고 그대로 적습니다. 보지 못한 내용은 지어내지 마세요.
            - 한 블록에 SEARCH/REPLACE 쌍을 여러 개 넣을 수 있습니다. 새 파일을 만들 때는 SEARCH 를 비워 둡니다.
            - 코드를 보여 주기만 할 때는 일반 코드 블록을 씁니다.""";

    /** 화면에 보여 줄 수정 제안. status: PENDING(결정 전), APPLIED(적용), REJECTED(거절). applicable: 지금 파일에 적용할 수 있는지. */
    public record EditView(int index, String path, List<EditProposalService.Hunk> hunks, boolean newFile, String status, boolean applicable) {}

    public Map<Integer, List<EditView>> edits(String id) {
        Map<String, String> files = store.readFiles(id);
        Map<String, String> decided = decisions(store.events(id, "aiEdit"));
        java.util.Set<String> readOnly = readOnlyFiles(id);
        SourceLanguage language = languageOf(id);
        Map<Integer, List<EditView>> out = new LinkedHashMap<>();
        for (ChatTurnStateDto t : store.turns(id)) {
            if (!"ai".equals(t.role())) continue;
            List<EditView> list = new ArrayList<>();
            for (EditProposalService.Proposal p : EditProposalService.parse(t.text())) {
                String status = decided.getOrDefault(t.turn() + ":" + p.index(), "PENDING");
                boolean ok = !status.equals("APPLIED") && !readOnly.contains(p.path())
                        && (files.containsKey(p.path()) || newFileAllowed(p.path(), language)) && EditProposalService.apply(p, files.get(p.path())).isPresent();
                list.add(new EditView(p.index(), p.path(), p.hunks(), p.newFile(), status, ok));
            }
            if (!list.isEmpty()) out.put(t.turn(), list);
        }
        return out;
    }

    /** 결과: 적용했으면 바뀐 파일 내용을 함께 돌려준다. */
    public record EditDecision(String status, String path, String content) {}

    public EditDecision decideEdit(String id, int turn, int index, boolean apply) {
        var lock = lock(id);
        lock.lock();
        try {
            return decideEditLocked(id, turn, index, apply);
        } finally {
            lock.unlock();
        }
    }

    private EditDecision decideEditLocked(String id, int turn, int index, boolean apply) {
        // 마감 확인을 맨 앞에서: 시험이 끝난 뒤에는 빈 파일도 [적용함] 기록도 남기지 않는다
        deadline.requireOpen(id);
        requireStatus(id, AttemptStateDto.Status.SOLVING);
        ChatTurnStateDto t = store.turns(id).stream().filter(x -> x.turn() == turn && "ai".equals(x.role())).findFirst()
                .orElseThrow(() -> new BadRequestException("AI 답변 #T" + turn + " 이 없습니다."));
        EditProposalService.Proposal p = EditProposalService.parse(t.text()).stream().filter(x -> x.index() == index).findFirst()
                .orElseThrow(() -> new BadRequestException("수정 제안을 찾을 수 없습니다."));
        String key = turn + ":" + index;
        String prev = decisions(store.events(id, "aiEdit")).get(key);
        if ("APPLIED".equals(prev)) throw new AttemptStateException("이미 적용한 제안입니다.");
        if (!apply) {
            store.appendEvent(id, "aiEdit", Map.of("turn", turn, "index", index, "path", p.path(), "action", "reject"));
            return new EditDecision("REJECTED", p.path(), null);
        }
        // 적용 기록을 남기기 전에 막는다 (기록이 먼저 남으면 거부됐는데도 "적용함"으로 보인다)
        requireWritable(id, p.path());
        Map<String, String> files = store.readFiles(id);
        if (!files.containsKey(p.path()) && !newFileAllowed(p.path(), languageOf(id))) {
            throw new FileNotEditableException("이 위치에는 새 파일을 만들 수 없습니다: " + p.path());
        }
        Optional<String> next = EditProposalService.apply(p, files.get(p.path()));
        if (next.isEmpty()) {
            throw new AttemptStateException("지금 파일에서 바꿀 부분을 찾지 못해 적용할 수 없습니다. 코드 보기로 내용을 확인하고 직접 고쳐 주세요.");
        }
        // 새 파일 만들기, 적용 기록, 내용 저장은 하나로 묶는다: 하나라도 실패하면 빈 파일도 "적용함" 기록도 남지 않는다
        boolean newFile = !files.containsKey(p.path());
        transactions.executeWithoutResult(status -> {
            if (newFile) store.createWorkspaceFile(id, p.path());
            store.appendEvent(id, "aiEdit", Map.of("turn", turn, "index", index, "path", p.path(), "action", "apply", "newFile", newFile));
            saveFile(id, p.path(), next.get());
        });
        return new EditDecision("APPLIED", p.path(), next.get());
    }

    /** 이벤트에서 "턴:번호" → APPLIED/REJECTED. 거절한 뒤 적용하면 적용으로 본다. */
    static Map<String, String> decisions(List<JsonNode> events) {
        Map<String, String> m = new HashMap<>();
        for (JsonNode e : events) {
            if (!"aiEdit".equals(e.path("type").asText())) continue;
            String key = e.path("turn").asInt() + ":" + e.path("index").asInt();
            if ("APPLIED".equals(m.get(key))) continue;
            m.put(key, "apply".equals(e.path("action").asText()) ? "APPLIED" : "REJECTED");
        }
        return m;
    }

    /** 후속 질문 단계인데 응시별 질문이 아직 없으면 기다리지 않고 만드는 중으로 돌려준다. 제한 시간이 지났으면 고정 질문을 채운 상태를 돌려준다 */
    public FollowUpQuestionService.Questions withFollowUpQuestions(AttemptStateDto a) {
        return followUpQuestions.ensureQuestions(a);
    }

    public AttemptStateDto submit(String id) {
        AttemptStateDto a = requireStatus(id, AttemptStateDto.Status.SOLVING);
        AttemptStateDto next = a.withSubmitted(Instant.now());
        // 읽은 뒤 다른 요청이 먼저 제출했을 수 있으니 DB 에서 "풀이 중일 때만" 바꾼다. 진 쪽은 기록도 후속 질문 생성도 하지 않는다
        if (!registry.submit(id, next.submittedAt())) {
            throw new AttemptStateException("이미 제출한 응시입니다.");
        }
        if (AttemptRegistryService.parse(id) == null) store.save(next);
        store.appendEvent(id, "submit", Map.of());
        followUpQuestions.startAsync(id);
        return next;
    }

    /**
     * 후속 질문을 마치고 채점을 시작한다. 상태 확인과 변경(FOLLOWUP → SCORING)을 DB 에서 한 번에 해서,
     * 동시에 여러 번 불려도 하나만 답을 저장하고 채점을 맡긴다. 나머지는 AttemptStateException.
     */
    public AttemptStateDto followUps(String id, List<String> answers) {
        AttemptStateDto a = requireStatus(id, AttemptStateDto.Status.FOLLOWUP);
        List<String> given = answers == null ? List.of() : List.copyOf(answers);
        // 화면에 보인 응시별 질문이 있으면 그대로, 없으면(옛 응시, 아직 못 만듦) 과제 고정 질문
        AttemptStateDto next = a.followUpQuestions() != null && !a.followUpQuestions().isEmpty()
                ? a.withFollowUps(given, Instant.now())
                : a.withFollowUps(given, tasks.get(a.taskId()).followUps(), null, Instant.now());
        if (!registry.startScoring(id, next.followupsDoneAt())) {
            throw new AttemptStateException("이미 제출한 후속 질문입니다.");
        }
        store.save(next);
        store.appendEvent(id, "followups", Map.of("count", next.followUpAnswers().size()));
        scoring.scoreAsync(id);
        return next;
    }

    private void markFirstValid(AttemptStateDto a) {
        if (a.firstValidAt() != null) return;
        Instant at = Instant.now();
        if (AttemptRegistryService.parse(a.id()) == null) {
            store.save(a.withFirstValid(at));
        } else if (!registry.markFirstValid(a.id(), at)) {
            return; // 그 사이 다른 요청이 이미 적었다
        }
        store.appendEvent(a.id(), "firstValid", Map.of());
    }

    /** AI 제안으로 새로 만들 수 있는 파일: src/ 의 과제 언어 소스, 루트의 .md, 응시자 확인용 입력(cases/my_*.in) */
    private static boolean newFileAllowed(String path, SourceLanguage language) {
        if (path.contains("..")) return false;
        if (path.startsWith("src/")) return language.isSource(path);
        if (path.startsWith("cases/my_")) return OutputCases.isInput(path) && path.indexOf('/', 6) < 0;
        return !path.contains("/") && path.endsWith(".md");
    }

    private SourceLanguage languageOf(String id) {
        return SourceLanguage.of(tasks.visibleFiles(store.load(id).taskId()).keySet());
    }

    /** 읽기 전용 파일(로그·자료 경로, 또는 과제에서 read_only 로 정한 파일)은 고칠 수 없다 */
    private void requireWritable(String id, String path) {
        boolean flagged = id.chars().allMatch(Character::isDigit) && materials.readOnlyForAttempt(Long.parseLong(id), path);
        if (AttemptStateRepository.readOnlyPath(path) || flagged) {
            throw new FileNotEditableException("읽기 전용 파일은 고칠 수 없습니다: " + path);
        }
    }

    /** 응시의 작업 파일 중 고칠 수 없는 것(logs/·자료/ 규칙과 과제가 정한 읽기 전용). 화면이 잠금으로 보여 준다 */
    public java.util.Set<String> readOnlyFiles(String id) {
        java.util.Set<String> flagged = id.chars().allMatch(Character::isDigit) ? materials.readOnlyPathsForAttempt(Long.parseLong(id)) : java.util.Set.of();
        return store.readFiles(id).keySet().stream().filter(p -> AttemptStateRepository.readOnlyPath(p) || flagged.contains(p))
                .collect(java.util.stream.Collectors.toCollection(java.util.TreeSet::new));
    }

    private AttemptStateDto requireStatus(String id, AttemptStateDto.Status status) {
        AttemptStateDto a = store.load(id);
        if (a.status() != status) {
            throw new AttemptStateException("지금 단계(" + a.status() + ")에서는 할 수 없는 요청입니다.");
        }
        return a;
    }

    /** 제목이 줄 맨 앞에서 시작하는 첫 위치. 본문 중간에 같은 글자가 먼저 나와도 건너뛴다. 없으면 -1 */
    private static int headingLine(String doc, String heading) {
        for (int at = doc.indexOf(heading); at >= 0; at = doc.indexOf(heading, at + 1)) {
            if (at == 0 || doc.charAt(at - 1) == '\n') return at;
        }
        return -1;
    }

    static boolean sectionsFilled(String doc, List<String> headings) {
        for (String h : headings) {
            int at = headingLine(doc, h);
            if (at < 0) return false;
            int lineEnd = doc.indexOf('\n', at);
            if (lineEnd < 0) return false;
            int next = doc.indexOf("\n#", lineEnd);
            String body = doc.substring(lineEnd, next < 0 ? doc.length() : next).trim();
            if (body.isEmpty()) return false;
        }
        return true;
    }
}
