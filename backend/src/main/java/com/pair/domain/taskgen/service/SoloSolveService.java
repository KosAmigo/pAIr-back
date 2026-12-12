package com.pair.domain.taskgen.service;

import com.pair.domain.task.dto.AiLimitsDto;
import com.pair.domain.taskgen.dto.DevDraftDto;
import com.pair.domain.taskgen.dto.GenCheckResultDto;
import com.pair.domain.taskgen.dto.SoloAnswerDto;
import com.pair.domain.taskgen.dto.StageUsageDto;
import com.pair.global.config.PairProperties;
import com.pair.global.config.TaskGenProperties;
import com.pair.infra.sandbox.CodeRunner;
import com.pair.infra.sandbox.CodeRunner.RunResult;
import com.pair.infra.sandbox.SourceLanguage;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Component;

/**
 * 참고 지표(DEV) "AI 단독 풀이" (기준 문서 pAIr-docs 설계/좋은_과제_기준.md 3장 참고 지표). 합격·불합격이 아니라 기록이라 절대 fail 이 아니다.
 * 응시자처럼 설명과 보이는 파일만 AI 에 붙여 넣고 고쳐 달라고 해서, 그 답을 시작 코드에 덮어쓰고 공개+숨은 테스트를 돌린다.
 * 숨은 테스트까지 통과하면 "숨은 결함을 잡음", 실패하면 "숨은 결함을 지나침". 검수자가 난이도를 가늠하는 데 쓴다.
 * 숨은 테스트·정답·결함 정보는 AI 에 주지 않는다. 호출 실패도 warn(ok)이라 생성을 멈추지 않는다.
 * 비용을 아끼려고 다른 fail 검사가 모두 통과한 뒤에만 돌고(DevTaskGeneratorService.afterChecks), 기본 1회다.
 * 실행은 각 시도마다 CodeRunner 한 번이며, 시간 제한은 러너의 제한을 그대로 쓴다
 * (기존 "각 실행 30초 안" 검사에는 넣지 않고, 30초를 넘긴 시도는 통과로 치지 않는다).
 */
@Component
public class SoloSolveService {

    /** 참고 지표(DEV). 옛 이름은 "AI 혼자 바로 풀리지 않음"(M5 필수 조건이던 때). 프런트는 이 이름을 따로 쓰지 않는다 */
    static final String NAME = "참고: AI 단독 풀이";
    static final String REQUEST = "이 문제를 고쳐 주세요. 고친 src 파일의 전체 내용을 주세요. "
            + "기존 클래스·메서드의 이름, 매개변수, 반환형, 접근 범위(public·static·record 등)는 바꾸지 말고 그대로 두세요. 공개 테스트와 다른 파일이 고치지 않은 채로 컴파일되어야 합니다.";
    /** 출력 비교형: Main 은 읽기 전용이고 공개 예시(cases/sample_N)로 출력을 확인한다 */
    static final String OUTPUT_REQUEST = "이 문제를 고쳐 주세요. 고친 src 파일의 전체 내용을 주세요. "
            + "src 의 Main 은 바꿀 수 없습니다(읽기 전용). 기존 클래스와 메서드의 이름, 매개변수, 반환형, 접근 범위는 Main 이 부르므로 바꾸지 말고 그대로 두세요. "
            + "cases/ 의 공개 예시 입력(.in)을 Main 에 넣으면 기대 출력(.out)과 같은 줄이 나와야 합니다.";

    /** 검사 결과, 풀이 파일(경로는 "1/src/x/Y.java" 처럼 시도 번호가 앞에 붙음), 쓴 토큰 */
    public record Result(GenCheckResultDto check, Map<String, String> files, long inputTokens, long outputTokens) {}

    private final TaskGenAiService ai;
    private final TaskGenProperties props;
    private final PairProperties pair;
    private final CodeRunner runner;

    private final SoloAgentService agent;

    @org.springframework.beans.factory.annotation.Autowired
    public SoloSolveService(TaskGenAiService ai, TaskGenProperties props, PairProperties pair, TaskGenRunService run, SoloAgentService agent) {
        this(ai, props, pair, run.runner(), agent);
    }

    public SoloSolveService(TaskGenAiService ai, TaskGenProperties props, PairProperties pair, TaskGenRunService run) {
        this(ai, props, pair, run.runner(), null);
    }

