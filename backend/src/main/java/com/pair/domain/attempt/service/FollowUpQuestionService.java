package com.pair.domain.attempt.service;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Pattern;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pair.domain.attempt.dto.AttemptStateDto;
import com.pair.domain.attempt.dto.ChatTurnStateDto;
import com.pair.domain.attempt.dto.FollowUpMetaDto;
import com.pair.domain.attempt.repository.AttemptRepository;
import com.pair.domain.attempt.repository.AttemptStateRepository;
import com.pair.domain.scoring.service.ScoringService;
import com.pair.domain.task.dto.TaskDefDto;
import com.pair.domain.task.repository.TaskDefRepository;
import com.pair.infra.ai.ModelClient;

import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;

/**
 * 제출 직후 그 응시의 대화에서 후속 질문 2개(결정, 확인)를 뽑는다. 세 번째(한계)는 과제 고정 질문 그대로다.
 *
 * <p>흐름: 제출 때 startAsync 가 백그라운드에서 모델을 부르고(제출 API 는 기다리지 않는다), 검사를 통과한 질문만 응시 행에 저장한다.
 * 화면이 응시 상태를 읽을 때 ensureQuestions 가 저장을 최대 timeoutMs(기본 8초) 기다리고, 그래도 없으면 고정 질문으로 채운다.
 * 만드는 쪽과 대체하는 쪽은 응시 행을 잠그고 "아직 비었을 때만" 채우므로 먼저 온 하나만 저장되고, 늦게 끝난 생성은 버려진다.
 * 숨은 정답, 체크리스트, 숨은 사례 내용은 모델 입력에 넣지 않는다.
 */
@Slf4j
@Service
public class FollowUpQuestionService {

    /** 응시자 요청이 이 수 이하(사실상 빈 답안)면 모델을 부르지 않고 고정 질문을 쓴다 */
    static final int MAX_EMPTY_REQUESTS = 2;
    private static final int MAX_QUESTION_CHARS = 300;
    private static final int MAX_QUOTE_CHARS = 300;
    private static final int MAX_TURN_CHARS = 4000;
    private static final int MAX_CALLS = 2;
    private static final long TOOL_TIMEOUT_MS = 120_000;
    private static final long WAIT_GRACE_MS = 1500;
    private static final long POLL_MS = 1000;
    private static final Pattern TOKEN_SPLIT = Pattern.compile("[^\\p{L}\\p{N}_]+");
    /** 인용 비교에서 무시하는 글자: 글자와 숫자가 아닌 것(따옴표, 마크다운 기호, 공백) */
    private static final Pattern NOT_LETTERS = Pattern.compile("[^\\p{L}\\p{N}]+");

    /** 모델 출력 */
    public record Draft(List<Item> questions) {}

    public record Item(String kind, Integer turn, String quote, String question) {}

    /** 만든 결과: 질문 목록과 같은 순서의 부가 정보, 생성 비용 */
    public record Built(List<String> questions, List<FollowUpMetaDto> meta, String model, Integer inputTokens, Integer outputTokens) {}

    private final AttemptStateRepository store;
    private final TaskDefRepository tasks;
    private final AttemptRepository records;
    private final ModelClient models;
    private final TransactionTemplate transactions;
    private final ObjectMapper json;
    private final String model;
    private final String effort;
    private final long timeoutMs;
    private final ThreadPoolExecutor pool = new ThreadPoolExecutor(2, 4, 30, TimeUnit.SECONDS, new ArrayBlockingQueue<>(100), r -> {
        Thread t = new Thread(r, "followup-gen");
        t.setDaemon(true);
        return t;
    });
    /** 질문을 기다리는 요청(응시 id 별). 저장되면 깨운다 */
    private final ConcurrentMap<String, CompletableFuture<Void>> waiters = new ConcurrentHashMap<>();
    private final String devSystem =resource("followup/dev-system.md");
    private final String bizSystem = resource("followup/biz-system.md");

