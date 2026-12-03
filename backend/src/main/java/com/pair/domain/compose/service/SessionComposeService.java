package com.pair.domain.compose.service;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.pair.domain.compose.dto.ComposeNextRequest;
import com.pair.domain.compose.dto.ComposeNextResponse;
import com.pair.domain.compose.dto.ComposeOptionsResponse;
import com.pair.domain.compose.dto.ComposeSlotDto;
import com.pair.domain.compose.dto.ComposeSuggestRequest;
import com.pair.domain.compose.dto.ComposeSuggestResponse;
import com.pair.domain.compose.dto.ComposeTaskDto;
import com.pair.domain.exam.entity.ExamSession;
import com.pair.domain.task.entity.Task;
import com.pair.domain.task.service.TaskConsoleService;
import com.pair.domain.task.service.TaskConsoleService.TaskSummary;
import com.pair.domain.task.service.TaskExposureService;

/**
 * 회차 "빠른 구성": 직무·총 시간·중점으로 칸을 만들고 칸마다 과제를 고른다.
 * 후보는 회차에 넣을 수 있는 과제(공개 OPEN + 실전 LIVE, 언어판은 기준 과제 하나)만이다.
 * 칸 안의 순서: 노출 HIGH(교체 필요)가 아닌 것이 먼저(HIGH 는 다른 후보가 없을 때만 첫 후보가 된다), 중점 역량과 겹침이 많은 순, 다른 회사에 쓰인 수가 적은 순, 내 회사가 안 쓴 순, 같으면 섞은 순서
 */
@Service
@RequiredArgsConstructor
public class SessionComposeService {

    public enum Job {
        DEV("개발"), BIZ("비개발"), MIX("혼합");

        private final String label;

        Job(String label) {
            this.label = label;
        }
    }

    public static final List<Integer> TOTALS = List.of(40, 60, 80, 120);

    private static final Map<Job, Map<Integer, List<ComposeSlotDto>>> SLOTS = Map.of(
            Job.DEV, Map.of(
                    40, slots(code(40)),
                    60, slots(code(60)),
                    80, slots(code(60), code(20)),
                    120, slots(code(60), code(40), code(20))),
            Job.BIZ, Map.of(
                    40, slots(doc(40)),
                    60, slots(doc(60)),
                    80, slots(doc(60), quiz(20)),
                    120, slots(doc(60), doc(40), quiz(20))),
            Job.MIX, Map.of(
                    40, slots(code(20), quiz(20)),
                    60, slots(code(40), quiz(20)),
                    80, slots(code(40), doc(40)),
                    120, slots(code(60), doc(60))));

    private final TaskConsoleService console;

    private static ComposeSlotDto code(int minutes) {
        return new ComposeSlotDto(Task.Format.CODE, minutes);
    }

    private static ComposeSlotDto doc(int minutes) {
        return new ComposeSlotDto(Task.Format.DOC, minutes);
    }

    private static ComposeSlotDto quiz(int minutes) {
        return new ComposeSlotDto(Task.Format.QUIZ, minutes);
    }

    private static List<ComposeSlotDto> slots(ComposeSlotDto... slots) {
        return List.of(slots);
    }

    public ComposeOptionsResponse options() {
        List<ComposeOptionsResponse.Job> jobs = new ArrayList<>();
        Map<String, Map<String, List<ComposeSlotDto>>> table = new LinkedHashMap<>();
        for (Job j : Job.values()) {
            jobs.add(new ComposeOptionsResponse.Job(j.name(), j.label));
            Map<String, List<ComposeSlotDto>> byTotal = new LinkedHashMap<>();
            for (int total : TOTALS) byTotal.put(String.valueOf(total), SLOTS.get(j).get(total));
            table.put(j.name(), byTotal);
        }
        List<ComposeOptionsResponse.Focus> focuses = java.util.Arrays.stream(ExamSession.Focus.values())
                .map(f -> new ComposeOptionsResponse.Focus(f.name(), f.label(), f.description(), f.competencies())).toList();
        return new ComposeOptionsResponse(jobs, TOTALS, focuses, table);
    }

