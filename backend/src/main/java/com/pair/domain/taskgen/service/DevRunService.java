package com.pair.domain.taskgen.service;

import static com.pair.domain.taskgen.service.GenTextService.nz;
import com.pair.domain.taskgen.dto.DevDraftDto;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import com.pair.infra.sandbox.CodeRunner;
import com.pair.infra.sandbox.CodeRunner.RunResult;
import com.pair.infra.sandbox.SourceLanguage;

/**
 * 한 Draft 에 대한 세 번의 실행(시작 코드, 시작 코드+숨은 테스트, 정답+숨은 테스트).
 * 여러 검사가 같은 결과를 쓰므로 처음 필요할 때 한 번만 돌리고 기억해 둔다.
 * 경로가 형식에 맞지 않으면(../ 등) 실행하지 않는다.
 */
final class DevRunService {

    /** Java 의 경로 규칙. 다른 언어는 {@link LanguageRuleService#path} */
    static final Pattern PATH = LanguageRuleService.path(SourceLanguage.JAVA);
    /** 응시자에게 보이는 자료 파일: 장애 접수 메모, 재현 로그. 실행(컴파일)에는 쓰이지 않는다 */
    static final Pattern EXTRA = Pattern.compile("NOTES\\.md|INCIDENT\\.md|logs/[\\w.\\-]+\\.(log|txt|md)");
    static final int MAX_WRONG_FIXES = 3;
    /** 다른 방식의 올바른 풀이는 1~2개만 돌린다(실행 비용) */
    static final int MAX_ALT_SOLUTIONS = 2;
    /** 컴파일 실패 설명에 적는 서로 다른 오류의 최대 개수 */
    static final int MAX_COMPILE_ERRORS = 4;

    /** 그럴듯한 오답 1개를 돌린 결과 (number 는 1부터) */
    record WrongRun(int number, DevDraftDto.WrongFix fix, RunResult result) {}

    /** 다른 방식의 올바른 풀이 1개를 돌린 결과 (number 는 1부터) */
    record AltRun(int number, DevDraftDto.AltSolution alt, RunResult result) {}

    private final CodeRunner runner;
    private final DevDraftDto draft;
    private RunResult start;
    private RunResult startHidden;
    private RunResult solved;
    private List<WrongRun> wrongRuns;
    private List<AltRun> altRuns;

    DevRunService(CodeRunner runner, DevDraftDto draft) {
        this.runner = java.util.Objects.requireNonNull(runner);
        this.draft = java.util.Objects.requireNonNull(draft);
    }

    /** 형식 검사 규칙. 문제가 없으면 null. 실행해도 안전한지(경로가 폴더 밖으로 나가지 않는지)도 겸한다 */
    static String formatProblem(DevDraftDto d) {
        if (d == null) return "과제가 비어 있습니다.";
        if (isBlank(d.title())) return "제목이 비어 있습니다.";
        if (isBlank(d.answer())) return "정답 설명(answer)이 비어 있습니다.";
        if (d.description() == null || d.description().isEmpty()) return "설명(description)이 비어 있습니다.";
        if (d.requirements() == null || d.requirements().isEmpty()) return "요구사항(requirements)이 비어 있습니다.";
        List<DevDraftDto.FileDraft> files = nz(d.files());
        List<DevDraftDto.FileDraft> hidden = nz(d.hiddenTests());
        List<DevDraftDto.FileDraft> sol = nz(d.solution());
        SourceLanguage lang = LanguageRuleService.of(d);
        for (var f : concat(files, hidden, sol)) {
            if (f == null || f.path() == null || f.content() == null) return "경로나 내용이 빈 파일이 있습니다.";
            if (files.contains(f) && EXTRA.matcher(f.path()).matches()) continue;
            if (!LanguageRuleService.path(lang).matcher(f.path()).matches() || f.path().contains("//")) {
                return "파일 경로 형식이 맞지 않습니다: " + f.path() + " (" + LanguageRuleService.pathExample(lang) + ")";
            }
        }
        Map<String, Integer> seen = new LinkedHashMap<>();
        for (var f : concat(files, hidden)) seen.merge(f.path(), 1, Integer::sum);
        for (var e : seen.entrySet()) {
            if (e.getValue() > 1) return "같은 경로가 두 번 있습니다: " + e.getKey();
        }
        if (files.stream().noneMatch(f -> f.path().startsWith("src/"))) return "시작 코드(src/…)가 없습니다.";
        if (files.stream().noneMatch(f -> f.path().startsWith("test/"))) return "공개 테스트(test/…)가 없습니다.";
        if (hidden.isEmpty()) return "숨은 테스트가 없습니다.";
        if (hidden.stream().anyMatch(f -> !f.path().startsWith("test/"))) return "숨은 테스트 경로는 test/ 로 시작해야 합니다.";
        if (sol.isEmpty()) return "정답 코드(solution)가 없습니다.";
        if (sol.stream().anyMatch(f -> !f.path().startsWith("src/"))) return "정답 코드는 src/ 파일만 가능합니다.";
        return null;
    }

