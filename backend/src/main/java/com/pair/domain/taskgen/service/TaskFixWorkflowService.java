package com.pair.domain.taskgen.service;

import com.pair.domain.taskgen.dto.FixKindDto;
import com.pair.domain.taskgen.dto.GenCheckResultDto;
import com.pair.domain.taskgen.dto.TaskFixDocDto;
import com.pair.domain.taskgen.dto.TaskFixFindingDto;
import com.pair.domain.taskgen.dto.TaskFixOptionsDto;
import com.pair.domain.taskgen.dto.TaskFixResultDto;
import com.pair.domain.taskgen.dto.TaskFixResultDto.Change;
import com.pair.domain.taskgen.dto.TaskFixResultDto.FindingResult;
import com.pair.domain.taskgen.dto.TaskFixTaskDto;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/**
 * 저장된 과제를 고치는 워크플로(설계 AI_에이전트_도구 6절: 지적 → 코드로 고칠 것은 코드로, 나머지는 그 문서만 다시 쓰기 → 생성기 검사 다시 돌리기).
 * 건식 실행이다: 사본만 고치고 원본 과제와 DB 는 건드리지 않는다. 결과는 판정(고쳐서 공개 후보, 공개 안 함), 바뀐 곳, 검사 결과, 비용이다.
 * <ul>
 * <li>CODE: 날짜, 표 줄, 소제목, 긴 문단, 요구사항 번호, 근거 파일 표시. 생성기의 수선 함수(BizDocDateGuardService, DocShapeFixService)를 그대로 쓴다.
 * 코드로 안 풀리면 그 문서만 다시 쓰기로 넘긴다.</li>
 * <li>REWRITE: 그 문서(개발 과제는 같은 글을 쓰는 모든 언어판)만 모델이 지적대로 다시 쓴다. 숫자가 바뀌면 거절한다. 예산(횟수, 비용)을 넘으면 멈춘다.</li>
 * <li>NONE: 정답 키, 숨은 사례, 정답 코드, CSV 숫자, 함정 설계, 새 사실이 필요한 지적. 하나라도 있으면 바로 "공개 안 함"이다.</li>
 * </ul>
 */
@Service
@RequiredArgsConstructor
public class TaskFixWorkflowService {

    private static final Pattern LIST_NUMBER = Pattern.compile("(?m)^\\s*(?:#{1,6}\\s+)?\\d{1,2}\\.\\s");

    private final TaskFixCheckService checks;
    private final TaskFixRewriteService rewriter;

    /** 지적 목록을 세 방법으로 나눈 개수(CODE, REWRITE, NONE). 과제 사본이 없어도 센다 */
    public static Map<FixKindDto.Way, Integer> wayCounts(List<TaskFixFindingDto> findings) {
        Map<FixKindDto.Way, Integer> out = new LinkedHashMap<>();
        for (FixKindDto.Way w : FixKindDto.Way.values()) out.put(w, 0);
        for (var f : findings) out.merge(f.kind().way(), 1, Integer::sum);
        return out;
    }

    /** 작업 중인 사본과 쓴 예산 */
    private static final class Work {
        final TaskFixTaskDto original;
        final List<TaskFixDocDto> docs;
        Map<String, List<String>> sources;
        final Map<String, String> how = new LinkedHashMap<>();
        int rewrites;
        double cost;
        boolean stopped;

        Work(TaskFixTaskDto original) {
            this.original = original;
            this.docs = new ArrayList<>(original.docs());
            this.sources = original.questionSources();
        }

        TaskFixTaskDto task() {
            return original.withDocs(docs).withSources(sources);
        }

        void replace(TaskFixDocDto doc, List<String> pages, String reason) {
            for (int i = 0; i < docs.size(); i++) {
                if (docs.get(i).key().equals(doc.key())) {
                    docs.set(i, docs.get(i).withPages(pages));
                    how.merge(doc.key(), reason, (a, b) -> a.contains(b) ? a : a + ", " + b);
                    return;
                }
            }
        }

        List<TaskFixDocDto> current(List<TaskFixDocDto> targets) {
            return docs.stream().filter(d -> targets.stream().anyMatch(t -> t.key().equals(d.key()))).toList();
        }
    }

