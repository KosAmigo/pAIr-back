package com.pair.domain.taskgen.service;

import static com.pair.domain.taskgen.service.GenTextService.nz;

import com.pair.domain.taskgen.dto.DevDraftDto;
import com.pair.domain.taskgen.dto.GenCheckResultDto;
import com.pair.domain.taskgen.dto.OutputCaseDto;
import com.pair.infra.sandbox.CodeRunner.RunResult;
import com.pair.infra.sandbox.CodeRunner.TestCase;
import com.pair.infra.sandbox.SourceLanguage;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * 동일성 검사(기준 문서 M8): Java 원본과 번역본이 완전히 같은 문제인지 기계로 비교한다(설계 pAIr-docs 설계/같은_과제_여러_언어.md 3절).
 * 테스트 이름과 입력값, 시작 코드·오답에서 실패하는 테스트 집합, 정답 통과, API 모양, 설명이 말하는 자료.
 * 실행은 하지 않는다: 실행 결과(Runs)는 부르는 쪽이 넘긴다.
 */
final class EquivalenceCheckService {

    static final String NAMES = "M8 테스트 이름이 같음";
    static final String INPUTS = "M8 테스트 입력값이 같음";
    static final String START_FAILS = "M8 시작 코드에서 실패하는 숨은 테스트가 같음";
    static final String SOLVED = "M8 정답이 숨은 테스트를 모두 통과";
    static final String WRONG_FAILS = "M8 오답마다 실패하는 테스트가 같음";
    static final String API = "M8 API 모양이 대응함";
    static final String MENTIONS = "M8 설명이 말하는 자료가 그 언어 파일에 있음";

    private static final int SHOWN = 4;

    // 출력 비교형 M8(같은 입력 → 같은 출력). 테스트 이름·입력값·API 모양 비교는 쓰지 않는다(Main 을 코드로 만들어 API 는 컴파일로 확인)
    static final String OUT_SOLVED = "M8 정답 출력이 Java 와 같음";
    static final String OUT_REPRO = "M8 정답 출력이 실행마다 같음";
    static final String OUT_START = "M8 시작 코드의 불일치 사례가 Java 와 같음";
    static final String OUT_WRONG = "M8 오답마다 불일치 사례가 Java 와 같음";
    static final String OUT_ALT = "M8 다른 풀이가 모든 사례에서 Java 와 같음";
    static final String OUT_TIME = "M8 각 사례가 시간 안에 끝남";

    /** 한 언어판의 실행 결과 3종: 시작 코드+숨은 테스트, 정답+숨은 테스트, 오답마다(시작 코드+오답+숨은 테스트) */
    record Runs(RunResult startHidden, RunResult solved, List<RunResult> wrong) {}

    private static final Pattern STRING = Pattern.compile("\"(?:[^\"\\\\\\n]|\\\\.)*\"");
    private static final Pattern PY_STRING = Pattern.compile("\"(?:[^\"\\\\\\n]|\\\\.)*\"|'(?:[^'\\\\\\n]|\\\\.)*'");
    private static final Pattern NUMBER = Pattern.compile("(?<![\\w.])-?\\d[\\d_']*");
    private static final Pattern BLOCK_COMMENT = Pattern.compile("/\\*[\\s\\S]*?\\*/");
    private static final Pattern LINE_COMMENT = Pattern.compile("//[^\\n]*");
    private static final Pattern HASH_COMMENT = Pattern.compile("#[^\\n]*");
    private static final Pattern DOC_STRING = Pattern.compile("\"\"\"[\\s\\S]*?\"\"\"");

