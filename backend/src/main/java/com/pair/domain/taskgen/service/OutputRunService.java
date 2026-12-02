package com.pair.domain.taskgen.service;

import static com.pair.domain.taskgen.service.GenTextService.nz;

import com.pair.domain.taskgen.dto.DevDraftDto;
import com.pair.domain.taskgen.dto.DevDraftDto.FileDraft;
import com.pair.domain.taskgen.dto.OutputCaseDto;
import com.pair.infra.sandbox.CodeRunner;
import com.pair.infra.sandbox.SourceLanguage;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 출력 비교형 Draft 하나(어느 언어든)의 실행 결과를 한 번씩만 만들어 나눠 쓴다: 시작 코드, 정답(두 번), 오답마다, 다른 풀이마다.
 * 프로그램 = 보이는 파일 중 코드 파일(클래스와 그 언어의 읽기 전용 Main) 위에 풀이 파일을 덮은 것. 사례 입력은 d.cases() 전부(공개·숨은).
 * 스프링 빈이 아니다(Draft 마다 새로 만든다)
 */
final class OutputRunService {

    static final String TIMEOUT = "시간 초과";
    private static final int SHOWN_LINES = 6;

    record Variant(int number, String label, OutputCaseService.Outputs outputs) {}

    private final CodeRunner runner;
    private final DevDraftDto d;
    private OutputCaseService.Outputs start, solved, solvedAgain;
    private List<Variant> wrong, alt;

    OutputRunService(CodeRunner runner, DevDraftDto d) {
        this.runner = runner;
        this.d = d;
    }

    DevDraftDto draft() {
        return d;
    }

    /** 보이는 파일 중 코드 파일(클래스, Main, C++ 헤더). 사례·메모는 뺀다 */
    static Map<String, String> program(DevDraftDto d) {
        Map<String, String> m = new LinkedHashMap<>();
        for (var f : nz(d.files())) {
            if (f != null && f.path() != null && f.content() != null && f.path().startsWith("src/") && SourceLanguage.isAnySource(f.path())) m.put(f.path(), f.content());
        }
        return m;
    }

    /** 사례 입력이 있는 사례(기대 출력이 없어도 돌린다) */
    List<OutputCaseDto> cases() {
        return nz(d.cases()).stream().filter(c -> c != null && c.input() != null).toList();
    }

    OutputCaseService.Outputs run(List<FileDraft> overlay) {
        Map<String, String> p = program(d);
        for (var f : nz(overlay)) if (f != null && f.path() != null && f.content() != null) p.put(f.path(), f.content());
        return OutputCaseService.run(runner, p, cases());
    }

    OutputCaseService.Outputs start() {
        if (start == null) start = run(List.of());
        return start;
    }

    OutputCaseService.Outputs solved() {
        if (solved == null) solved = run(d.solution());
        return solved;
    }

    /** 정답을 한 번 더(출력이 실행마다 같은지) */
    OutputCaseService.Outputs solvedAgain() {
        if (solvedAgain == null) solvedAgain = run(d.solution());
        return solvedAgain;
    }

    List<Variant> wrong() {
        if (wrong == null) {
            wrong = new ArrayList<>();
            int n = 0;
            for (var w : nz(d.wrongFixes())) {
                if (w == null) continue;
                n++;
                wrong.add(new Variant(n, "오답 " + n + " (" + shortText(w.reason()) + ")", run(w.files())));
            }
        }
        return wrong;
    }

    List<Variant> alt() {
        if (alt == null) {
            alt = new ArrayList<>();
            int n = 0;
            for (var a : nz(d.altSolutions())) {
                if (a == null) continue;
                n++;
                alt.add(new Variant(n, "다른 풀이 " + n + (a.note() == null || a.note().isBlank() ? "" : " (" + shortText(a.note()) + ")"), run(a.files())));
            }
        }
        return alt;
    }

    /**
     * 기대 출력이 있는 사례 중 이 실행에서 다른 사례 → 이유(출력이 다름, 시간 초과, 실행 오류). 컴파일이 안 됐으면 모든 사례가 다르다.
     * 사례 순서는 d.cases() 순서
     */
    Map<String, String> mismatches(OutputCaseService.Outputs o) {
        Map<String, String> out = new LinkedHashMap<>();
        for (var c : cases()) {
            if (c.expected() == null) continue;
            if (!o.compiled()) out.put(c.name(), "컴파일되지 않음");
            else if (o.failed().containsKey(c.name())) out.put(c.name(), o.failed().get(c.name()));
            else if (!OutputCaseService.normalize(c.expected()).equals(OutputCaseService.normalize(Objects.requireNonNullElse(o.outputs().get(c.name()), "")))) {
                out.put(c.name(), "출력이 다름");
            }
        }
        return out;
    }

    /** 이 실행에서 시간 초과로 끝난 사례 */
    static List<String> timeouts(OutputCaseService.Outputs o) {
        return o.failed().entrySet().stream().filter(e -> TIMEOUT.equals(e.getValue())).map(Map.Entry::getKey).toList();
    }

    OutputCaseDto byName(String name) {
        return cases().stream().filter(c -> c.name().equals(name)).findFirst().orElse(null);
    }

    static boolean required(String name) {
        return name.startsWith(OutputCaseDto.REQUIRED);
    }

    static boolean sample(String name) {
        return name.startsWith(OutputCaseDto.SAMPLE);
    }

    /** 사례 하나의 입력, 기대 출력, 실제 출력을 짧게(재생성 피드백용): "required_x_1 입력 `A` / `B`, 기대 `1`, 실제 `2`" */
    String describe(String name, OutputCaseService.Outputs o, String actualLabel) {
        OutputCaseDto c = byName(name);
        if (c == null) return name;
        String actual = !o.compiled() ? "(컴파일 안 됨)" : o.failed().containsKey(name) ? "(" + o.failed().get(name) + ")" : lines(o.outputs().get(name));
        return name + " 입력 " + lines(c.input()) + ", 기대 출력 " + lines(c.expected()) + ", " + actualLabel + " " + actual;
    }

    /** 여러 줄을 `줄` / `줄` 로(앞 몇 줄만) */
    static String lines(String text) {
        List<String> l = (text == null ? "" : text).lines().map(String::strip).filter(x -> !x.isEmpty()).toList();
        if (l.isEmpty()) return "(없음)";
        List<String> shown = l.size() > SHOWN_LINES ? l.subList(0, SHOWN_LINES) : l;
        return String.join(" / ", shown.stream().map(x -> "`" + x + "`").toList()) + (l.size() > SHOWN_LINES ? " / …(" + (l.size() - SHOWN_LINES) + "줄 더)" : "");
    }

    static String shortText(String s) {
        return s == null ? "" : s.length() > 40 ? s.substring(0, 40) + "…" : s;
    }
}
