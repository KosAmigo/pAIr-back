package com.pair.domain.taskgen.service;

import static com.pair.domain.taskgen.service.GenCheckService.fail;
import static com.pair.domain.taskgen.service.GenCheckService.ok;
import static com.pair.domain.taskgen.service.GenCheckService.warnResult;
import static com.pair.domain.taskgen.service.GenTextService.nz;

import com.pair.domain.taskgen.dto.CommandListDto;
import com.pair.domain.taskgen.dto.CommandListDto.Command;
import com.pair.domain.taskgen.dto.CommandListDto.Kind;
import com.pair.domain.taskgen.dto.DevDraftDto;
import com.pair.domain.taskgen.dto.GenCheckResultDto;
import com.pair.domain.taskgen.dto.OutputCaseDto;
import com.pair.infra.sandbox.CodeRunner;
import com.pair.infra.sandbox.SourceLanguage;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 출력 비교형 개발 과제의 실행 검사(pAIr-docs 설계/출력_비교형_개발_과제.md 6절 생성 검사 대응표). Java 원본에서 돈다.
 * 언어판은 이 검사 대신 Java 실행 결과와 같은지(M8, EquivalenceCheckService.output)를 본다.
 * 사례 입력 읽기, 기대 출력 만들기, 재현성은 사례 단계(DevOutputRunService)가 이미 본다
 */
final class OutputCheckService {

    static final String START_SAMPLE = "시작 코드가 공개 예시와 맞음";
    static final String START_FLAW = "시작 코드가 결함 사례에서 다름";
    static final String SOLVED = "정답이 모든 사례와 같음";
    static final String WRONG = "오답마다 숨은 필수 사례에서 다름";
    static final String ALT = "다른 풀이가 모든 사례와 같음";
    static final String FAKE = "추가한 메서드를 상수로 바꾸면 숨은 필수 사례에서 다름";
    static final String FLAW_CASES = "숨은 결함을 숨은 사례가 잡음";
    static final String TIME = "각 사례가 시간 안에 끝남";

    /** 이 검사들이 실패하면 다시 돌릴 단계(DevOutputRunService.owners) */
    static final Set<String> CODE_OWNED = Set.of(START_SAMPLE, START_FLAW);
    static final Set<String> ANSWER_OWNED = Set.of(SOLVED, WRONG, ALT, FLAW_CASES, TIME);

    private OutputCheckService() {}

    static List<GenCheckService<DevDraftDto>> checks(CodeRunner runner, DevDraftDto draft) {
        OutputRunService runs = new OutputRunService(runner, draft);
        return List.of(
                DevCheckService.check(START_SAMPLE, d -> startSample(runs)),
                DevCheckService.check(START_FLAW, d -> startFlaw(runs)),
                DevCheckService.check(SOLVED, d -> solved(runs)),
                DevCheckService.checkOwnLevel(WRONG, d -> wrong(runs)),
                DevCheckService.checkOwnLevel(ALT, d -> alt(runs)),
                DevCheckService.check(FAKE, d -> fake(runner, runs)),
                DevCheckService.checkOwnLevel(FLAW_CASES, d -> flawCases(runs)),
                DevCheckService.check(TIME, d -> time(runs)));
    }

    /**
     * 시작 코드 + 공개 예시: 기존 명령의 줄은 기대 출력과 같고, 새 명령(시작 코드에서 틀인 메서드)의 줄은 ERROR 여야 한다(아직 기능이 없다는 확인).
     * 새 바꾸는 명령 뒤의 줄은 상태가 정답과 달라 비교하지 않는다. 공개 예시 입력은 정답에서 ERROR 가 없으므로 조회 명령마다 기대 출력 한 줄이 대응한다
     */
    static GenCheckResultDto startSample(OutputRunService runs) {
        DevDraftDto d = runs.draft();
        OutputCaseService.Outputs start = runs.start();
        if (!start.compiled()) return fail("시작 코드가 Main 과 함께 컴파일되지 않습니다: " + start.compileProblem());
        Set<String> added = addedCommands(d);
        List<String> bad = new ArrayList<>();
        int skipped = 0, samples = 0;
        for (var c : runs.cases()) {
            if (!c.sample() || c.expected() == null) continue;
            samples++;
            if (start.failed().containsKey(c.name())) {
                bad.add(c.name() + ": 시작 코드가 끝나지 못했습니다(" + start.failed().get(c.name()) + ")");
                continue;
            }
            Alignment a = align(d.commandList(), added, c.input(), c.expected(), start.outputs().get(c.name()));
            skipped += a.skipped();
            if (a.problem() != null) bad.add(c.name() + ": " + a.problem());
        }
        if (samples == 0) return fail("공개 예시(sample) 사례가 없습니다.");
        if (!bad.isEmpty()) {
            return fail(String.join(" / ", bad) + ". 공개 예시는 결함을 건드리지 않아 시작 코드에서도 기존 명령의 출력이 같아야 하고, 새 기능 명령은 아직 틀이라 ERROR 여야 합니다.");
        }
        return ok("공개 예시 " + samples + "개에서 기존 명령의 줄은 기대 출력과 같고 새 명령의 줄은 ERROR 입니다"
                + (skipped == 0 ? "." : "(새 바꾸는 명령 뒤의 줄 " + skipped + "개는 상태가 달라 비교하지 않음)."));
    }