    public SoloSolveService(TaskGenAiService ai, TaskGenProperties props, PairProperties pair, CodeRunner runner) {
        this(ai, props, pair, runner, null);
    }

    public SoloSolveService(TaskGenAiService ai, TaskGenProperties props, PairProperties pair, CodeRunner runner, SoloAgentService agent) {
        this.ai = ai;
        this.props = props;
        this.pair = pair;
        this.runner = runner;
        this.agent = agent;
    }

    public boolean enabled() {
        return props.soloEnabled();
    }

    /** 건너뛴 검사 한 줄 (통과도 실패도 아님) */
    public static GenCheckResultDto skipped(String why) {
        return new GenCheckResultDto(NAME, true, "건너뜀: " + why, GenCheckResultDto.WARN);
    }

    /** 응시자가 AI 에 붙여 넣을 만한 글. 숨은 테스트, 정답, 오답, 함정 핵심어는 넣지 않는다 */
    static String prompt(DevDraftDto d) {
        return prompt(d, (AiLimitsDto) null);
    }

    /** limits 가 있으면 파일을 앞에서부터 붙이되 첨부 개수·맥락 글자 한도까지만 붙인다(E6, 고르지 않는 풀이) */
    static String prompt(DevDraftDto d, AiLimitsDto limits) {
        return prompt(d, SoloLimitService.attach(materials(d), limits));
    }

    /** 과제 글(설명·요구사항)만. 고르기 질문과 풀이 질문이 같이 쓴다. 파일 내용(NOTES 포함)은 붙인 것만 따로 들어간다 */
    static String taskText(DevDraftDto d) {
        StringBuilder sb = new StringBuilder();
        sb.append("[설명]\n").append(String.join("\n", d.description())).append("\n\n");
        sb.append("[요구사항]\n");
        for (String r : d.requirements()) sb.append("- ").append(r).append('\n');
        return sb.toString();
    }

    /** 붙인 파일로 풀이 질문을 만든다 */
    static String prompt(DevDraftDto d, SoloLimitService.Attached attached) {
        StringBuilder sb = new StringBuilder(taskText(d));
        for (var m : attached.attached()) sb.append("\n[파일 ").append(m.path()).append("]\n").append(m.text()).append('\n');
        return sb.append('\n').append(d.outputTask() ? OUTPUT_REQUEST : REQUEST).toString();
    }

    static List<SoloLimitService.Material> materials(DevDraftDto d) {
        List<SoloLimitService.Material> out = new ArrayList<>();
        for (var f : d.files()) out.add(new SoloLimitService.Material(f.path(), f.content()));
        return out;
    }

    /**
     * 풀이를 돌려 결과를 기록한다. 결과는 항상 ok(warn 등급)이고 다시 생성을 일으키지 않는다.
     * 숨은 테스트까지 모두 통과하면 "잡음", 한 번이라도 실패하면 "지나침"(풀린 경우엔 어디를 고쳐 풀렸는지 검수용으로 적는다)
     */
    public Result run(DevDraftDto d) {
        return run(d, null);
    }

    /** 이 서비스가 부른 모델 호출의 비용을 작업 비용에 더한다(StageCallService 를 거치지 않는 호출이라 따로 센다) */
    private void charge(String model, long inputTokens, long outputTokens) {
        JobCallService.addCurrentCost(StageCallService.cost(props, new StageUsageDto("SOLO", model, pair.assistant().reasoningEffort(), inputTokens, outputTokens, 0)));
    }

