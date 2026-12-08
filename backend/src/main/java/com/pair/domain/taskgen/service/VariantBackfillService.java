package com.pair.domain.taskgen.service;

import com.pair.domain.task.entity.Task;
import com.pair.global.error.BadRequestException;
import com.pair.domain.task.repository.TaskRepository;
import com.pair.domain.taskgen.dto.LanguageVariantDto;
import com.pair.domain.taskgen.dto.StageUsageDto;
import com.pair.domain.taskgen.repository.GeneratedTaskRepository;
import com.pair.global.error.ConflictException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/**
 * 이미 저장된 Java 개발 과제에 Python·C++ 언어판을 나중에 붙인다. 과제 하나씩 차례로 처리하고,
 * 두 언어가 모두 검사를 통과했을 때만 한 트랜잭션으로 저장한다(부분 저장 없음). 진행 상황은 메모리에만 둔다(서버를 다시 켜면 사라짐).
 */
@Service
@Slf4j
public class VariantBackfillService {

    public enum State { PENDING, RUNNING, SUCCEEDED, FAILED, SKIPPED }

    /** 과제 하나의 진행 상황. saved 는 저장한 언어판 code */
    public record Item(String code, State state, String reason, String step, List<String> saved) {}

    public record Progress(boolean running, List<Item> items) {}

    private final DevDraftRestoreService restore;
    private final LanguageVariantService variants;
    private final GeneratedTaskRepository writer;
    private final TaskRepository tasks;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "variant-backfill");
        t.setDaemon(true);
        return t;
    });

    private final Map<String, Item> items = new LinkedHashMap<>();
    private boolean running;

    public VariantBackfillService(DevDraftRestoreService restore, LanguageVariantService variants, GeneratedTaskRepository writer, TaskRepository tasks) {
        this.restore = restore;
        this.variants = variants;
        this.writer = writer;
        this.tasks = tasks;
    }

    /** 대기열에 넣고 바로 돌아온다. 이미 돌고 있으면 409, 이 서버가 Python·C++ 를 실행할 수 없으면 400 */
    public void start(List<String> codes, long adminId) {
        variants.requireStartable();
        List<String> list = codes == null ? List.of()
                : new ArrayList<>(new LinkedHashSet<>(codes.stream().filter(c -> c != null && !c.isBlank()).map(String::strip).toList()));
        if (list.isEmpty()) throw new BadRequestException("codes 에 과제 code 를 하나 이상 넣으세요.");
        synchronized (this) {
            if (running) throw new ConflictException("이미 언어판 붙이기가 진행 중입니다.");
            running = true;
            items.clear();
            list.forEach(c -> items.put(c, new Item(c, State.PENDING, null, null, List.of())));
        }
        worker.execute(() -> runAll(list, adminId));
    }

    public synchronized Progress progress() {
        return new Progress(running, List.copyOf(items.values()));
    }

    void runAll(List<String> codes, long adminId) {
        try {
            for (String code : codes) {
                try {
                    process(code, adminId);
                } catch (RuntimeException e) {
                    log.warn("언어판 붙이기 실패 {}: {}", code, e.toString());
                    set(code, State.FAILED, "오류: " + e.getMessage(), null, List.of());
                }
            }
        } finally {
            synchronized (this) {
                running = false;
            }
        }
    }

    private void process(String code, long adminId) {
        set(code, State.RUNNING, null, "확인 중", List.of());
        Task t = tasks.findByCode(code).orElse(null);
        if (t == null) {
            set(code, State.FAILED, "없는 과제입니다.", null, List.of());
            return;
        }
        String skip = skipReason(t);
        if (skip != null) {
            set(code, State.SKIPPED, skip, null, List.of());
            return;
        }
        DevDraftRestoreService.Restored r = restore.restore(t);
        LanguageVariantService.Outcome o = variants.generate(r.form(), r.draft(), step -> set(code, State.RUNNING, null, step.text(), List.of()));
        if (o.skipped() != null) {
            set(code, State.FAILED, o.skipped(), null, List.of());
            return;
        }
        if (o.variants().isEmpty() || !o.variants().stream().allMatch(LanguageVariantDto::passed)) {
            set(code, State.FAILED, failureReason(o.variants()), null, List.of());
            return;
        }
        set(code, State.RUNNING, null, "저장 중", List.of());
        List<String> saved = writer.saveVariantsFor(code, r.form(), o.variants(), adminId, reportExtra(o));
        set(code, State.SUCCEEDED, null, null, saved);
    }

    /** 건너뛸 이유. 붙일 수 있으면 null */
    private String skipReason(Task t) {
        if (!"DEV".equals(t.getTrack())) return "개발(DEV) 과제가 아닙니다.";
        if (t.getBaseTaskId() != null) return "이미 다른 과제의 언어판입니다.";
        if (t.getParentTaskId() != null) return "실전 복사본이라 원본 과제에 붙여야 합니다.";
        if (!tasks.findByBaseTaskId(t.getId()).isEmpty()) return "이미 언어판이 있습니다.";
        return null;
    }

    private static String failureReason(List<LanguageVariantDto> list) {
        return list.stream().filter(v -> !v.passed())
                .map(v -> v.language() + " " + v.attempts() + "번 시도 실패: " + String.join(" / ", v.problems()))
                .reduce((a, b) -> a + "; " + b).orElse("언어판이 만들어지지 않았습니다.");
    }

    /** 언어판 report.json 에 덧붙일 값: 나중에 붙인 것(backfill)과 번역에 쓴 토큰 */
    private static Map<String, Object> reportExtra(LanguageVariantService.Outcome o) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("backfill", true);
        m.put("inputTokens", o.usage().stream().mapToLong(StageUsageDto::inputTokens).sum());
        m.put("outputTokens", o.usage().stream().mapToLong(StageUsageDto::outputTokens).sum());
        return m;
    }

    private synchronized void set(String code, State state, String reason, String step, List<String> saved) {
        items.put(code, new Item(code, state, reason, step, saved));
    }
}