    record Alignment(String problem, int skipped) {}

    /** 공개 예시 한 개를 명령 줄 단위로 맞춰 본다. problem 이 null 이면 맞음 */
    static Alignment align(CommandListDto list, Set<String> added, String input, String expected, String actual) {
        Map<String, Command> byName = new LinkedHashMap<>();
        for (Command c : nz(list.commands())) byName.put(c.name(), c);
        List<String> want = OutputCaseService.normalize(expected == null ? "" : expected).lines().toList();
        List<String> got = OutputCaseService.normalize(actual == null ? "" : actual).lines().toList();
        int w = 0, g = 0, queries = 0, compared = 0;
        boolean stopped = false;
        for (String raw : (input == null ? "" : input).replace("\r\n", "\n").split("\n")) {
            String s = raw.strip();
            if (s.isEmpty() || s.startsWith("#")) continue;
            List<String> t = OutputCaseService.tokens(s);
            Command cmd = t == null || t.isEmpty() ? null : byName.get(t.getFirst());
            if (cmd == null) continue;
            boolean isNew = added.contains(cmd.name());
            if (cmd.kind() == Kind.QUERY) {
                queries++;
                String solution = w < want.size() ? want.get(w) : null;
                w++;
                if (stopped) continue;
                String line = isNew ? OutputCaseService.ERROR : solution;
                String seen = g < got.size() ? got.get(g) : null;
                g++;
                compared++;
                if (line == null || !line.equals(seen)) {
                    return new Alignment("`" + s + "` 줄에서 " + (isNew ? "새 명령이라 ERROR" : "기대 출력 `" + line + "`") + " 이어야 하는데 시작 코드는 "
                            + (seen == null ? "출력이 없습니다" : "`" + seen + "`") + (isNew || seen == null || !OutputCaseService.ERROR.equals(seen) ? "" : "(기존 명령이 예외로 끝남)"), 0);
                }
            } else if (isNew && !stopped) {
                String seen = g < got.size() ? got.get(g) : null;
                g++;
                if (!OutputCaseService.ERROR.equals(seen)) {
                    return new Alignment("새 명령 `" + s + "` 줄이 시작 코드에서 ERROR 가 아닙니다(" + (seen == null ? "출력 없음" : "`" + seen + "`") + "). 추가할 메서드는 틀로만 두세요", 0);
                }
                stopped = true;
            }
        }
        if (!stopped && g < got.size()) return new Alignment("시작 코드가 기대보다 줄을 더 냅니다(`" + got.get(g) + "`). 기존 바꾸는 명령이 예외로 끝났을 수 있습니다", 0);
        return new Alignment(null, queries - compared);
    }

    /** 새 기능 명령: 시작 코드에서 틀(예외만 던짐)인 메서드를 부르는 명령. Java 원본에서만 본다 */
    static Set<String> addedCommands(DevDraftDto d) {
        Set<String> stubs = FakeImplService.stubMethods(d);
        Set<String> out = new java.util.LinkedHashSet<>();
        for (Command c : nz(d.commandList().commands())) if (stubs.contains(c.method())) out.add(c.name());
        return out;
    }