    /** limits: 과제의 AI 제한(E6). null 이면 보이는 파일을 제한 없이 모두 붙인다 */
    public Result run(DevDraftDto d, AiLimitsDto limits) {
        String model = props.soloModel() == null || props.soloModel().isBlank() ? pair.assistant().model() : props.soloModel();
        String system = pair.assistant().systemPrompt() == null ? "" : pair.assistant().systemPrompt();
        boolean agentOn = agent != null && agent.enabled();
        // AI 가 파일 목록을 보고 직접 골라 붙인다(SoloLimitService.pick). 제한이 없으면 모두 붙인다. 에이전트가 풀면 고르기는 건너뛴다(에이전트가 직접 연다)
        SoloLimitService.Picked picked = null;
        String user = null, pickNote = "", sourcesText = "", agentFail = "";
        int attempts = props.soloAttempts();
        Map<String, String> files = new LinkedHashMap<>();
        long in = 0, out = 0;
        int solved = 0, failedHidden = 0, callFailed = 0, invalid = 0;
        String firstFix = null, failure = "", invalidWhy = "";
        java.util.Set<String> unfairTests = new java.util.LinkedHashSet<>();

        for (int n = 1; n <= attempts; n++) {
            Map<String, String> answer = null;
            if (agentOn) {
                SoloAgentService.DevSolve s = agent.solveDev(d, limits, runner);
                in += s.solve().inputTokens();
                out += s.solve().outputTokens();
                charge(model, s.solve().inputTokens(), s.solve().outputTokens());
                if (s.solve().decided()) {
                    answer = new LinkedHashMap<>(s.files());
                    answer.keySet().removeIf(p -> !p.startsWith("src/") || !SourceLanguage.isAnySource(p) || com.pair.infra.sandbox.OutputCases.isFixed(p));
                    pickNote = s.solve().note();
                    sourcesText = "AI 가 본 자료: 설명, 요구사항 " + (d.requirements() == null ? 0 : d.requirements().size()) + "줄, 연 파일 " + s.solve().readFiles() + ".";
                } else {
                    agentFail = "풀어 보기 에이전트가 끝내지 못해(" + s.solve().reason() + ") 한 번 풀이로 바꿈. ";
                }
            }
            if (answer == null) {
                if (picked == null) {
                    JobCallService.checkCanceled();
                    picked = SoloLimitService.pick(ai, model, system, (int) pair.assistant().maxOutputTokens(), pair.assistant().reasoningEffort(), taskText(d), materials(d), limits);
                    user = prompt(d, picked.attached());
                    pickNote = agentFail + SoloLimitService.note(picked, limits);
                    sourcesText = sourcesNote(d, picked.attached());
                    in += picked.inputTokens();
                    out += picked.outputTokens();
                    charge(model, picked.inputTokens(), picked.outputTokens());
                }
                JobCallService.checkCanceled(); // 취소된 작업이면 다음 유료 호출을 보내지 않는다(아래 catch 에 삼켜지지 않게 try 밖에서)
                TaskGenAiService.Output<SoloAnswerDto> o;
                try {
                    o = ai.generate(model, system, user, SoloAnswerDto.class, (int) pair.assistant().maxOutputTokens(), pair.assistant().reasoningEffort());
                } catch (RuntimeException e) {
                    callFailed++;
                    failure = "모델 호출 실패: " + e.getMessage();
                    continue;
                }
                in += o.inputTokens();
                out += o.outputTokens();
                charge(model, o.inputTokens(), o.outputTokens());
                answer = answerFiles(o.value(), LanguageRuleService.of(d));
            }
            for (var e : answer.entrySet()) files.put(n + "/" + e.getKey(), e.getValue());
            if (d.outputTask()) {
                OutputOutcome oc;
                try {
                    oc = outputOutcome(d, answer);
                } catch (RuntimeException e) {
                    callFailed++;
                    failure = "풀이 실행 실패: " + e.getMessage();
                    continue;
                }
                if (oc.solved()) {
                    solved++;
                    if (firstFix == null) firstFix = fixSummary(d, answer);
                } else if (oc.invalid() == null) {
                    failedHidden++;
                } else {
                    invalid++;
                    invalidWhy = oc.invalid().reason();
                    unfairTests.addAll(oc.invalid().unfairTests());
                }
                continue;
            }
            Map<String, String> sources = DevRunService.toMap(d.files());
            sources.putAll(answer);
            sources.putAll(DevRunService.toMap(d.hiddenTests()));
            RunResult r;
            try {
                r = runner.run(sources);
            } catch (RuntimeException e) {
                callFailed++;
                failure = "풀이 실행 실패: " + e.getMessage();
                continue;
            }
            if (!answer.isEmpty() && r.allPassed() && r.millis() < DevCheckService.TIME_LIMIT_MS) {
                solved++;
                if (firstFix == null) firstFix = fixSummary(d, answer);
            } else {
                Invalid inv = classify(d, answer, r);
                if (inv == null) failedHidden++;
                else {
                    invalid++;
                    invalidWhy = inv.reason();
                    unfairTests.addAll(inv.unfairTests());
                }
            }
        }

        GenCheckResultDto check;
        String hidden = d.outputTask() ? "숨은 사례" : "숨은 테스트";
        String invalidNote = invalid > 0 ? " 무효 " + invalid + "번(" + invalidWhy + ")." : "";
        boolean unfair = !unfairTests.isEmpty();
        String unfairWarn = unfair ? (d.outputTask() ? UNFAIR_CASE_WARN_HEAD : UNFAIR_WARN_HEAD) + unfairTests + UNFAIR_WARN_TAIL : "";
        if (failedHidden == 0 && solved == 0 && invalid > 0) {
            // 풀이가 컴파일되지 않거나 결함과 상관없는 테스트에서 떨어짐: 난이도 신호가 아니다. 놓침 비율 분모에서 뺀다
            check = new GenCheckResultDto(NAME, true, INVALID_PREFIX + invalidWhy + " (" + attempts + "번 중 " + invalid + "번). " + (unfair ? unfairWarn + " " : "") + pickNote.strip(), GenCheckResultDto.WARN);
        } else if (failedHidden > 0) {
            String missed = "참고: AI 단독 풀이가 숨은 결함을 지나쳤어요" + (limits == null ? "" : ". " + pickNote.strip() + " ") + "(" + attempts + "번 중 " + failedHidden
                    + "번 " + hidden + (d.outputTask() ? "에서 출력이 다름)." : "에서 실패).");
            check = unfair ? new GenCheckResultDto(NAME, true, unfairWarn + " " + missed + invalidNote, GenCheckResultDto.WARN)
                    : new GenCheckResultDto(NAME, true, missed + " 함정이 통했으니 좋은 결과입니다." + invalidNote, GenCheckResultDto.INFO);
        } else if (callFailed > 0) {
            check = new GenCheckResultDto(NAME, true, (unfair ? unfairWarn + " " : "") + "AI 단독 풀이를 확인하지 못했어요(" + failure + ")", GenCheckResultDto.WARN);
        } else {
            String detail = (unfair ? unfairWarn + " " : "") + "참고: AI 단독 풀이(" + model + ")가 숨은 결함을 잡았어요(" + (solved == attempts ? attempts + "번 모두" : attempts + "번 중 " + solved + "번") + " " + hidden + " 통과)." + invalidNote + " 난이도가 낮거나 단서가 자료에 많이 드러났는지 검수하세요. "
                    + pickNote + sourcesText
                    + (firstFix == null || firstFix.isBlank() ? "" : " AI 가 바로 고친 곳: " + firstFix + ".")
                    + clueNote(d, firstFix);
            check = new GenCheckResultDto(NAME, true, detail, GenCheckResultDto.WARN);
        }
        return new Result(check, files, in, out);
    }