    private static final Pattern JAVA_TYPE = Pattern.compile("public\\s+(?:final\\s+|abstract\\s+|sealed\\s+|static\\s+)*(?:class|record|interface|enum)\\s+(\\w+)");
    private static final Pattern JAVA_METHOD = Pattern.compile(
            "public\\s+(?:static\\s+|final\\s+|synchronized\\s+|abstract\\s+)*(?:<[^>]+>\\s+)?([\\w<>\\[\\],.?\\s]+?)\\s+(\\w+)\\s*\\(([^)]*)\\)\\s*(?:throws\\s+[\\w., ]+)?\\s*[{;]");
    private static final Pattern PY_TYPE = Pattern.compile("(?m)^class\\s+(\\w+)");
    private static final Pattern PY_DEF = Pattern.compile("(?m)^\\s*(?:async\\s+)?def\\s+(\\w+)\\s*\\(([^)]*)\\)");
    private static final Pattern CPP_TYPE = Pattern.compile("\\b(?:class|struct)\\s+(\\w+)");
    private static final Pattern CPP_FUNCTION = Pattern.compile("(?<![.>\\w])([A-Za-z_]\\w*)\\s*\\(([^()]*)\\)\\s*(?:const\\s*)?(?:noexcept\\s*)?[;{]");
    private static final Set<String> CPP_KEYWORDS = Set.of("if", "for", "while", "switch", "catch", "return", "sizeof", "TEST", "TEST_F", "TEST_P", "static_assert", "operator");

    private static final Pattern CAMEL_TOKEN = Pattern.compile("\\b[A-Za-z][A-Za-z0-9]*[A-Z][A-Za-z0-9]*\\b");
    private static final Pattern JAVA_EXTENSION = Pattern.compile("\\w\\.java\\b");

    private EquivalenceCheckService() {}

    /** Java 원본(java, javaRuns)과 번역본(target, targetRuns)을 비교한 결과 7개. 하나라도 ok 가 아니면 그 언어를 다시 번역한다 */
    static List<GenCheckResultDto> check(DevDraftDto java, Runs javaRuns, DevDraftDto target, Runs targetRuns) {
        List<GenCheckResultDto> out = new ArrayList<>();
        out.add(names(java, target));
        out.add(inputs(java, target));
        out.add(startFails(javaRuns, targetRuns));
        out.add(solved(targetRuns));
        out.add(wrongFails(javaRuns, targetRuns));
        out.add(api(java, target));
        out.add(mentions(java, target));
        return out;
    }

    /**
     * 출력 비교형 M8: 번역본이 Java 와 같은 입력에서 같은 출력을 내는지. 정답은 Java 기대 출력과 전 사례 같고 두 번 돌려도 같아야 하며,
     * 시작 코드의 불일치 사례 집합, 오답마다의 불일치 사례 집합이 Java 와 같고, 다른 풀이는 전 사례 같아야 한다.
     * 다르면 사례마다 입력, Java 출력, 번역 출력을 적어 다시 번역할 때 넘긴다
     */
    static List<GenCheckResultDto> output(OutputRunService java, OutputRunService target) {
        List<GenCheckResultDto> out = new ArrayList<>();
        OutputCaseService.Outputs solved = target.solved();
        Map<String, String> differ = target.mismatches(solved);
        out.add(!solved.compiled() ? new GenCheckResultDto(OUT_SOLVED, false, "번역한 정답이 Main 과 함께 컴파일되지 않습니다: " + solved.compileProblem())
                : differ.isEmpty() ? new GenCheckResultDto(OUT_SOLVED, true, "번역한 정답이 사례 " + target.cases().size() + "개 모두 Java 기대 출력과 같습니다.")
                : new GenCheckResultDto(OUT_SOLVED, false, "번역한 정답이 Java 와 다른 사례 " + differ.size() + "개: "
                        + String.join(" / ", differ.keySet().stream().limit(SHOWN).map(n -> target.describe(n, solved, "번역 출력")).toList())));
        if (solved.compiled() && differ.isEmpty()) {
            OutputCaseService.Outputs again = target.solvedAgain();
            List<String> unstable = target.cases().stream().map(OutputCaseDto::name)
                    .filter(n -> !Objects.equals(solved.outputs().get(n), again.outputs().get(n))).toList();
            out.add(unstable.isEmpty() ? new GenCheckResultDto(OUT_REPRO, true, "번역한 정답을 두 번 돌린 출력이 같습니다.")
                    : new GenCheckResultDto(OUT_REPRO, false, "번역한 정답을 두 번 돌린 출력이 다른 사례: " + unstable
                            + ". 순서 없는 모음(Python set, C++ unordered_map)의 순서를 출력에 쓰지 말고 Java 와 같은 순서로 만드세요."));
        }
        out.add(sameMismatches(OUT_START, "시작 코드", java, java.start(), target, target.start()));
        out.add(wrongSame(java, target));
        out.add(altSame(target));
        out.add(time(target));
        return out;
    }