    /** 결함을 겨누는 required 사례는 시작 코드에서 출력이 달라야 한다(시간 초과·실행 오류가 아니라 정상 종료한 다른 출력) */
    static GenCheckResultDto startFlaw(OutputRunService runs) {
        OutputCaseService.Outputs start = runs.start();
        if (!start.compiled()) return fail("시작 코드가 Main 과 함께 컴파일되지 않습니다: " + start.compileProblem());
        Map<String, String> differ = runs.mismatches(start);
        List<OutputCaseDto> flawCases = runs.cases().stream().filter(c -> c.targetsFlaw() && OutputRunService.required(c.name()) && c.expected() != null).toList();
        if (flawCases.isEmpty()) return fail("결함을 겨누는 required 사례(targetsFlaw)가 없습니다.");
        List<String> bad = new ArrayList<>();
        for (var c : flawCases) {
            String why = differ.get(c.name());
            if (why == null) bad.add(c.name() + " 이 시작 코드에서도 기대 출력과 같습니다(결함이 출력을 바꾸지 않음): " + runs.describe(c.name(), start, "시작 코드 출력"));
            else if (!"출력이 다름".equals(why)) bad.add(c.name() + " 에서 시작 코드가 정상으로 끝나지 못했습니다(" + why + ")");
        }
        if (!bad.isEmpty()) return fail(String.join(" / ", bad) + ". 결함은 시작 코드의 기존 기능이 결함 사례의 입력에서 다른 값을 내게 두세요.");
        return ok("결함을 겨누는 required 사례 " + flawCases.size() + "개 모두 시작 코드에서 출력이 다릅니다.");
    }

    static GenCheckResultDto solved(OutputRunService runs) {
        OutputCaseService.Outputs r = runs.solved();
        if (!r.compiled()) return fail("정답이 Main 과 함께 컴파일되지 않습니다: " + r.compileProblem());
        Map<String, String> differ = runs.mismatches(r);
        if (differ.isEmpty()) return ok("정답이 사례 " + runs.cases().size() + "개 모두 기대 출력과 같습니다.");
        return fail("정답이 기대 출력과 다른 사례: " + String.join(" / ", differ.keySet().stream().limit(4).map(n -> runs.describe(n, r, "정답 출력")).toList()));
    }

    /** 오답마다 숨은 required 사례 하나 이상에서 달라야 한다. 공개 예시에서도 다르면 응시자가 바로 알아채는 약한 오답이라 경고 */
    static GenCheckResultDto wrong(OutputRunService runs) {
        String p = DevRunService.wrongFixProblem(runs.draft());
        if (p != null) return fail(p);
        List<String> bad = new ArrayList<>(), weak = new ArrayList<>();
        for (var w : runs.wrong()) {
            if (!w.outputs().compiled()) {
                bad.add(w.label() + " 이 컴파일되지 않습니다: " + w.outputs().compileProblem());
                continue;
            }
            Map<String, String> differ = runs.mismatches(w.outputs());
            List<String> required = differ.keySet().stream().filter(OutputRunService::required).toList();
            List<String> samples = differ.keySet().stream().filter(OutputRunService::sample).toList();
            if (required.isEmpty()) {
                bad.add(w.label() + " 이 숨은 필수 사례를 모두 맞힙니다" + (differ.isEmpty() ? "" : "(다른 사례: " + differ.keySet() + ", required 가 아님)")
                        + ". 이 오답을 가르는 required 사례가 필요합니다");
            } else if (!samples.isEmpty()) {
                weak.add(w.label() + " 이 공개 예시 " + samples + " 에서도 다릅니다. 공개 예시는 맞히고 숨은 사례에서만 틀리는 오답이어야 그럴듯한 풀이가 됩니다");
            }
        }
        if (!bad.isEmpty()) return fail(String.join(" / ", bad));
        if (!weak.isEmpty()) return warnResult(String.join(" / ", weak));
        return ok("오답 " + runs.wrong().size() + "개 모두 숨은 필수 사례에서 출력이 다릅니다.");
    }

    /** 다른 방식의 올바른 풀이는 모든 사례에서 같아야 한다(M2). 없거나 정답과 같으면 경고 */
    static GenCheckResultDto alt(OutputRunService runs) {
        DevDraftDto d = runs.draft();
        if (nz(d.altSolutions()).isEmpty()) return warnResult("정답과 다른 방식의 올바른 풀이(altSolutions)가 없어 사례가 올바른 풀이를 떨어뜨리는지 확인하지 못했습니다.");
        String p = DevRunService.altSolutionProblem(d);
        if (p != null) return fail(p);
        List<String> bad = new ArrayList<>();
        for (var a : runs.alt()) {
            if (!a.outputs().compiled()) {
                bad.add(a.label() + " 이 컴파일되지 않습니다: " + a.outputs().compileProblem());
                continue;
            }
            Map<String, String> differ = runs.mismatches(a.outputs());
            if (!differ.isEmpty()) {
                bad.add(a.label() + " 이 사례 " + differ.size() + "개에서 다릅니다: " + String.join(" / ", differ.keySet().stream().limit(3).map(n -> runs.describe(n, a.outputs(), "이 풀이 출력")).toList()));
            }
        }
        if (!bad.isEmpty()) return fail(String.join(" / ", bad) + ". 숨은 사례가 자료에 없는 선택(정렬, 경계, 표기)을 정하면 올바른 풀이가 떨어집니다. 사례를 자료가 정하는 결과만 보게 하거나, 다른 풀이가 요구를 지키게 고치세요.");
        return ok("다른 방식의 올바른 풀이 " + runs.alt().size() + "개 모두 모든 사례에서 기대 출력과 같습니다.");
    }