    public TaskFixResultDto run(TaskFixTaskDto task, List<TaskFixFindingDto> findings, TaskFixOptionsDto options) {
        TaskFixOptionsDto opt = options == null ? TaskFixOptionsDto.defaults() : options;
        List<GenCheckResultDto> before = checks.run(task, opt.paidChecks());
        int n = findings.size();
        String[] status = new String[n];
        String[] note = new String[n];
        List<String> reasons = new ArrayList<>();

        for (int i = 0; i < n; i++) {
            if (findings.get(i).kind().way() == FixKindDto.Way.NONE) {
                status[i] = TaskFixResultDto.REFUSED;
                note[i] = "코드나 다시 쓰기로 못 고칩니다(정답, 사례, CSV, 함정 설계, 새 사실)";
                reasons.add("못 고치는 지적: " + findings.get(i).kind() + (findings.get(i).file().isBlank() ? "" : " (" + findings.get(i).file() + ")"));
            }
        }
        if (!reasons.isEmpty()) {
            for (int i = 0; i < n; i++) if (status[i] == null) { status[i] = TaskFixResultDto.SKIPPED; note[i] = "못 고치는 지적이 있어 손대지 않음"; }
            return result(TaskFixResultDto.HIDE, reasons, new Work(task), findings, status, note, before, before, false);
        }

        Work w = new Work(task);
        Map<String, List<Integer>> queue = new LinkedHashMap<>();
        for (int i = 0; i < n; i++) {
            TaskFixFindingDto f = findings.get(i);
            if (f.kind().way() == FixKindDto.Way.REWRITE) {
                queue.computeIfAbsent(f.file(), k -> new ArrayList<>()).add(i);
            } else if (!applyCode(w, f, i, status, note)) {
                queue.computeIfAbsent(f.file(), k -> new ArrayList<>()).add(i);
            }
        }
        for (var e : queue.entrySet()) rewriteFile(w, e.getKey(), e.getValue(), findings, status, note, opt);

        List<GenCheckResultDto> after = checks.run(w.task(), opt.paidChecks());
        boolean allFixed = true;
        for (int i = 0; i < n; i++) {
            if (!TaskFixResultDto.FIXED.equals(status[i]) && !TaskFixResultDto.ALREADY_OK.equals(status[i])) {
                allFixed = false;
                reasons.add("고치지 못함: " + findings.get(i).kind() + (findings.get(i).file().isBlank() ? "" : " (" + findings.get(i).file() + ")") + " - " + note[i]);
            }
        }
        if (w.stopped) reasons.add("예산을 넘겨 멈춤(다시 쓰기 " + w.rewrites + "번, " + String.format("%.4f", w.cost) + "달러)");
        for (var c : after) if (c.needsRegeneration()) { allFixed = false; reasons.add("고친 뒤에도 검사 실패: " + c.name() + " - " + c.detail()); }
        String verdict = allFixed && !w.stopped ? TaskFixResultDto.PUBLISH : TaskFixResultDto.HIDE;
        if (verdict.equals(TaskFixResultDto.PUBLISH)) reasons.add("모든 지적이 풀렸고 자동 검사에 실패가 없음");
        return result(verdict, reasons, w, findings, status, note, before, after, w.stopped);
    }

    // ---- 코드로 고침 ----

    /** 코드로 고쳤으면(고칠 것이 없던 것 포함) true, 풀리지 않아 다시 쓰기로 넘겨야 하면 false */
    private boolean applyCode(Work w, TaskFixFindingDto f, int i, String[] status, String[] note) {
        FixKindDto kind = f.kind();
        if (kind == FixKindDto.SOURCES) {
            applySources(w, f, i, status, note);
            return true;
        }
        List<TaskFixDocDto> targets = targets(w, kind, f.file());
        if (targets.isEmpty()) {
            status[i] = TaskFixResultDto.UNFIXED;
            note[i] = "고칠 글을 찾지 못함: " + f.file();
            return true;
        }
        boolean changed = false;
        for (var d : targets) {
            List<String> fixed = codeFix(kind, d, w.original.protectedTexts());
            if (!fixed.equals(d.pages())) {
                w.replace(d, fixed, kind.name());
                changed = true;
            }
        }
        List<String> left = TaskFixCheckService.remaining(kind, w.task(), w.current(targets));
        if (left.isEmpty()) {
            status[i] = changed ? TaskFixResultDto.FIXED : TaskFixResultDto.ALREADY_OK;
            note[i] = changed ? "코드로 고침" : "검사에 걸리는 것이 없음";
            return true;
        }
        note[i] = "코드로 안 풀려 다시 쓰기로 넘김: " + String.join(" / ", left);
        return false;
    }

    private static List<String> codeFix(FixKindDto kind, TaskFixDocDto d, List<String> facts) {
        return switch (kind) {
            case DATE -> d.kind() == null || d.pages().isEmpty() ? d.pages() : BizDocDateGuardService.alignedPages(d.kind(), d.pages());
            case TABLE_ROWS, LONG_PARAGRAPH -> d.pseudo() ? d.pages() : DocShapeFixService.fixed(d.kind(), d.pages(), facts);
            case HEADING -> DocShapeFixService.tidyBlanks(PdfMarkdownService.mergedHeadings(d.pages()));
            case REQUIREMENT_FORMAT -> TaskFixCheckService.fixedRequirements(d.pages());
            default -> d.pages();
        };
    }