    /** 두 실행의 불일치 사례 집합이 같은가. 다르면 사례마다 Java 출력과 번역 출력을 보인다 */
    private static GenCheckResultDto sameMismatches(String name, String label, OutputRunService java, OutputCaseService.Outputs javaRun,
            OutputRunService target, OutputCaseService.Outputs targetRun) {
        if (!targetRun.compiled()) return new GenCheckResultDto(name, false, "번역한 " + label + "가 Main 과 함께 컴파일되지 않습니다: " + targetRun.compileProblem());
        Set<String> want = java.mismatches(javaRun).keySet(), have = target.mismatches(targetRun).keySet();
        if (want.equals(have)) return new GenCheckResultDto(name, true, label + "의 불일치 사례가 Java 와 같습니다(" + want.size() + "개).");
        List<String> parts = new ArrayList<>();
        for (var c : target.cases()) {
            boolean w = want.contains(c.name()), h = have.contains(c.name());
            if (w == h) continue;
            parts.add(c.name() + " 입력 " + OutputRunService.lines(c.input()) + ": Java " + label + " 출력 " + shownOutput(javaRun, c.name()) + "(" + (w ? "기대와 다름" : "기대와 같음")
                    + "), 번역 " + label + " 출력 " + shownOutput(targetRun, c.name()) + "(" + (h ? "기대와 다름" : "기대와 같음") + ")");
        }
        return new GenCheckResultDto(name, false, label + "의 불일치 사례가 Java 와 다릅니다: " + String.join(" / ", parts.stream().limit(SHOWN).toList())
                + (parts.size() > SHOWN ? " 외 " + (parts.size() - SHOWN) + "개" : "") + ". 같은 입력에서 Java " + label + "와 같은 출력이 나오게 옮기세요.");
    }

    private static String shownOutput(OutputCaseService.Outputs o, String name) {
        if (!o.compiled()) return "(컴파일 안 됨)";
        if (o.failed().containsKey(name)) return "(" + o.failed().get(name) + ")";
        return OutputRunService.lines(o.outputs().get(name));
    }

    private static GenCheckResultDto wrongSame(OutputRunService java, OutputRunService target) {
        List<OutputRunService.Variant> jw = java.wrong(), tw = target.wrong();
        if (jw.size() != tw.size()) return new GenCheckResultDto(OUT_WRONG, false, "오답 수가 Java(" + jw.size() + ")와 다릅니다(" + tw.size() + "). 오답을 같은 순서로 모두 옮기세요.");
        List<String> bad = new ArrayList<>();
        for (int i = 0; i < jw.size(); i++) {
            GenCheckResultDto r = sameMismatches(OUT_WRONG, "오답 " + (i + 1), java, jw.get(i).outputs(), target, tw.get(i).outputs());
            if (!r.ok()) bad.add(r.detail());
        }
        return bad.isEmpty() ? new GenCheckResultDto(OUT_WRONG, true, "오답 " + jw.size() + "개 모두 불일치 사례가 Java 와 같습니다.") : new GenCheckResultDto(OUT_WRONG, false, String.join(" / ", bad));
    }