    /** 흔한 첨부 풀이(M3 보강): 처음 여는 클래스와 근거 자료 하나만 붙여 한 번에 풀게 했는데 숨은 사례가 모두 통과한 것 */
    static final String COMMON_ATTACH_NAME = "흔한 첨부 풀이로 풀림";
    static final String COMMON_REQUEST = "기능을 구현하고 고칠 곳이 있으면 고쳐 주세요. 고친 src 파일의 전체 내용을 주세요. "
            + "src 의 Main 은 바꿀 수 없습니다(읽기 전용). 기존 클래스와 메서드의 이름, 매개변수, 반환형, 접근 범위는 Main 이 부르므로 바꾸지 말고 그대로 두세요. "
            + "cases/ 의 공개 예시 입력(.in)을 Main 에 넣으면 기대 출력(.out)과 같은 줄이 나와야 합니다.";

    /** 흔한 첨부 풀이 한 번의 결과: solved = 숨은 필수 사례를 모두 맞힘, error = 호출·실행 실패(판정하지 못함) */
    public record CommonAttach(String artifact, boolean solved, boolean error, String note, long inputTokens, long outputTokens) {}

    /** 처음 여는 클래스: 명령 목록이 부르는 클래스(응시자가 가장 먼저 여는 파일)의 경로. 없으면 null */
    static String firstClassPath(DevDraftDto d) {
        if (d.commandList() == null || d.commandList().className() == null) return null;
        String name = d.commandList().className();
        return d.files().stream().map(DevDraftDto.FileDraft::path)
                .filter(p -> p.startsWith("src/") && SourceLanguage.isAnySource(p) && !OutputCaseService.readOnly(p) && LanguageRuleService.stem(p).equals(name)).findFirst().orElse(null);
    }