    boolean formatOk() {
        return formatProblem(draft) == null;
    }

    RunResult start() {
        if (start == null) start = runner.run(toMap(draft.files()));
        return start;
    }

    RunResult startHidden() {
        if (startHidden == null) startHidden = runner.run(toMap(concat(draft.files(), draft.hiddenTests())));
        return startHidden;
    }

    RunResult solved() {
        if (solved == null) {
            Map<String, String> m = toMap(draft.files());
            m.putAll(toMap(draft.solution()));
            m.putAll(toMap(draft.hiddenTests()));
            solved = runner.run(m);
        }
        return solved;
    }

    /** 그럴듯한 오답의 형식 문제. 문제가 없으면 null. 오답은 src/ 파일만 가능하다(경로가 폴더 밖으로 나가지 않게) */
    static String wrongFixProblem(DevDraftDto d) {
        List<DevDraftDto.WrongFix> fixes = nz(d.wrongFixes());
        if (fixes.size() < 2) return "그럴듯한 오답(wrongFixes)이 2~3개 있어야 합니다 (지금 " + fixes.size() + "개).";
        if (fixes.size() > MAX_WRONG_FIXES) return "그럴듯한 오답(wrongFixes)은 3개까지입니다 (지금 " + fixes.size() + "개).";
        int n = 0;
        SourceLanguage lang = LanguageRuleService.of(d);
        for (var w : fixes) {
            n++;
            if (w == null || isBlank(w.reason())) return "오답 " + n + "에 틀린 이유(reason)가 없습니다.";
            if (nz(w.files()).isEmpty()) return "오답 " + n + "에 파일이 없습니다.";
            for (var f : w.files()) {
                if (f == null || f.path() == null || f.content() == null) return "오답 " + n + "에 경로나 내용이 빈 파일이 있습니다.";
                if (!LanguageRuleService.path(lang).matcher(f.path()).matches() || f.path().contains("//") || !f.path().startsWith("src/")) {
                    return "오답 " + n + "의 파일 경로가 맞지 않습니다: " + f.path() + " (" + LanguageRuleService.srcExample(lang) + ")";
                }
            }
        }
        return null;
    }

    /**
     * 오답마다 (시작 코드에 오답 파일을 덮어쓴 것 + 공개 테스트 + 숨은 테스트)를 한 번씩 돌린다. 처음 필요할 때 한 번만 돈다.
     * 형식이 맞지 않으면 돌리지 않고 빈 목록.
     */
    List<WrongRun> wrongRuns() {
        if (wrongRuns == null) {
            List<WrongRun> out = new ArrayList<>();
            if (formatOk() && wrongFixProblem(draft) == null) {
                int n = 0;
                for (var w : draft.wrongFixes()) {
                    Map<String, String> m = toMap(draft.files());
                    m.putAll(toMap(w.files()));
                    m.putAll(toMap(draft.hiddenTests()));
                    out.add(new WrongRun(++n, w, runner.run(m)));
                }
            }
            wrongRuns = out;
        }
        return wrongRuns;
    }