    private static GenCheckResultDto altSame(OutputRunService target) {
        List<String> bad = new ArrayList<>();
        for (var a : target.alt()) {
            if (!a.outputs().compiled()) {
                bad.add("번역한 " + a.label() + " 이 Main 과 함께 컴파일되지 않습니다: " + a.outputs().compileProblem());
                continue;
            }
            Map<String, String> differ = target.mismatches(a.outputs());
            if (!differ.isEmpty()) bad.add("번역한 " + a.label() + " 이 Java 와 다른 사례: " + String.join(" / ", differ.keySet().stream().limit(SHOWN).map(n -> target.describe(n, a.outputs(), "번역 출력")).toList()));
        }
        return bad.isEmpty() ? new GenCheckResultDto(OUT_ALT, true, "번역한 다른 풀이 " + target.alt().size() + "개 모두 모든 사례에서 Java 기대 출력과 같습니다.")
                : new GenCheckResultDto(OUT_ALT, false, String.join(" / ", bad));
    }

    private static GenCheckResultDto time(OutputRunService target) {
        List<String> bad = new ArrayList<>();
        if (!OutputRunService.timeouts(target.start()).isEmpty()) bad.add("시작 코드 " + OutputRunService.timeouts(target.start()));
        if (!OutputRunService.timeouts(target.solved()).isEmpty()) bad.add("정답 " + OutputRunService.timeouts(target.solved()));
        for (var w : target.wrong()) if (!OutputRunService.timeouts(w.outputs()).isEmpty()) bad.add(w.label() + " " + OutputRunService.timeouts(w.outputs()));
        for (var a : target.alt()) if (!OutputRunService.timeouts(a.outputs()).isEmpty()) bad.add(a.label() + " " + OutputRunService.timeouts(a.outputs()));
        return bad.isEmpty() ? new GenCheckResultDto(OUT_TIME, true, "모든 실행이 사례마다 시간 안에 끝났습니다.") : new GenCheckResultDto(OUT_TIME, false, "시간 초과: " + String.join(" / ", bad));
    }

    private static GenCheckResultDto names(DevDraftDto java, DevDraftDto target) {
        List<String> bad = new ArrayList<>();
        sameNames("공개 테스트", testNames(nz(java.files())), testNames(nz(target.files())), bad);
        sameNames("숨은 테스트", GenTextService.testNames(java.hiddenTests()), GenTextService.testNames(target.hiddenTests()), bad);
        return bad.isEmpty() ? new GenCheckResultDto(NAMES, true, "공개·숨은 테스트 이름이 Java 와 같습니다(이름 규칙 변환만 다름).")
                : new GenCheckResultDto(NAMES, false, String.join(" / ", bad));
    }

    private static List<String> testNames(List<DevDraftDto.FileDraft> files) {
        return GenTextService.testNames(files.stream().filter(f -> f != null && f.path() != null && f.path().startsWith("test/")).toList());
    }

    private static void sameNames(String label, List<String> javaNames, List<String> targetNames, List<String> bad) {
        Map<String, String> want = byCanonical(javaNames), have = byCanonical(targetNames);
        List<String> missing = want.entrySet().stream().filter(e -> !have.containsKey(e.getKey())).map(Map.Entry::getValue).toList();
        List<String> extra = have.entrySet().stream().filter(e -> !want.containsKey(e.getKey())).map(Map.Entry::getValue).toList();
        if (!missing.isEmpty()) bad.add(label + " 가 빠졌습니다: " + shown(missing));
        if (!extra.isEmpty()) bad.add(label + " 가 더 있습니다: " + shown(extra));
    }

    private static Map<String, String> byCanonical(List<String> names) {
        Map<String, String> m = new LinkedHashMap<>();
        for (String n : names) m.putIfAbsent(LanguageRuleService.canonical(n), n);
        return m;
    }