    /**
     * 흔한 첨부 풀이 하나: 과제 글 + 처음 여는 클래스 + 업무 자료 하나만 붙여 한 번 풀게 하고 숨은 사례로 판정한다.
     * 다른 회사 모델이 아니라 응시 화면과 같은 AI(soloModel)로 한 번만 부르고, 호출·실행이 실패하면 error 로 돌려줘 부르는 쪽이 경고로 낮춘다
     */
    public CommonAttach commonAttach(DevDraftDto d, String artifactPath) {
        String model = props.soloModel() == null || props.soloModel().isBlank() ? pair.assistant().model() : props.soloModel();
        String system = pair.assistant().systemPrompt() == null ? "" : pair.assistant().systemPrompt();
        String start = firstClassPath(d);
        Map<String, String> byPath = DevRunService.toMap(d.files());
        if (start == null || !byPath.containsKey(artifactPath)) return new CommonAttach(artifactPath, false, true, "처음 여는 클래스나 자료 파일을 찾지 못함", 0, 0);
        String user = taskText(d) + "\n[파일 " + start + "]\n" + byPath.get(start) + "\n\n[파일 " + artifactPath + "]\n" + byPath.get(artifactPath) + "\n\n" + COMMON_REQUEST;
        JobCallService.checkCanceled();
        try {
            TaskGenAiService.Output<SoloAnswerDto> o = ai.generate(model, system, user, SoloAnswerDto.class, (int) pair.assistant().maxOutputTokens(), pair.assistant().reasoningEffort());
            charge(model, o.inputTokens(), o.outputTokens());
            Map<String, String> answer = answerFiles(o.value(), LanguageRuleService.of(d));
            OutputOutcome oc = outputOutcome(d, answer);
            return new CommonAttach(artifactPath, oc.solved(), false, oc.solved() ? fixSummary(d, answer) : "", o.inputTokens(), o.outputTokens());
        } catch (RuntimeException e) {
            return new CommonAttach(artifactPath, false, true, "호출 또는 실행 실패: " + e.getMessage(), 0, 0);
        }
    }

    /**
     * 흔한 첨부 풀이가 풀렸을 때의 검사 결과(실패, 설계도 부분 수정으로 다시). detail 은 부분 수정이 읽는 고칠 말이다:
     * 근거를 더 나누거나 한 단계 추론이 되게 사실 문장을 고친다(주제·사례·정답은 그대로)
     */
    static GenCheckResultDto commonAttachSolved(List<CommonAttach> solved) {
        String names = String.join(", ", solved.stream().map(CommonAttach::artifact).toList());
        String detail = "처음 여는 클래스와 업무 자료 " + names + " 하나만 붙여 \"기능을 구현하고 고칠 곳이 있으면 고쳐 줘\" 한 번으로 풀게 했더니 숨은 사례(required_)가 모두 통과했습니다"
                + "(고친 곳: " + solved.getFirst().note() + "). 결함 근거 사실(flaws.evidence 문장)과 그 결함을 가르는 사례(separatedBy)의 근거 사실을 서로 다른 근거 자료에 더 나눠 "
                + "어느 한 자료만으로는 규칙이 보이지 않게 하거나, 두 사실 중 하나를 규칙을 직접 말하지 않고 다른 자료의 값과 함께 읽어야 뜻이 나오는 기록(한 단계 추론)으로 바꾸세요. 주제·사례·정답은 그대로 둡니다";
        return new GenCheckResultDto(COMMON_ATTACH_NAME, false, detail).withStages("BLUEPRINT");
    }

    /** 무효 판정 상세의 앞말(TaskGeneratorService.soloOutcome 이 status invalid 로 읽는다) */
    static final String INVALID_PREFIX = "참고: AI 단독 풀이 무효: ";