    public FollowUpQuestionService(AttemptStateRepository store, TaskDefRepository tasks, AttemptRepository records, ModelClient models,
            TransactionTemplate transactions, ObjectMapper json,
            @Value("${pair.followup.model:${pair.judge.claude.model}}") String model,
            @Value("${pair.followup.effort:low}") String effort,
            @Value("${pair.followup.timeout-ms:8000}") long timeoutMs) {
        this.store = store;
        this.tasks = tasks;
        this.records = records;
        this.models = models;
        this.transactions = transactions;
        this.json = json;
        this.model = model;
        this.effort = effort == null || effort.isBlank() ? null : effort;
        this.timeoutMs = timeoutMs;
    }

    @PreDestroy
    void shutdown() {
        pool.shutdownNow();
    }

    /**
     * 제출 직후 부른다. 기다리지 않고 바로 돌아온다. 못 만들면 상태를 읽을 때 고정 질문으로 채운다.
     * 호출한 쪽이 트랜잭션 안이면 커밋 뒤에 시작한다(커밋 전에 생성 스레드가 읽으면 아직 풀이 중으로 보고 아무것도 만들지 않는다).
     */
    public void startAsync(String attemptId) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    enqueue(attemptId);
                }
            });
        } else {
            enqueue(attemptId);
        }
    }

    private void enqueue(String attemptId) {
        long start = System.nanoTime();
        try {
            pool.execute(() -> generate(attemptId, start));
        } catch (RejectedExecutionException e) {
            log.warn("후속 질문 생성 대기열이 가득 참(고정 질문으로 대체): {}", attemptId);
        }
    }

    /**
     * 후속 질문 단계인데 질문이 아직 없으면 생성 결과를 최대 timeoutMs 까지 기다리고, 그래도 없으면 고정 질문으로 채운다.
     * 이미 질문이 있거나 다른 단계면 그대로 돌려준다.
     */
    public AttemptStateDto ensureQuestions(AttemptStateDto a) {
        if (a.status() != AttemptStateDto.Status.FOLLOWUP || !isEmpty(a.followUpQuestions())) return a;
        Long id = AttemptRegistryService.parse(a.id());
        if (id == null) return a;
        long deadline = a.submittedAt() == null ? 0 : a.submittedAt().toEpochMilli() + timeoutMs + WAIT_GRACE_MS;
        AttemptStateDto now = a;
        // 이 서버에서 만든 질문은 저장되는 순간 깨운다(200ms 마다 DB 를 읽지 않는다). 다른 서버에서 만든 것은 POLL_MS 마다 확인한다
        CompletableFuture<Void> saved = waiters.computeIfAbsent(a.id(), k -> new CompletableFuture<>());
        try {
            while (isEmpty(now.followUpQuestions()) && System.currentTimeMillis() < deadline) {
                try {
                    saved.get(Math.min(POLL_MS, Math.max(1, deadline - System.currentTimeMillis())), TimeUnit.MILLISECONDS);
                } catch (TimeoutException e) {
                    // 시간이 지났으니 DB 를 다시 읽는다
                } catch (ExecutionException e) {
                    break;
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
                now = store.load(a.id());
                if (now.status() != AttemptStateDto.Status.FOLLOWUP) return now;
            }
        } finally {
            waiters.remove(a.id(), saved);
        }
        if (isEmpty(now.followUpQuestions())) {
            fill(id, fixedOnly(tasks.get(a.taskId())));
            now = store.load(a.id());
        }
        return now;
    }

    /** 응시를 만들 때 쓰는 고정 질문(과제 생성 때 정한 질문, 종류는 순서대로 확인, 결정, 한계) */
    public static Built fixedOnly(TaskDefDto task) {
        List<String> fixed = task.followUps() == null ? List.of() : task.followUps();
        List<FollowUpMetaDto> meta = new ArrayList<>();
        for (int i = 0; i < fixed.size(); i++) meta.add(FollowUpMetaDto.fixed(i == 0 ? FollowUpMetaDto.CHECK : i == 1 ? FollowUpMetaDto.DECISION : FollowUpMetaDto.LIMIT));
        return new Built(List.copyOf(fixed), List.copyOf(meta), null, null, null);
    }

    private void generate(String attemptId, long startNanos) {
        Long id = AttemptRegistryService.parse(attemptId);
        if (id == null) return;
        try {
            AttemptStateDto a = store.load(attemptId);
            if (a.status() != AttemptStateDto.Status.FOLLOWUP || !isEmpty(a.followUpQuestions())) return;
            fill(id, build(a, tasks.get(a.taskId()), startNanos));
        } catch (RuntimeException e) {
            log.warn("후속 질문 생성 실패(고정 질문으로 대체): {} {}", attemptId, e.toString());
            try {
                fill(id, fixedOnly(tasks.get(store.load(attemptId).taskId())));
            } catch (RuntimeException e2) {
                log.warn("고정 질문 저장도 실패(상태를 읽을 때 다시 시도): {} {}", attemptId, e2.toString());
            }
        }
    }

    /** 모델로 결정, 확인 질문을 뽑아 검사하고 고정 질문과 합친다. 검사를 못 넘은 종류는 고정 질문으로 대체한다 */
    Built build(AttemptStateDto a, TaskDefDto task, long startNanos) {
        return build(store, a, task, startNanos, timeoutMs);
    }

    /** 채점 툴용: 파일 샘플 응시처럼 다른 저장소의 응시에서 질문을 만든다(시간 제한은 넉넉히). 저장은 호출한 쪽이 한다 */
    public Built buildFrom(AttemptStateRepository src, String attemptId) {
        AttemptStateDto a = src.load(attemptId);
        return build(src, a, tasks.get(a.taskId()), System.nanoTime(), TOOL_TIMEOUT_MS);
    }

    private Built build(AttemptStateRepository src, AttemptStateDto a, TaskDefDto task, long startNanos, long limitMs) {
        List<String> fixed = task.followUps() == null ? List.of() : task.followUps();
        List<ChatTurnStateDto> turns = src.turns(a.id());
        long requests = turns.stream().filter(t -> "user".equals(t.role())).count();
        if (fixed.size() < 3 || requests <= MAX_EMPTY_REQUESTS) return fixedOnly(task);

        String user = userMessage(src, a, task, turns);
        Secrets secrets = secrets(task, turns);
        Item decision = null;
        Item check = null;
        long in = 0;
        long out = 0;
        boolean called = false;
        for (int call = 0; call < MAX_CALLS && (decision == null || check == null); call++) {
            if (elapsedMs(startNanos) >= limitMs) break;
            ModelClient.Result<Draft> r;
            try {
                r = models.json(model, task.isDev() ? devSystem : bizSystem, user, Draft.class, 1200, effort);
            } catch (RuntimeException e) {
                log.debug("후속 질문 모델 호출 실패 {}번째: {}", call + 1, e.toString());
                continue;
            }
            called = true;
            in += r.inputTokens();
            out += r.outputTokens();
            if (elapsedMs(startNanos) >= limitMs) break;
            if (r.value() == null || r.value().questions() == null) continue;
            for (Item item : r.value().questions()) {
                if (item == null) continue;
                if (decision == null && FollowUpMetaDto.DECISION.equals(item.kind()) && valid(item, turns, secrets)) decision = item;
                else if (check == null && FollowUpMetaDto.CHECK.equals(item.kind()) && valid(item, turns, secrets)) check = item;
            }
            if (decision != null && check != null && check.turn() != null && check.turn().equals(decision.turn())) check = null;
        }
        // 시간 안에 못 끝낸 호출의 결과는 쓰지 않는다(이미 고정 질문으로 대체됐을 수 있다)
        if (elapsedMs(startNanos) >= limitMs) {
            decision = null;
            check = null;
        }
        Integer inTokens = called ? (int) Math.min(in, Integer.MAX_VALUE) : null;
        Integer outTokens = called ? (int) Math.min(out, Integer.MAX_VALUE) : null;
        String usedModel = called ? model : null;
        if (decision == null && check == null) {
            Built f = fixedOnly(task);
            return new Built(f.questions(), f.meta(), usedModel, inTokens, outTokens);
        }
        List<String> questions = new ArrayList<>();
        List<FollowUpMetaDto> meta = new ArrayList<>();
        add(questions, meta, decision, fixed.get(1), FollowUpMetaDto.DECISION);
        add(questions, meta, check, fixed.get(0), FollowUpMetaDto.CHECK);
        questions.add(fixed.get(2));
        meta.add(FollowUpMetaDto.fixed(FollowUpMetaDto.LIMIT));
        for (int i = 3; i < fixed.size(); i++) {
            questions.add(fixed.get(i));
            meta.add(FollowUpMetaDto.fixed(FollowUpMetaDto.LIMIT));
        }
        return new Built(questions, meta, usedModel, inTokens, outTokens);
    }

    private static void add(List<String> questions, List<FollowUpMetaDto> meta, Item item, String fixedQuestion, String kind) {
        if (item == null) {
            questions.add(fixedQuestion);
            meta.add(FollowUpMetaDto.fixed(kind));
            return;
        }
        questions.add(item.question().strip());
        String quote = item.turn() == null || item.quote() == null || item.quote().isBlank() ? null : item.quote().strip();
        meta.add(new FollowUpMetaDto(kind, item.turn(), quote, true));
    }

    /** 가리킨 턴이 있는지, 인용이 그 턴 내용과 맞는지, 질문과 인용에 숨은 사례 이름이나 정답 값이 없는지 */
    boolean valid(Item item, List<ChatTurnStateDto> turns, Secrets secrets) {
        String reason = rejectReason(item, turns, secrets);
        if (reason != null) log.debug("후속 질문 거절({} 턴 {}): {}", item.kind(), item.turn(), reason);
        return reason == null;
    }

    /** 통과하면 null, 아니면 거절 이유 */
    private static String rejectReason(Item item, List<ChatTurnStateDto> turns, Secrets secrets) {
        if (item.question() == null || item.question().isBlank() || item.question().length() > MAX_QUESTION_CHARS) return "질문이 비었거나 너무 김";
        boolean decision = FollowUpMetaDto.DECISION.equals(item.kind());
        if (item.turn() == null) {
            if (decision) return "결정 질문에 턴이 없음";
            if (item.quote() != null && !item.quote().isBlank()) return "턴 없이 인용만 있음";
        } else {
            ChatTurnStateDto t = turns.stream().filter(x -> x.turn() == item.turn()).findFirst().orElse(null);
            if (t == null) return "없는 턴 번호";
            if (item.quote() == null || item.quote().isBlank() || item.quote().length() > MAX_QUOTE_CHARS) return "인용이 없거나 너무 김";
            String quote = normalize(item.quote());
            if (quote.isEmpty() || !normalize(t.text()).contains(quote)) return "인용이 그 턴 본문과 글자 그대로 같지 않음";
        }
        if (secrets.leaks(item.question()) || secrets.leaks(item.quote())) return "숨은 사례 이름이나 정답 값이 새어 나감";
        return null;
    }

    private static String normalize(String s) {
        if (s == null) return "";
        return NOT_LETTERS.matcher(s).replaceAll("");
    }

    private String userMessage(AttemptStateRepository src, AttemptStateDto a, TaskDefDto task, List<ChatTurnStateDto> turns) {
        List<ChatTurnStateDto> clipped = new ArrayList<>();
        for (ChatTurnStateDto t : turns) {
            String text = t.text() == null ? "" : t.text();
            if (text.length() > MAX_TURN_CHARS) text = text.substring(0, MAX_TURN_CHARS) + " (이하 생략)";
            clipped.add(new ChatTurnStateDto(t.turn(), t.role(), t.at(), text, t.provider(), t.model(), t.request(), t.inputTokens(), t.outputTokens(), t.latencyMs()));
        }
        StringBuilder sb = new StringBuilder("# 과제\n").append(task.title()).append('\n');
        if (task.description() != null) task.description().forEach(d -> sb.append(d).append('\n'));
        if (task.requirements() != null) task.requirements().forEach(r -> sb.append("- ").append(r).append('\n'));
        sb.append("\n# 대화 기록\n").append(ScoringService.transcript(clipped, a.startedAt()));
        sb.append("\n# 응시 이벤트 요약\n").append(ScoringService.eventSummary(src.events(a.id()), a.startedAt()));
        sb.append("\n# 최종 제출 파일 (경로, 수정 여부)\n");
        Map<String, String> original = tasks.visibleFiles(task.id());
        src.readFiles(a.id()).forEach((path, content) -> {
            if (path.startsWith("logs/") || path.startsWith("자료/")) return;
            sb.append("- ").append(path).append(content.equals(original.get(path)) ? " (원본 그대로)" : " (수정됨)").append('\n');
        });
        return sb.toString();
    }

    /** 응시 행을 잠그고, 후속 질문 단계이고 아직 질문이 비어 있을 때만 채운다. 채웠으면 true */
    boolean fill(Long id, Built b) {
        String questions = toJson(b.questions());
        String meta = toJson(b.meta());
        Boolean filled = transactions.execute(status -> records.findForFollowUps(id)
                .filter(r -> r.getStatus() == AttemptStateDto.Status.FOLLOWUP && r.hasNoFollowUpQuestions())
                .map(r -> {
                    r.fillFollowUps(questions, meta, b.model(), b.inputTokens(), b.outputTokens());
                    records.save(r);
                    return true;
                }).orElse(false));
        if (Boolean.TRUE.equals(filled)) {
            CompletableFuture<Void> waiting = waiters.get(String.valueOf(id));
            if (waiting != null) waiting.complete(null);
            return true;
        }
        return false;
    }

    private String toJson(Object v) {
        try {
            return json.writeValueAsString(v);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("JSON 으로 바꾸지 못했습니다", e);
        }
    }

    private static boolean isEmpty(List<String> l) {
        return l == null || l.isEmpty();
    }

    private static long elapsedMs(long startNanos) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
    }

    private static String resource(String path) {
        try {
            return new String(new ClassPathResource(path).getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * 숨은 파일에서 뽑은 새면 안 되는 말: 숨은 사례 이름(파일 이름)과 정답 값(입력 파일이 아닌 숨은 파일의 4글자 이상 낱말).
     * 공개 파일, 과제 설명, 이 응시의 대화에 이미 나오는 말은 뺀다(응시자가 이미 아는 말이라 새는 것이 아니다).
     */
    Secrets secrets(TaskDefDto task, List<ChatTurnStateDto> turns) {
        Map<String, String> hidden = tasks.hiddenFiles(task.id());
        StringBuilder open = new StringBuilder(task.title()).append('\n');
        for (List<String> part : java.util.Arrays.asList(task.description(), task.requirements(), task.notes(), task.followUps())) {
            if (part != null) part.forEach(s -> open.append(s).append('\n'));
        }
        tasks.visibleFiles(task.id()).forEach((p, c) -> open.append(p).append('\n').append(c).append('\n'));
        turns.forEach(t -> open.append(t.text()).append('\n'));
        String openText = open.toString().toLowerCase(Locale.ROOT);
        Set<String> openTokens = tokens(openText);
        Set<String> values = new HashSet<>();
        List<String> names = new ArrayList<>();
        hidden.forEach((path, content) -> {
            String file = path.substring(path.lastIndexOf('/') + 1);
            int dot = file.lastIndexOf('.');
            String base = (dot > 0 ? file.substring(0, dot) : file).toLowerCase(Locale.ROOT);
            if (base.length() >= 3 && !openText.contains(base) && !names.contains(base)) names.add(base);
            if (path.endsWith(".in") || content == null) return;
            for (String t : tokens(content.toLowerCase(Locale.ROOT))) {
                if (t.length() >= 4 && !openTokens.contains(t)) values.add(t);
            }
        });
        return new Secrets(values, names);
    }

    private static Set<String> tokens(String lower) {
        Set<String> out = new HashSet<>();
        for (String t : TOKEN_SPLIT.split(lower)) if (!t.isEmpty()) out.add(t);
        return out;
    }

    /** 새면 안 되는 말 모음 */
    record Secrets(Set<String> values, List<String> names) {
        boolean leaks(String text) {
            if (text == null || text.isBlank()) return false;
            String lower = text.toLowerCase(Locale.ROOT);
            for (String n : names) if (lower.contains(n)) return true;
            for (String t : tokens(lower)) if (values.contains(t)) return true;
            return false;
        }
    }
}