    private void applySources(Work w, TaskFixFindingDto f, int i, String[] status, String[] note) {
        Map<String, List<String>> next = new LinkedHashMap<>(w.sources);
        String question = f.args().get("question");
        String files = f.args().get("files");
        if (question != null && files != null) {
            next.put(question, java.util.Arrays.stream(files.split(",")).map(String::strip).filter(s -> !s.isEmpty()).toList());
        } else if (!w.original.filePaths().isEmpty()) {
            next.replaceAll((q, list) -> list.stream().filter(w.original.filePaths()::contains).toList());
        }
        boolean changed = !next.equals(w.sources);
        w.sources = next;
        List<String> left = TaskFixCheckService.sourceProblems(w.task());
        if (question != null) left = left.stream().filter(p -> p.startsWith("문항 " + question + "의")).toList();
        if (left.isEmpty()) {
            status[i] = changed ? TaskFixResultDto.FIXED : TaskFixResultDto.ALREADY_OK;
            note[i] = changed ? "근거 파일 표시를 고침" : "근거 표시에 걸리는 것이 없음";
        } else {
            status[i] = TaskFixResultDto.UNFIXED;
            note[i] = String.join(" / ", left);
        }
    }

    // ---- 다시 쓰기 ----

    private void rewriteFile(Work w, String file, List<Integer> idxs, List<TaskFixFindingDto> findings, String[] status, String[] note, TaskFixOptionsDto opt) {
        List<TaskFixDocDto> targets = file.isBlank() ? List.of() : w.docs.stream().filter(d -> matches(d, file)).toList();
        if (targets.isEmpty()) {
            for (int i : idxs) { status[i] = TaskFixResultDto.UNFIXED; note[i] = "다시 쓸 글을 찾지 못함: " + file; }
            return;
        }
        StringBuilder instruction = new StringBuilder();
        int k = 1;
        for (int i : idxs) {
            TaskFixFindingDto f = findings.get(i);
            instruction.append(k++).append(". ").append(f.description().isBlank() ? f.kind().name() : f.description());
            if (note[i] != null) instruction.append(" (").append(note[i]).append(')');
            instruction.append('\n');
        }
        Map<List<String>, List<TaskFixDocDto>> groups = new LinkedHashMap<>();
        for (var d : targets) groups.computeIfAbsent(d.pages(), p -> new ArrayList<>()).add(d);
        String problem = null;
        for (var g : groups.entrySet()) {
            if (w.rewrites >= opt.maxRewrites() || w.cost >= opt.maxCostUsd()) {
                w.stopped = true;
                problem = "예산 초과로 다시 쓰지 못함";
                break;
            }
            TaskFixGuardService.Split split = TaskFixGuardService.split(g.getKey());
            TaskFixRewriteService.Rewritten r = rewriter.rewrite(instruction.toString().strip(), String.join("\n" + TaskFixRewriteService.PAGE_MARK + "\n", split.body()));
            w.rewrites++;
            w.cost += r.costUsd();
            List<String> body = r.text() == null ? List.of() : splitPages(r.text());
            if (body.isEmpty()) {
                problem = "다시 쓴 글이 비어 있어 거절";
                continue;
            }
            List<String> pages = TaskFixGuardService.attach(split.head(), body);
            if (!numbersOf(g.getKey()).equals(numbersOf(pages))) {
                problem = "다시 쓴 글의 숫자가 바뀌어 거절";
                continue;
            }
            if (!BizNumbersService.dates(String.join("\n", g.getKey())).equals(BizNumbersService.dates(String.join("\n", pages)))) {
                problem = "다시 쓴 글의 날짜가 바뀌어 거절";
                continue;
            }
            if (pages.equals(g.getKey())) {
                problem = "다시 쓴 글이 원문과 같아 바뀐 곳이 없음";
                continue;
            }
            String guard = TaskFixGuardService.problem(g.getKey(), pages);
            if (guard != null) {
                problem = guard;
                continue;
            }
            boolean dateFix = idxs.stream().anyMatch(i -> findings.get(i).kind() == FixKindDto.DATE);
            for (var d : g.getValue()) w.replace(d, finished(w, d, pages, dateFix), "REWRITE");
        }
        for (int i : idxs) {
            FixKindDto kind = findings.get(i).kind();
            List<String> left = kind.way() == FixKindDto.Way.CODE ? TaskFixCheckService.remaining(kind, w.task(), w.current(targets)) : List.of();
            if (problem != null) {
                status[i] = TaskFixResultDto.UNFIXED;
                note[i] = problem;
            } else if (!left.isEmpty()) {
                status[i] = TaskFixResultDto.UNFIXED;
                note[i] = "다시 써도 남음: " + String.join(" / ", left);
            } else {
                status[i] = TaskFixResultDto.FIXED;
                note[i] = "그 글만 다시 씀";
            }
        }
    }