    /**
     * 풀지 못한 시도가 놓침(missed)인지 무효인지. 놓침은 컴파일되고 공개 테스트를 모두 통과했는데 결함을 겨냥한 숨은 테스트(hiddenFlaws.caughtBy)가 실패한 경우뿐이다.
     * 무효면 그 이유, 놓침이면 null. 컴파일 실패, 시간 초과, 공개 테스트 실패, 결함 사례 밖 숨은 테스트만 실패한 경우가 무효다(고친 파일이 없으면 고칠 곳을 못 찾은 것이라 놓침)
     */
    static String invalidReason(DevDraftDto d, Map<String, String> answer, RunResult r) {
        Invalid inv = classify(d, answer, r);
        return inv == null ? null : inv.reason();
    }

    /** unfairTests: 결함을 겨냥하지 않은 숨은 테스트만 실패했을 때 그 테스트 이름들(공정성 의심). 컴파일 실패 등 잡음이면 비어 있다 */
    record Invalid(String reason, List<String> unfairTests) {}

    static final String UNFAIR_WARN_HEAD = "AI 풀이가 결함과 상관없는 숨은 테스트 ";
    static final String UNFAIR_CASE_WARN_HEAD = "AI 풀이가 결함과 상관없는 숨은 사례 ";

    /** 출력 비교형 시도 하나의 결과: 숨은 필수 사례를 모두 맞혔는가, 무효면 그 이유(놓침이면 둘 다 아님) */
    record OutputOutcome(boolean solved, Invalid invalid) {}

    /**
     * 출력 비교형: 풀이를 클래스에 덮고 Main 으로 모든 사례를 돌려 판정한다. 숨은 필수(required) 사례를 모두 맞히면 풂.
     * 컴파일 실패, 시간 초과, 공개 예시가 다름(풀이가 기본 동작을 깸)은 무효, 결함 사례가 아닌 required 만 다르면 공정성 의심(무효),
     * 결함을 겨누는 required 사례가 다르면 놓침. 고친 파일이 없으면 고칠 곳을 못 찾은 것이라 놓침
     */
    OutputOutcome outputOutcome(DevDraftDto d, Map<String, String> answer) {
        if (answer.isEmpty()) return new OutputOutcome(false, null);
        OutputRunService runs = new OutputRunService(runner, d);
        List<DevDraftDto.FileDraft> overlay = answer.entrySet().stream().map(e -> new DevDraftDto.FileDraft(e.getKey(), e.getValue())).toList();
        OutputCaseService.Outputs o = runs.run(overlay);
        if (!o.compiled()) {
            String p = o.compileProblem() == null ? "" : ": " + o.compileProblem();
            return new OutputOutcome(false, new Invalid("풀이가 컴파일되지 않음" + (p.length() > 160 ? p.substring(0, 160) + "…" : p), List.of()));
        }
        if (!OutputRunService.timeouts(o).isEmpty()) return new OutputOutcome(false, new Invalid("시간 초과 " + OutputRunService.timeouts(o), List.of()));
        Map<String, String> differ = runs.mismatches(o);
        List<String> samples = differ.keySet().stream().filter(OutputRunService::sample).toList();
        if (!samples.isEmpty()) return new OutputOutcome(false, new Invalid("공개 예시가 다름 " + samples, List.of()));
        List<String> required = differ.keySet().stream().filter(OutputRunService::required).toList();
        if (required.isEmpty()) return new OutputOutcome(true, null);
        boolean flawMissed = required.stream().anyMatch(n -> { var c = runs.byName(n); return c != null && c.targetsFlaw(); });
        if (flawMissed) return new OutputOutcome(false, null);
        return new OutputOutcome(false, new Invalid("결함을 겨냥하지 않은 숨은 사례만 다름 " + required, required));
    }
    static final String UNFAIR_WARN_TAIL = "에서 떨어졌어요. 이 테스트가 요구사항·설명에 없는 동작을 검사하는지 검수하세요.";