    /** companyId: 로그인한 회사(관리자는 null) */
    @Transactional(readOnly = true)
    public ComposeSuggestResponse suggest(ComposeSuggestRequest req, Long companyId) {
        List<ComposeSlotDto> slots = slotsOf(req.job(), req.totalMinutes());
        ExamSession.Focus focus = focusOf(req.focus());
        List<TaskSummary> pool = pool(companyId);
        Set<String> picked = new HashSet<>();
        List<ComposeSuggestResponse.Slot> out = new ArrayList<>();
        for (int i = 0; i < slots.size(); i++) {
            ComposeSlotDto slot = slots.get(i);
            List<TaskSummary> candidates = ordered(pool, slot, focus, picked, req.seed(), i);
            ComposeTaskDto task = candidates.isEmpty() ? null : toDto(candidates.getFirst());
            if (task != null) picked.add(task.code());
            out.add(new ComposeSuggestResponse.Slot(i, slot.format(), slot.minutes(), task, candidates.size()));
        }
        return new ComposeSuggestResponse(out);
    }

    @Transactional(readOnly = true)
    public ComposeNextResponse next(ComposeNextRequest req, Long companyId) {
        List<ComposeSlotDto> slots = slotsOf(req.job(), req.totalMinutes());
        ExamSession.Focus focus = focusOf(req.focus());
        if (req.index() < 0 || req.index() >= slots.size()) throw new IllegalArgumentException("없는 칸 번호입니다: " + req.index());
        Set<String> exclude = req.excludeTaskIds() == null ? Set.of() : new HashSet<>(req.excludeTaskIds());
        List<TaskSummary> candidates = ordered(pool(companyId), slots.get(req.index()), focus, exclude, req.seed(), req.index());
        return new ComposeNextResponse(candidates.isEmpty() ? null : toDto(candidates.getFirst()), candidates.size());
    }

    private static List<ComposeSlotDto> slotsOf(String job, Integer totalMinutes) {
        Job j;
        try {
            j = Job.valueOf(job.trim());
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("직무는 DEV, BIZ, MIX 중 하나여야 합니다.");
        }
        List<ComposeSlotDto> slots = SLOTS.get(j).get(totalMinutes);
        if (slots == null) throw new IllegalArgumentException("총 시간은 40, 60, 80, 120 중 하나여야 합니다.");
        return slots;
    }

    private static ExamSession.Focus focusOf(String focus) {
        try {
            return ExamSession.Focus.valueOf(focus.trim());
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("중점은 BALANCE, VERIFY, DECOMPOSE, JUDGE, DELIVER 중 하나여야 합니다.");
        }
    }

    /** 회차에 넣을 수 있는 과제: 기존 과제 목록(기준 과제만, 언어판 합침)에서 공개·실전만 */
    private List<TaskSummary> pool(Long companyId) {
        return console.list(companyId).stream()
                .filter(t -> t.status() == Task.Status.OPEN && t.usage() == Task.Usage.LIVE).toList();
    }

    /** 칸에 맞는 후보를 순서대로. 같은 seed 면 칸마다 같은 섞임이라 suggest 와 next 의 순서가 이어진다 */
    private static List<TaskSummary> ordered(List<TaskSummary> pool, ComposeSlotDto slot, ExamSession.Focus focus, Set<String> exclude,
            Long seed, int index) {
        List<TaskSummary> fit = new ArrayList<>(pool.stream()
                .filter(t -> t.format() == slot.format() && t.minutes() == slot.minutes() && !exclude.contains(t.id())).toList());
        Random random = seed == null ? new Random() : new Random(seed * 31 + index);
        Collections.shuffle(fit, random);  // 정렬이 안정이라 아래 기준이 같으면 섞인 순서가 남는다
        fit.sort(Comparator.<TaskSummary>comparingInt(t -> t.exposure() == TaskExposureService.Level.HIGH ? 1 : 0)  // 교체 필요 과제는 맨 뒤
                .thenComparingInt(t -> -overlap(t, focus))
                .thenComparingInt(TaskSummary::otherCompanyUses)
                .thenComparing(TaskSummary::usedByMyCompany));
        return fit;
    }

    private static int overlap(TaskSummary t, ExamSession.Focus focus) {
        return (int) t.competencies().stream().filter(focus.competencies()::contains).count();
    }

    private static ComposeTaskDto toDto(TaskSummary t) {
        return new ComposeTaskDto(t.id(), t.id(), t.title(), t.summary(), t.track(), t.format(), t.minutes(), t.competencies(),
                t.otherCompanyUses(), t.usedByMyCompany(), t.exposure(), t.exposureCompanies());
    }
}