    /** 다시 쓴 뒤 코드 수선을 한 번 더 건다. 날짜 맞추기는 날짜 지적이 있을 때만 한다(작성일과 기한은 지적 없이 바꾸지 않는다) */
    private static List<String> finished(Work w, TaskFixDocDto d, List<String> pages, boolean dateFix) {
        if (d.pseudo()) return d.requirements() ? TaskFixCheckService.fixedRequirements(pages) : pages;
        List<String> p = d.kind() == null || !dateFix ? pages : BizDocDateGuardService.alignedPages(d.kind(), pages);
        return DocShapeFixService.fixed(d.kind(), p, w.original.protectedTexts());
    }

    static List<String> splitPages(String text) {
        List<String> out = new ArrayList<>();
        for (String p : text.strip().split("\\s*" + Pattern.quote(TaskFixRewriteService.PAGE_MARK) + "\\s*")) if (!p.isBlank()) out.add(p.strip());
        return out;
    }

    static java.util.Set<String> numbersOf(List<String> pages) {
        return BizNumbersService.numbers(LIST_NUMBER.matcher(String.join("\n", pages)).replaceAll(""));
    }

    // ---- 대상 고르기 ----

    private static String stem(String path) {
        String name = path.substring(path.lastIndexOf('/') + 1);
        int dot = name.lastIndexOf('.');
        return dot > 0 && name.length() - dot <= 5 ? name.substring(0, dot) : name;
    }

    static boolean matches(TaskFixDocDto d, String file) {
        return d.path().equals(file) || stem(d.path()).equals(stem(file));
    }

    private static List<TaskFixDocDto> targets(Work w, FixKindDto kind, String file) {
        boolean requirements = kind == FixKindDto.REQUIREMENT_FORMAT;
        return w.docs.stream().filter(d -> requirements ? d.requirements() : !d.pseudo() || !file.isBlank())
                .filter(d -> file.isBlank() || matches(d, file)).toList();
    }

    // ---- 결과 ----

    private static TaskFixResultDto result(String verdict, List<String> reasons, Work w, List<TaskFixFindingDto> findings, String[] status, String[] note,
            List<GenCheckResultDto> before, List<GenCheckResultDto> after, boolean stopped) {
        List<FindingResult> fr = new ArrayList<>();
        for (int i = 0; i < findings.size(); i++) {
            fr.add(new FindingResult(findings.get(i).kind(), findings.get(i).file(), findings.get(i).kind().way(), status[i], note[i]));
        }
        Map<String, TaskFixDocDto> original = new HashMap<>();
        for (var d : w.original.docs()) original.put(d.key(), d);
        List<Change> changes = new ArrayList<>();
        for (var d : w.docs) {
            TaskFixDocDto was = original.get(d.key());
            if (was == null || was.pages().equals(d.pages())) continue;
            String b = String.join("\n\n", was.pages()), a = String.join("\n\n", d.pages());
            changes.add(new Change(d.path(), d.language(), w.how.get(d.key()), b, a, diff(b, a)));
        }
        return new TaskFixResultDto(verdict, reasons, changes, fr, before, after, w.rewrites, w.cost, stopped);
    }

    /** 없어진 줄은 "- ", 생긴 줄은 "+ " (빈 줄과 같은 줄은 뺌) */
    static List<String> diff(String before, String after) {
        Map<String, Integer> left = new HashMap<>(), right = new HashMap<>();
        after.lines().forEach(l -> left.merge(l, 1, Integer::sum));
        before.lines().forEach(l -> right.merge(l, 1, Integer::sum));
        List<String> out = new ArrayList<>();
        for (String l : before.lines().toList()) {
            if (l.isBlank()) continue;
            if (left.getOrDefault(l, 0) > 0) left.merge(l, -1, Integer::sum);
            else out.add("- " + l);
        }
        for (String l : after.lines().toList()) {
            if (l.isBlank()) continue;
            if (right.getOrDefault(l, 0) > 0) right.merge(l, -1, Integer::sum);
            else out.add("+ " + l);
        }
        return out;
    }
}