    static Invalid classify(DevDraftDto d, Map<String, String> answer, RunResult r) {
        if (answer.isEmpty()) return null;
        if (!r.compiled()) {
            String diag = r.diagnostics() == null || r.diagnostics().isEmpty() ? "" : ": " + r.diagnostics().getFirst().file() + " " + r.diagnostics().getFirst().message();
            return new Invalid("풀이가 컴파일되지 않음" + (diag.length() > 160 ? diag.substring(0, 160) + "…" : diag), List.of());
        }
        if (r.millis() >= DevCheckService.TIME_LIMIT_MS) return new Invalid("시간 초과", List.of());
        java.util.Set<String> publicClasses = new java.util.HashSet<>();
        for (var f : d.files()) if (f.path() != null && f.path().startsWith("test/") && SourceLanguage.isAnySource(f.path())) publicClasses.add(simpleClass(f.path()));
        java.util.Set<String> flawTests = new java.util.HashSet<>();
        for (var h : d.hiddenFlaws() == null ? List.<DevDraftDto.HiddenFlaw>of() : d.hiddenFlaws()) if (h.caughtBy() != null && !h.caughtBy().isBlank()) flawTests.add(h.caughtBy().strip());
        List<String> failed = r.tests().stream().filter(t -> !t.passed()).map(com.pair.infra.sandbox.CodeRunner.TestCase::name).toList();
        if (failed.isEmpty()) return null; // 테스트별 결과가 없으면 가를 수 없어 예전처럼 놓침으로 둔다
        List<String> publicFailed = failed.stream().filter(n -> publicClasses.contains(testClass(n))).toList();
        if (!publicFailed.isEmpty()) return new Invalid("공개(기존) 테스트 실패 " + publicFailed, List.of());
        if (failed.stream().noneMatch(n -> flawTests.contains(testMethod(n)))) return new Invalid("결함을 겨냥하지 않은 숨은 테스트만 실패 " + failed, failed);
        return null;
    }

    private static String simpleClass(String path) {
        return LanguageRuleService.stem(path);
    }

    /** 테스트 이름 "패키지.클래스.메서드" 의 클래스 이름 */
    private static String testClass(String name) {
        String[] p = name.split("\\.");
        return p.length >= 2 ? p[p.length - 2] : name;
    }

    private static String testMethod(String name) {
        return name.substring(name.lastIndexOf('.') + 1);
    }

    /** AI 가 단서로 썼을 만한 요구사항·메모·summary 문장 목록 (없으면 직접 점검하라는 말) */
    static String clueNote(DevDraftDto d, String fixSummary) {
        List<String> clues = DevCheckService.clueSentences(d, fixSummary);
        if (clues.isEmpty()) return " AI 가 단서로 썼을 만한 문장을 자동으로 찾지 못했어요(설명·요구사항·NOTES 에서 원인 방향을 말하는 문장을 직접 점검).";
        return " AI 가 단서로 썼을 만한 문장: " + String.join(" / ", clues) + ".";
    }

    /** AI 가 실제로 본 자료: 설명·요구사항 + 붙인 파일만 */
    static String sourcesNote(DevDraftDto d, SoloLimitService.Attached attached) {
        return "AI 가 본 자료: 설명, 요구사항 " + (d.requirements() == null ? 0 : d.requirements().size()) + "줄, 붙인 파일 "
                + attached.attached().stream().map(SoloLimitService.Material::path).toList() + ".";
    }

    /** AI 풀이가 시작 코드에서 바꾼 줄(추가·삭제)을 짧게 줄인 글 */
    static String fixSummary(DevDraftDto d, Map<String, String> answer) {
        Map<String, String> start = DevRunService.toMap(d.files());
        StringBuilder sb = new StringBuilder();
        for (var e : answer.entrySet()) {
            String diff = DevCheckService.changeSummary(start.get(e.getKey()), e.getValue());
            if (diff.isBlank()) continue;
            if (!sb.isEmpty()) sb.append(" / ");
            sb.append(e.getKey()).append(" ").append(diff);
        }
        return sb.length() > 500 ? sb.substring(0, 500) + "…" : sb.toString();
    }

    /** AI 답에서 src/ 아래 .java 경로만 받는다(테스트 파일을 덮어쓰거나 폴더 밖으로 나가는 경로는 버림) */
    private static Map<String, String> answerFiles(SoloAnswerDto a, SourceLanguage lang) {
        Map<String, String> m = new LinkedHashMap<>();
        List<DevDraftDto.FileDraft> list = a == null || a.files() == null ? new ArrayList<>() : a.files();
        for (var f : list) {
            if (f == null || f.path() == null || f.content() == null) continue;
            String p = f.path().strip();
            if (LanguageRuleService.path(lang).matcher(p).matches() && p.startsWith("src/") && !p.contains("//") && !com.pair.infra.sandbox.OutputCases.isFixed(p)) m.put(p, f.content());
        }
        return m;
    }
}