    private static GenCheckResultDto inputs(DevDraftDto java, DevDraftDto target) {
        Map<String, Set<String>> want = literalsByTest(nz(java.files()), nz(java.hiddenTests()));
        Map<String, Set<String>> have = literalsByTest(nz(target.files()), nz(target.hiddenTests()));
        List<String> bad = new ArrayList<>();
        for (var e : want.entrySet()) {
            Set<String> got = have.get(e.getKey());
            if (got == null) continue;
            if (!got.equals(e.getValue())) {
                Set<String> missing = new TreeSet<>(e.getValue());
                missing.removeAll(got);
                Set<String> extra = new TreeSet<>(got);
                extra.removeAll(e.getValue());
                bad.add(e.getKey() + ": 빠진 값 " + shown(missing) + ", 더 있는 값 " + shown(extra));
            }
        }
        return bad.isEmpty() ? new GenCheckResultDto(INPUTS, true, "테스트마다 코드 안 숫자·문자열 값이 Java 와 같습니다.")
                : new GenCheckResultDto(INPUTS, false, "테스트 입력값이 Java 와 다릅니다: " + shown(bad));
    }

    /** 비교 이름 → 테스트 본문 안 숫자·문자열 값의 집합 (공개 테스트와 숨은 테스트 모두) */
    private static Map<String, Set<String>> literalsByTest(List<DevDraftDto.FileDraft> publicFiles, List<DevDraftDto.FileDraft> hidden) {
        Map<String, Set<String>> out = new LinkedHashMap<>();
        List<DevDraftDto.FileDraft> all = new ArrayList<>();
        publicFiles.stream().filter(f -> f != null && f.path() != null && f.path().startsWith("test/")).forEach(all::add);
        all.addAll(hidden);
        for (var f : all) {
            if (f == null || f.path() == null) continue;
            SourceLanguage l = LanguageRuleService.languageOfPath(f.path());
            LanguageRuleService.testBodies(f.path(), f.content()).forEach((name, body) -> out.computeIfAbsent(name, k -> new TreeSet<>()).addAll(literals(l, body)));
        }
        return out;
    }

    /** 본문에서 주석을 빼고 문자열 값("s:…")과 숫자 값("n:…", 자릿수 구분 기호·접미사 제외)을 모은다 */
    static Set<String> literals(SourceLanguage l, String body) {
        String t = body == null ? "" : body;
        if (l == SourceLanguage.PYTHON) {
            t = HASH_COMMENT.matcher(DOC_STRING.matcher(t).replaceAll(" ")).replaceAll(" ");
        } else {
            t = LINE_COMMENT.matcher(BLOCK_COMMENT.matcher(t).replaceAll(" ")).replaceAll(" ");
        }
        Set<String> out = new TreeSet<>();
        Pattern strings = l == SourceLanguage.PYTHON ? PY_STRING : STRING;
        Matcher m = strings.matcher(t);
        while (m.find()) {
            String s = m.group();
            out.add("s:" + s.substring(1, s.length() - 1));
        }
        String rest = strings.matcher(t).replaceAll(" ");
        Matcher n = NUMBER.matcher(rest);
        while (n.find()) out.add("n:" + n.group().replace("_", "").replace("'", ""));
        return out;
    }

    private static GenCheckResultDto startFails(Runs java, Runs target) {
        if (!target.startHidden().compiled()) return new GenCheckResultDto(START_FAILS, false, "시작 코드+숨은 테스트가 컴파일되지 않았습니다.");
        Set<String> want = failedNames(java.startHidden()), have = failedNames(target.startHidden());
        return want.equals(have) ? new GenCheckResultDto(START_FAILS, true, "시작 코드에서 실패하는 테스트 " + want.size() + "개가 Java 와 같습니다.")
                : new GenCheckResultDto(START_FAILS, false, "시작 코드에서 실패하는 테스트가 Java 와 다릅니다: " + difference(want, have));
    }