    /** 추가한 메서드를 상수 반환으로 바꾼 정답이 숨은 required 사례 하나 이상에서 달라야 한다(사례가 구현을 확인한다). Java 원본만 본다 */
    static GenCheckResultDto fake(CodeRunner runner, OutputRunService runs) {
        DevDraftDto d = runs.draft();
        if (LanguageRuleService.of(d) != SourceLanguage.JAVA) return ok("Java 과제만 확인합니다.");
        if (runner == null) return ok("실행기가 없어 확인하지 않았습니다.");
        List<String> bad = new ArrayList<>();
        int tried = 0;
        for (FakeImplService.Fake f : FakeImplService.fakes(d)) {
            List<DevDraftDto.FileDraft> overlay = new ArrayList<>(nz(d.solution()));
            overlay.removeIf(x -> x != null && f.path().equals(x.path()));
            overlay.add(new DevDraftDto.FileDraft(f.path(), f.content()));
            OutputCaseService.Outputs r = runs.run(overlay);
            if (!r.compiled()) continue;
            tried++;
            if (runs.mismatches(r).keySet().stream().noneMatch(OutputRunService::required)) {
                bad.add(f.method() + "() 를 `return " + f.constant() + ";` 로 바꿔도 숨은 필수 사례가 모두 같습니다");
            }
        }
        if (!bad.isEmpty()) return fail(String.join(" / ", bad) + ". 그 메서드의 결과가 다른 값이 되는 required 사례가 설계도에 있어야 합니다.");
        return ok(tried == 0 ? "상수로 바꿀 수 있는 추가 메서드가 없습니다." : "추가한 메서드를 상수로 바꾸면 숨은 필수 사례가 달라집니다(" + tried + "가지).");
    }

    /** E3: 선언한 숨은 결함마다 caughtBy 가 required 사례이고, 그 사례가 시작 코드나 오답 하나에서 실제로 달라야 한다 */
    static GenCheckResultDto flawCases(OutputRunService runs) {
        DevDraftDto d = runs.draft();
        if (d.hiddenFlaws() == null || d.hiddenFlaws().isEmpty()) return fail("숨은 결함(hiddenFlaws)이 1개 이상 있어야 합니다.");
        Set<String> caught = new java.util.HashSet<>(runs.mismatches(runs.start()).keySet());
        for (var w : runs.wrong()) if (w.outputs().compiled()) caught.addAll(runs.mismatches(w.outputs()).keySet());
        List<String> bad = new ArrayList<>();
        int i = 0;
        for (var f : d.hiddenFlaws()) {
            i++;
            String name = f == null || f.caughtBy() == null ? "" : f.caughtBy().strip();
            OutputCaseDto c = runs.byName(name);
            if (c == null || !OutputRunService.required(name)) bad.add("숨은 결함 " + i + "의 caughtBy '" + name + "' 가 required 사례 이름이 아닙니다");
            else if (!caught.contains(name)) bad.add("숨은 결함 " + i + "을 잡는 사례 " + name + " 가 시작 코드와 오답 어디에서도 다르지 않아 결함을 잡지 못합니다");
        }
        return bad.isEmpty() ? ok("숨은 결함 " + d.hiddenFlaws().size() + "개를 잡는 숨은 사례가 실제로 달라집니다.") : fail(String.join(" / ", bad));
    }

    /** 정답·다른 풀이·오답·시작 코드가 사례마다 시간 안(실행기의 입력당 제한)에 끝나야 한다 */
    static GenCheckResultDto time(OutputRunService runs) {
        List<String> bad = new ArrayList<>();
        addTimeouts(bad, "시작 코드", runs.start());
        addTimeouts(bad, "정답", runs.solved());
        for (var w : runs.wrong()) addTimeouts(bad, w.label(), w.outputs());
        for (var a : runs.alt()) addTimeouts(bad, a.label(), a.outputs());
        return bad.isEmpty() ? ok("모든 실행이 사례마다 시간 안에 끝났습니다.") : fail("시간 초과: " + String.join(" / ", bad) + ". 입력을 줄이거나 반복을 줄이세요.");
    }

    private static void addTimeouts(List<String> bad, String label, OutputCaseService.Outputs o) {
        List<String> t = OutputRunService.timeouts(o);
        if (!t.isEmpty()) bad.add(label + " " + t);
    }
}