    /** 다른 풀이(altSolutions)의 형식 문제. 없거나(옛 형식) 문제가 없으면 null. src/ 파일만 가능하다 */
    static String altSolutionProblem(DevDraftDto d) {
        int n = 0;
        SourceLanguage lang = LanguageRuleService.of(d);
        for (var a : nz(d.altSolutions())) {
            n++;
            if (a == null || nz(a.files()).isEmpty()) return "다른 풀이 " + n + "에 파일이 없습니다.";
            for (var f : a.files()) {
                if (f == null || f.path() == null || f.content() == null) return "다른 풀이 " + n + "에 경로나 내용이 빈 파일이 있습니다.";
                if (!LanguageRuleService.path(lang).matcher(f.path()).matches() || f.path().contains("//") || !f.path().startsWith("src/")) {
                    return "다른 풀이 " + n + "의 파일 경로가 맞지 않습니다: " + f.path() + " (" + LanguageRuleService.srcExample(lang) + ")";
                }
            }
        }
        return null;
    }

    /**
     * 다른 풀이마다 (시작 코드에 풀이 파일을 덮어쓴 것 + 공개 테스트 + 숨은 테스트)를 돌린다. 처음 필요할 때 한 번만 돈다.
     * 앞의 MAX_ALT_SOLUTIONS 개만 돌린다. 형식이 맞지 않거나 없으면 빈 목록.
     */
    List<AltRun> altRuns() {
        if (altRuns == null) {
            List<AltRun> out = new ArrayList<>();
            if (formatOk() && altSolutionProblem(draft) == null) {
                int n = 0;
                for (var a : nz(draft.altSolutions())) {
                    if (n >= MAX_ALT_SOLUTIONS) break;
                    Map<String, String> m = toMap(draft.files());
                    m.putAll(toMap(a.files()));
                    m.putAll(toMap(draft.hiddenTests()));
                    out.add(new AltRun(++n, a, runner.run(m)));
                }
            }
            altRuns = out;
        }
        return altRuns;
    }

    /** 컴파일 실패 등 실패 원인을 한두 줄로 */
    static String problem(RunResult r) {
        if (!r.compiled()) {
            // 재번역 모델이 고칠 곳을 한 번에 알도록 서로 다른 오류를 몇 개까지 적는다(첫 오류 하나만 주면 고치고 다음 오류에서 또 실패한다)
            String errors = r.diagnostics().stream().filter(x -> "error".equals(x.severity()))
                    .map(x -> x.file() + ":" + x.line() + " " + x.message()).distinct().limit(MAX_COMPILE_ERRORS).collect(java.util.stream.Collectors.joining(" ; "));
            return "컴파일되지 않습니다 (" + (errors.isEmpty() ? "컴파일 실패" : errors) + ")";
        }
        List<String> failed = r.tests().stream().filter(t -> !t.passed()).limit(3).map(CodeRunner.TestCase::name).toList();
        return "테스트 " + r.passed() + "개 통과, " + r.failed() + "개 실패" + (failed.isEmpty() ? "" : " " + failed);
    }

    static Map<String, String> toMap(List<DevDraftDto.FileDraft> files) {
        Map<String, String> m = new LinkedHashMap<>();
        for (var f : nz(files)) m.put(f.path(), f.content());
        return m;
    }

    @SafeVarargs
    private static List<DevDraftDto.FileDraft> concat(List<DevDraftDto.FileDraft>... lists) {
        List<DevDraftDto.FileDraft> out = new ArrayList<>();
        for (var l : lists) out.addAll(nz(l));
        return out;
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }
}