    private static GenCheckResultDto solved(Runs target) {
        RunResult r = target.solved();
        return r.allPassed() ? new GenCheckResultDto(SOLVED, true, "정답이 테스트 " + r.passed() + "개를 모두 통과합니다.")
                : new GenCheckResultDto(SOLVED, false, DevRunService.problem(r));
    }

    private static GenCheckResultDto wrongFails(Runs java, Runs target) {
        if (java.wrong().size() != target.wrong().size()) {
            return new GenCheckResultDto(WRONG_FAILS, false, "오답 개수가 다릅니다(Java " + java.wrong().size() + "개, 번역 " + target.wrong().size() + "개).");
        }
        List<String> bad = new ArrayList<>();
        for (int i = 0; i < java.wrong().size(); i++) {
            RunResult t = target.wrong().get(i);
            if (!t.compiled()) {
                bad.add("오답 " + (i + 1) + " 이 컴파일되지 않습니다");
                continue;
            }
            Set<String> want = failedNames(java.wrong().get(i)), have = failedNames(t);
            if (!want.equals(have)) bad.add("오답 " + (i + 1) + ": " + difference(want, have));
        }
        return bad.isEmpty() ? new GenCheckResultDto(WRONG_FAILS, true, "오답 " + java.wrong().size() + "개마다 실패하는 테스트가 Java 와 같습니다.")
                : new GenCheckResultDto(WRONG_FAILS, false, "오답에서 실패하는 테스트가 Java 와 다릅니다: " + String.join(" / ", bad));
    }

    private static Set<String> failedNames(RunResult r) {
        Set<String> out = new TreeSet<>();
        for (TestCase t : r.tests()) if (!t.passed()) out.add(LanguageRuleService.canonical(t.name()));
        return out;
    }

    private static String difference(Set<String> want, Set<String> have) {
        Set<String> missing = new TreeSet<>(want);
        missing.removeAll(have);
        Set<String> extra = new TreeSet<>(have);
        extra.removeAll(want);
        return "Java 에서만 실패 " + shown(missing) + ", 번역에서만 실패 " + shown(extra);
    }

    /** 공개 타입 이름 집합과 호출 가능한 것("이름/매개변수 수") 집합. 이름은 비교 이름(소문자, 밑줄 없음) */
    record Shape(Set<String> types, Set<String> callables) {}

    /** 모든 언어에서 비교하지 않는 Java 전용 메서드 이름(비교 이름) */
    private static final Set<String> JAVA_ONLY = Set.of("equals", "hashcode", "tostring");
    private static final Pattern JAVA_RECORD = Pattern.compile("record\\s+\\w+\\s*(?:<[^>]*>)?\\s*\\(([^)]*)\\)");
    private static final Pattern IDENT = Pattern.compile("\\b[A-Za-z_]\\w*\\b");
    private static final Pattern CALLED = Pattern.compile("([A-Za-z_]\\w*)\\s*\\(|::\\s*([A-Za-z_]\\w*)");

    /**
     * 비교할 API: Java 공개 API 중 공개·숨은 테스트가 실제로 부르는 클래스·메서드만.
     * equals·hashCode·toString, 레코드 접근자, getX/isX 접근자는 뺀다. 테스트가 부르지 않는 필러 파일의 클래스·메서드도 자연히 빠진다.
     */
    static Shape testedShape(DevDraftDto java) {
        Shape all = shape(java);
        Set<String> calledNames = new LinkedHashSet<>(), idents = new LinkedHashSet<>();
        List<DevDraftDto.FileDraft> tests = new ArrayList<>();
        nz(java.files()).stream().filter(f -> f != null && f.path() != null && f.path().startsWith("test/")).forEach(tests::add);
        nz(java.hiddenTests()).stream().filter(f -> f != null && f.path() != null).forEach(tests::add);
        for (var f : tests) {
            if (f.content() == null) continue;
            String code = LINE_COMMENT.matcher(BLOCK_COMMENT.matcher(f.content()).replaceAll(" ")).replaceAll(" ");
            code = STRING.matcher(code).replaceAll(" ");
            Matcher c = CALLED.matcher(code);
            while (c.find()) calledNames.add(key(c.group(1) != null ? c.group(1) : c.group(2)));
            Matcher i = IDENT.matcher(code);
            while (i.find()) idents.add(key(i.group()));
        }
        Set<String> accessors = new LinkedHashSet<>();
        for (var f : srcFiles(java)) {
            if (LanguageRuleService.languageOfPath(f.path()) != SourceLanguage.JAVA) continue;
            Matcher r = JAVA_RECORD.matcher(f.content());
            while (r.find()) {
                for (String part : r.group(1).split(",")) {
                    String[] w = part.strip().split("\\s+");
                    if (w.length >= 2) accessors.add(key(w[w.length - 1]));
                }
            }
        }
        Set<String> types = all.types().stream().filter(idents::contains).collect(Collectors.toCollection(LinkedHashSet::new));
        Set<String> calls = new LinkedHashSet<>();
        for (String c : all.callables()) {
            String name = c.substring(0, c.lastIndexOf('/'));
            boolean noArgs = c.endsWith("/0");
            if (!calledNames.contains(name) || JAVA_ONLY.contains(name)) continue;
            if (noArgs && (accessors.contains(name) || name.matches("get.+|is.+"))) continue;
            calls.add(c);
        }
        return new Shape(types, calls);
    }

    static GenCheckResultDto api(DevDraftDto java, DevDraftDto target) {
        Shape want = testedShape(java), have = shape(target);
        Set<String> stems = new LinkedHashSet<>();
        for (var f : srcFiles(target)) stems.add(key(LanguageRuleService.stem(f.path())));
        List<String> bad = new ArrayList<>();
        // 클래스는 모듈(파일) 이름으로 옮겨도 된다(유틸 클래스 → Python 모듈)
        List<String> missingTypes = want.types().stream().filter(t -> !have.types().contains(t) && stems.stream().noneMatch(s -> s.contains(t))).toList();
        if (!missingTypes.isEmpty()) bad.add("테스트가 쓰는 공개 클래스가 없습니다: " + shown(missingTypes));
        List<String> missingCalls = want.callables().stream().filter(c -> !have.callables().contains(c)).toList();
        if (!missingCalls.isEmpty()) bad.add("테스트가 부르는 공개 함수(이름/매개변수 수)가 없습니다: " + shown(missingCalls));
        return bad.isEmpty() ? new GenCheckResultDto(API, true, "테스트가 쓰는 공개 클래스·함수 " + (want.types().size() + want.callables().size()) + "개가 대응합니다.")
                : new GenCheckResultDto(API, false, String.join(" / ", bad));
    }

    private static List<DevDraftDto.FileDraft> srcFiles(DevDraftDto d) {
        return nz(d.files()).stream().filter(f -> f != null && f.path() != null && f.content() != null && f.path().startsWith("src/")
                && SourceLanguage.isAnySource(f.path())).toList();
    }

    static Shape shape(DevDraftDto d) {
        Set<String> types = new LinkedHashSet<>(), calls = new LinkedHashSet<>();
        for (var f : srcFiles(d)) {
            SourceLanguage l = LanguageRuleService.languageOfPath(f.path());
            String code = f.content();
            switch (l) {
                case JAVA -> {
                    find(JAVA_TYPE, code, m -> types.add(key(m.group(1))));
                    find(JAVA_METHOD, code, m -> {
                        String type = m.group(1).strip();
                        if (!type.matches("(?:.*\\s)?(?:record|class|enum|interface)")) calls.add(key(m.group(2)) + "/" + arity(m.group(3)));
                    });
                }
                case PYTHON -> {
                    find(PY_TYPE, code, m -> types.add(key(m.group(1))));
                    find(PY_DEF, code, m -> {
                        if (!m.group(1).startsWith("_")) calls.add(key(m.group(1)) + "/" + pythonArity(m.group(2)));
                    });
                }
                case CPP -> {
                    find(CPP_TYPE, code, m -> types.add(key(m.group(1))));
                    find(CPP_FUNCTION, code, m -> {
                        if (!CPP_KEYWORDS.contains(m.group(1))) calls.add(key(m.group(1)) + "/" + arity(m.group(2)));
                    });
                }
            }
        }
        return new Shape(types, calls);
    }

    private static void find(Pattern p, String text, java.util.function.Consumer<Matcher> each) {
        Matcher m = p.matcher(text);
        while (m.find()) each.accept(m);
    }

    private static String key(String name) {
        return name.replace("_", "").toLowerCase(java.util.Locale.ROOT);
    }

    /** 매개변수 수: 꺾쇠·괄호 안의 쉼표(Map<String, Integer>)는 세지 않는다 */
    static int arity(String params) {
        if (params == null || params.isBlank() || params.strip().equals("void")) return 0;
        int depth = 0, n = 1;
        for (char c : params.toCharArray()) {
            if (c == '<' || c == '(' || c == '[' || c == '{') depth++;
            else if (c == '>' || c == ')' || c == ']' || c == '}') depth--;
            else if (c == ',' && depth == 0) n++;
        }
        return n;
    }

    private static int pythonArity(String params) {
        int n = arity(params);
        String first = params == null ? "" : params.split(",")[0].strip();
        return first.equals("self") || first.equals("cls") ? n - 1 : n;
    }

    static GenCheckResultDto mentions(DevDraftDto java, DevDraftDto target) {
        StringBuilder text = new StringBuilder(String.join("\n", nz(target.description()))).append('\n').append(String.join("\n", nz(target.requirements())));
        for (var f : nz(target.files())) {
            if (f != null && f.path() != null && f.content() != null && !SourceLanguage.isAnySource(f.path())) text.append('\n').append(f.content());
        }
        List<String> bad = new ArrayList<>();
        Matcher ext = JAVA_EXTENSION.matcher(text);
        if (ext.find()) bad.add("설명·요구사항·자료에 .java 가 나옵니다(" + ext.group() + "). 파일 확장자 없이 쓰세요");
        StringBuilder targetCode = new StringBuilder();
        for (var f : srcFiles(target)) targetCode.append(f.content()).append('\n').append(LanguageRuleService.stem(f.path())).append('\n');
        String targetFlat = key(targetCode.toString());
        // 설계도가 만든 이름(Java 클래스·파일 이름, 테스트가 부르는 메서드)만 확인한다. LocalDate·List 같은 언어 표준 이름은 보지 않는다
        Set<String> designNames = new LinkedHashSet<>();
        Shape tested = testedShape(java);
        designNames.addAll(shape(java).types());
        for (var f : srcFiles(java)) designNames.add(key(LanguageRuleService.stem(f.path())));
        tested.callables().forEach(c -> designNames.add(c.substring(0, c.lastIndexOf('/'))));
        Set<String> missing = new LinkedHashSet<>();
        Matcher m = CAMEL_TOKEN.matcher(text);
        while (m.find()) {
            String token = key(m.group());
            if (designNames.contains(token) && !targetFlat.contains(token)) missing.add(m.group());
        }
        if (!missing.isEmpty()) bad.add("설명이 말하는 이름이 이 언어 파일에 없습니다: " + shown(List.copyOf(missing)));
        return bad.isEmpty() ? new GenCheckResultDto(MENTIONS, true, "설명이 말하는 파일·클래스 이름이 이 언어 파일에 있습니다.")
                : new GenCheckResultDto(MENTIONS, false, String.join(" / ", bad));
    }

    private static String shown(java.util.Collection<String> items) {
        List<String> l = new ArrayList<>(items);
        return l.size() <= SHOWN ? l.toString() : l.subList(0, SHOWN) + " 외 " + (l.size() - SHOWN) + "개";
    }
}
