package com.pair.domain.taskgen.service;

import static com.pair.domain.taskgen.service.GenTextService.nz;
import com.pair.domain.taskgen.dto.AltSolutionDto;
import com.pair.domain.taskgen.dto.BizDraftDto;
import com.pair.domain.taskgen.dto.BlueprintDto;
import com.pair.domain.taskgen.dto.DevDraftDto;
import com.pair.domain.taskgen.dto.GenCheckResultDto;
import com.pair.domain.taskgen.dto.ReviewResultDto;
import com.pair.domain.taskgen.dto.ReviewResultDto.Violation;
import com.pair.domain.taskgen.dto.TaskGenRequest;
import com.pair.domain.taskgen.service.TaskPipelineService.Stage;
import java.util.List;
import java.util.Set;

/**
 * 품질 게이트 검사(AI)의 모델 호출과 입력 만들기(설계 4장).
 * 점검마다 필요한 입력만 받고 질문 하나만 한다.
 */
final class TaskReviewService {

    /** 점검 목록. ids: 이 점검이 낼 수 있는 항목 번호. gate 는 실패하면 단계를 다시 돌리는 품질 게이트, 아니면 경고만 */
    enum Check {
        LEAK("leak-dev", true, true, Set.of("M5"), true),
        BACKING("backing", true, false, Set.of("M2"), true),
        ANSWER_KEY("answer-key", false, true, Set.of("M2"), true),
        ALT("alt-solution", true, false, Set.of("M2"), true),
        CONSISTENCY("consistency", true, true, Set.of("C1", "C2", "C3", "S1"), false),
        FILLER("filler-leak", true, true, Set.of("M6", "M5"), true),
        BLUEPRINT("blueprint-leak", true, true, Set.of("M5", "M4", "M2"), true);

        final String resource;
        final boolean dev, biz, gate;
        final Set<String> ids;

        Check(String resource, boolean dev, boolean biz, Set<String> ids, boolean gate) {
            this.resource = resource;
            this.dev = dev;
            this.biz = biz;
            this.ids = ids;
            this.gate = gate;
        }

    }

    /**
     * 13차: 일관성 점검(C2)이 함정 근거 문장(flaws.evidence)을 CSV 와 맞추라고 지적하면 버린다(고치면 함정이 사라진다).
     * 지적한 글(quote)과 근거 문장이 서로 포함하면 같은 문장으로 본다
     */
    static List<Violation> withoutFlawEvidence(List<Violation> violations, BlueprintDto bp) {
        if (violations == null || bp == null || nz(bp.flaws()).isEmpty()) return violations;
        List<String> evidences = nz(bp.flaws()).stream().map(f -> GenTextService.norm(f.evidence())).filter(e -> e.length() >= 8).toList();
        if (evidences.isEmpty()) return violations;
        return violations.stream().filter(v -> {
            String q = GenTextService.norm(v.quote());
            return !"C2".equals(v.item()) || q.length() < 8 || evidences.stream().noneMatch(e -> e.contains(q) || q.contains(e));
        }).toList();
    }

    /** 품질 게이트 하나: 결과에 붙는 이름, 점검, 부르는 단계(모델). 답 노출은 두 모델이 따로 본다 */
    record Gate(String name, Check check, Stage stage) {}

    /** 테스트 근거 점검 품질 게이트(출력 비교형은 사례 단계 직후에 단계 안에서도 부른다) */
    static final Gate BACKING_GATE = new Gate(TaskPipelineService.BACKING_GATE, Check.BACKING, Stage.REVIEW);

    static List<Gate> gates(boolean dev) {
        return dev
                ? List.of(new Gate(TaskPipelineService.LEAK_A_GATE, Check.LEAK, Stage.REVIEW), new Gate(TaskPipelineService.LEAK_B_GATE, Check.LEAK, Stage.REVIEW2),
                        new Gate(TaskPipelineService.FILLER_GATE, Check.FILLER, Stage.FILLER_REVIEW),
                        BACKING_GATE, new Gate(TaskPipelineService.ALT_GATE, Check.ALT, Stage.REVIEW))
                : List.of(new Gate(TaskPipelineService.LEAK_A_GATE, Check.LEAK, Stage.REVIEW), new Gate(TaskPipelineService.LEAK_B_GATE, Check.LEAK, Stage.REVIEW2),
                        new Gate(TaskPipelineService.FILLER_GATE, Check.FILLER, Stage.FILLER_REVIEW),
                        new Gate(TaskPipelineService.KEY_GATE, Check.ANSWER_KEY, Stage.REVIEW));
    }

    /** 점검 하나의 결과. dropped 는 맡은 항목이 아니라 버린 위반 수 */
    record Findings(Check check, List<Violation> violations, int dropped) {}

    private static final String OUTPUT = """

            출력: violations 목록(item, quote, location, fix, stage). quote 는 과제에서 그대로 복사한 글, fix 는 고칠 방향 한두 문장. 위반이 없으면 빈 목록. fix 와 설명은 반드시 한국어로만 쓴다(중국어, 영어 문장 금지).
            stage 는 정답 키·테스트 근거 점검에서만 채운다(다른 점검은 빈 값): 고치려면 어느 단계가 필요한지. WRITING(응시자 자료에 사실·예를 더하면 됨), BLUEPRINT(사례 자체가 자료와 안 맞아 사례를 바꾸거나 빼야 함), ANSWER(테스트나 정답 키가 잘못 쓰임), QUESTIONS(문항 글·보기 문제). 모르면 빈 값.
            """;

    /** 테스트 근거 입력에 설계도 사례(cases)가 있을 때만 붙는 머리글 */
    static final String CASES_MARK = "[사례별 근거와 테스트]";
    /** 출력 비교형 개발 과제 입력의 첫 줄 머리(점검 프롬프트를 출력 비교형 것으로 고른다) */
    static final String OUTPUT_MODE = "직군: DEV, 출제 방식: 출력 비교형";
    /** 출력 비교형 근거 점검 입력의 사례 머리글 */
    static final String OUTPUT_CASES_MARK = "[사례별 근거와 입력·기대 출력]";

    private final StageCallService calls;

    TaskReviewService(StageCallService calls) {
        this.calls = calls;
    }

    Findings run(Check check, Stage stage, String input) {
        ReviewResultDto r = calls.call(stage, check.name(), systemFor(check, input), input, ReviewResultDto.class);
        return keep(check, input.startsWith("직군: BIZ"), r);
    }

    /** 점검 프롬프트(system). 테스트 근거: 설계도 사례가 있으면 사례별 점검 프롬프트, 없으면 단정별 점검 프롬프트(사례 없는 과제에서 오탐이 많았다) */
    static String systemFor(Check check, String input) {
        boolean biz = input.startsWith("직군: BIZ");
        String resource = input.startsWith(OUTPUT_MODE) ? outputResource(check)
                : check == Check.BACKING && input.contains(CASES_MARK) ? "backing-cases"
                : check == Check.LEAK && biz ? "leak-biz" // 답 노출은 직군별 프롬프트(BIZ 만 바꿀 때 DEV 가 흔들리지 않게)
                : check.resource;
        return TaskPromptService.check(resource) + OUTPUT;
    }

    /** 모델이 낸 위반 중 이 점검이 맡은 항목만 남긴다 */
    static Findings keep(Check check, boolean biz, ReviewResultDto r) {
        List<Violation> kept = nz(r.violations()).stream().filter(v -> v != null && v.item() != null && (isQ(v) || check.ids.contains(v.item().strip().toUpperCase())))
                .filter(v -> !(check == Check.LEAK && biz && recordedDefinition(v)))
                .filter(v -> !(check == Check.LEAK && biz && onChoice(v)))
                .filter(v -> !selfDenied(v)).toList();
        return new Findings(check, kept, nz(r.violations()).size() - kept.size());
    }

    /** 출력 비교형 과제의 점검 프롬프트: 숨은 테스트 대신 숨은 사례의 입력과 기대 출력을 본다. 일관성·관련 적은 자료 점검은 공용 */
    static String outputResource(Check check) {
        return switch (check) {
            case LEAK -> "leak-dev-output";
            case BACKING -> "backing-output";
            case ALT -> "alt-solution-output";
            case BLUEPRINT -> "blueprint-leak-output";
            default -> check.resource;
        };
    }

    private static final java.util.regex.Pattern NOT_VIOLATION = java.util.regex.Pattern.compile("위반(이|은)?\\s*(아닙니다|아니다|아님|아니므로)|해당(하지\\s*않(음|습니다|으므로)|\\s*없(음|습니다))|문제(가)?\\s*없(음|습니다|으므로)|수정\\s*(은\\s*)?(불필요|필요\\s*없|이\\s*필요하지\\s*않)");

    /** BIZ 객관식 보기 위치의 위반인가. 보기는 설계도 보기 후보를 코드가 그대로 넣어(정답 보기에 정답 값이 있는 게 당연) 문항 글을 다시 써도 안 바뀐다 */
    static boolean onChoice(Violation v) {
        String loc = v.location() == null ? "" : v.location().toLowerCase();
        return loc.contains("보기") || loc.startsWith("choice");
    }

    /** 검수 모델이 이유 칸에 위반이 아니라고 스스로 적은 항목(개발, 비개발 모두 거른다) */
    static boolean selfDenied(Violation v) {
        return v.fix() != null && NOT_VIOLATION.matcher(v.fix()).find();
    }

    private static final java.util.regex.Pattern RECORD_TONE = java.util.regex.Pattern.compile("(적혀|기재|기록|작성되|답변했|남아|표시되|명시되)[가-힣 ]{0,12}[.。]? *$");
    private static final java.util.regex.Pattern INSTRUCTION = java.util.regex.Pattern.compile(
            "해야|하세요|해 주|해주|할 것|말 것|빼서|나눠|곱해|더해|먼저|한 뒤|한 다음|하지 않|확인해|대조해|계산한다|구한다|가정할|기준으로 구");

    /**
     * BIZ 답 노출(M5) 위반이 자료(문서·CSV) 속 회사 정의 기록 한 문장이면 true(좋은_과제_기준 3장: 회사 정의를 기록 말투로 한 번 쓰는 건 된다).
     * 기록 말투로 끝나고 지시·계산 절차 말이 없고 한 문장 길이이며 자료 위치일 때만 본다. 설명·요구사항·문항·후속 질문 위치는 그대로 둔다
     */
    static boolean recordedDefinition(Violation v) {
        String loc = v.location() == null ? "" : v.location();
        String q = v.quote() == null ? "" : v.quote().strip();
        boolean material = (loc.contains("자료/") || loc.contains("문서") || loc.toLowerCase().contains("csv") || loc.toLowerCase().contains(".pdf") || loc.toLowerCase().contains(".md"))
                && !loc.contains("설명") && !loc.contains("요구사항") && !loc.contains("문항") && !loc.contains("후속");
        if (!material || q.isEmpty() || q.length() > 200) return false;
        return RECORD_TONE.matcher(q).find() && !INSTRUCTION.matcher(q).find();
    }

    /** 설계도를 만든 직후 부르는 싼 점검: 응시자 글에 그대로 들어갈 문장이 규칙·절차를 말하거나 판단 지점을 한 선택으로 못 박는지. 고쳐야 할 점을 글로 돌려준다 */
    List<String> blueprintProblems(BlueprintDto bp) {
        StringBuilder sb = new StringBuilder("[숨은 결함(출제자만 아는 정보)]\n").append(flaws(bp)).append("[응시자 글에 그대로 들어갈 사실]\n");
        nz(bp.facts()).forEach(f -> sb.append("- ").append(f.text()).append('\n'));
        sb.append("[판단 지점]\n");
        nz(bp.judgments()).forEach(j -> {
            sb.append("- 질문: ").append(j.question()).append(" | 근거: ").append(j.basis()).append('\n');
            j.options().forEach(o -> sb.append("  선택지: ").append(o.text()).append(" | 근거 문장: ").append(o.fact()).append('\n'));
        });
        sb.append("[예(입력은 숨은 테스트용 호출이고, 요구사항에는 | 뒤의 표 줄로 들어감)]\n");
        if (bp.exampleNote() != null && !bp.exampleNote().isBlank()) sb.append("- ").append(ExampleLineService.NOTE).append(' ').append(bp.exampleNote()).append('\n');
        nz(bp.exampleSetups()).forEach(s -> sb.append("- ").append(ExampleLineService.setupLine(s)).append('\n'));
        bp.examples().forEach(e -> sb.append("- ").append(e.input()).append(" → ").append(e.expected()).append(" | ")
                .append(ExampleLineService.shown(bp, e) ? ExampleLineService.line(e) : "(기존 메서드: 요구사항에 안 나옴, 공개 테스트만)").append('\n'));
        sb.append("[숨은 테스트·문항 사례]\n");
        bp.cases().forEach(c -> sb.append("- ").append(c.name()).append(" | ").append(c.situation()).append(" → ").append(c.expected()).append(" | 근거: ").append(c.basis()).append('\n'));
        return run(Check.BLUEPRINT, Stage.REVIEW, sb.toString()).violations().stream().filter(Violation::mustFix)
                .map(v -> v.item() + " [" + v.location() + "] " + v.quote() + " → " + v.fix()).toList();
    }

    /**
     * 출력 비교형 설계도의 조기 점검: 숨은 사례와 함께 공개 예시(sample, 응시자에게 입력과 출력이 그대로 보임) 계획을 준다.
     * 테스트형의 예(요구사항 줄) 칸은 없다
     */
    List<String> outputBlueprintProblems(BlueprintDto bp, List<com.pair.domain.taskgen.dto.DevOutputBlueprintDto.CasePlan> samples) {
        StringBuilder sb = new StringBuilder(OUTPUT_MODE).append('\n').append("[숨은 결함(출제자만 아는 정보, 근거 문장과 함정에 빠진 기대 오답 포함)]\n").append(flawsDetailed(bp)).append("[응시자 글에 그대로 들어갈 사실]\n");
        nz(bp.facts()).forEach(f -> sb.append("- ").append(f.text()).append('\n'));
        sb.append("[판단 지점]\n");
        nz(bp.judgments()).forEach(j -> {
            sb.append("- 질문: ").append(j.question()).append(" | 근거: ").append(j.basis()).append('\n');
            j.options().forEach(o -> sb.append("  선택지: ").append(o.text()).append(" | 근거 문장: ").append(o.fact()).append('\n'));
        });
        sb.append("[공개 예시 사례(응시자에게 입력과 출력이 그대로 보임)]\n");
        samples.forEach(c -> sb.append("- ").append(c.name()).append(" | ").append(c.situation()).append(" → ").append(c.expected()).append('\n'));
        sb.append("[숨은 사례]\n");
        bp.cases().forEach(c -> sb.append("- ").append(c.name()).append(" | ").append(c.situation()).append(" → ").append(c.expected()).append(" | 근거: ").append(c.basis()).append('\n'));
        EarlySplit split = earlySplit(run(Check.BLUEPRINT, Stage.REVIEW, sb.toString()).violations());
        earlyWarnings.addAll(split.warnings());
        return split.problems();
    }

    /** 조기 점검 결과를 고칠 문제와 경고로 나눈 것 */
    record EarlySplit(List<String> problems, List<String> warnings) {}

    /**
     * 설계도 조기 점검의 M2(근거 문장이 정답 규칙과 오답을 가르는가)는 설계도의 어림 기대 값으로 보는 판정이라 실제 출력과 어긋난다(실제 출력으로 하는 근거 점검이 마지막).
     * 그래서 고칠 문제로 돌려주지 않고 경고로만 남긴다. M5(답 노출)와 M4(판단 지점이 못 박힘)는 그대로 고칠 문제
     */
    static EarlySplit earlySplit(List<Violation> violations) {
        List<String> problems = new java.util.ArrayList<>();
        List<String> warnings = new java.util.ArrayList<>();
        for (Violation v : violations) {
            if (!v.mustFix()) continue;
            String text = v.item() + " [" + v.location() + "] " + v.quote() + " → " + v.fix();
            if (v.item() != null && v.item().strip().equalsIgnoreCase("M2")) warnings.add(text);
            else problems.add(text);
        }
        return new EarlySplit(problems, warnings);
    }

    private final List<String> earlyWarnings = new java.util.ArrayList<>();

    /** 이 점검이 경고로만 낮춘 M2 지적들 */
    List<String> earlyWarnings() {
        return List.copyOf(earlyWarnings);
    }

    /** ALT 점검: 검수자가 다른 풀이를 쓴다(실행은 호출하는 쪽이 한다) */
    List<DevDraftDto.FileDraft> alternative(String input) {
        String resource = input.startsWith(OUTPUT_MODE) ? outputResource(Check.ALT) : Check.ALT.resource;
        AltSolutionDto r = calls.call(Stage.REVIEW, Check.ALT.name(), TaskPromptService.check(resource), input, AltSolutionDto.class);
        return nz(r.files());
    }

    /** 품질 게이트 결과: 꼭 고칠 위반(M·C)이 있으면 실패, 없으면 통과. 위반 글에는 위치가 들어 있어 어느 단계 탓인지 가를 수 있다 */
    static GenCheckResultDto result(Gate g, List<Violation> violations) {
        List<Violation> must = violations.stream().filter(Violation::mustFix).toList();
        if (must.isEmpty()) return new GenCheckResultDto(g.name(), true, "위반 없음");
        return new GenCheckResultDto(g.name(), false, describe(must));
    }

    static String describe(List<Violation> vs) {
        StringBuilder sb = new StringBuilder();
        for (var v : vs) {
            if (!sb.isEmpty()) sb.append(" / ");
            sb.append(v.item()).append(" [").append(v.location()).append("] ").append(v.quote()).append(" → ").append(v.fix());
            if (v.stage() != null && v.stage().strip().toUpperCase().matches("WRITING|BLUEPRINT|ANSWER|QUESTIONS|CODE|CASES")) sb.append(" [단계:").append(v.stage().strip().toUpperCase()).append(']');
        }
        return sb.toString();
    }

    private static boolean isQ(Violation v) {
        return !v.mustFix();
    }

    /** check 가 이 직군에 안 맞으면 null */
    static String devInput(Check check, TaskGenRequest form, BlueprintDto bp, DevDraftDto d) {
        if (!check.dev) return null;
        if (d.outputTask()) return outputDevInput(check, form, bp, d);
        StringBuilder sb = new StringBuilder("직군: DEV, 제한 시간: ").append(form.minutes()).append("분\n");
        switch (check) {
            case LEAK -> sb.append("[숨은 결함(출제자만 아는 정보)]\n").append(flaws(bp)).append(visibleDev(d));
            case BACKING -> {
                // 사례마다 한 묶음: 기대 결과, 그것을 정한다는 근거 문장, 그 사례의 테스트 본문. 질문은 "이 문장이 이 사례의 기대 결과를 실제로 정하는가"
                if (bp != null && bp.cases() != null && !bp.cases().isEmpty()) {
                    var bodies = GenTextService.testBodies(d.hiddenTests());
                    sb.append(CASES_MARK).append('\n');
                    for (var c : bp.cases()) {
                        sb.append("사례 ").append(c.name()).append(" | 기대 결과: ").append(c.expected()).append(" | 근거 문장: ").append(c.basis())
                                .append(" | 근거 종류: ").append(basisKind(bp, c)).append('\n')
                                .append("  테스트 본문:\n").append(bodies.getOrDefault(c.name(), "(이 이름의 테스트 없음)")).append('\n');
                    }
                } else { // 사례가 없으면(이미 만든 과제를 평가할 때) 숨은 테스트 전체를 주고 단정별로만 본다
                    nz(d.hiddenTests()).forEach(f -> sb.append("\n[숨은 테스트 ").append(f.path()).append("]\n").append(f.content()).append('\n'));
                }
                sb.append(visibleDev(d));
            }
            case CONSISTENCY -> {
                if (bp != null) sb.append("[상황] ").append(bp.scenario()).append('\n').append(intended(bp));
                sb.append(visibleDev(d));
            }
            case ALT -> {
                sb.append("[설계도 사례(cases)]\n").append(StageCallService.json(bp == null ? List.of() : bp.cases())).append('\n').append(visibleDev(d));
                nz(d.solution()).forEach(f -> sb.append("\n[공식 정답 풀이 ").append(f.path()).append("]\n").append(f.content()).append('\n'));
            }
            default -> {
                return null;
            }
        }
        return sb.toString();
    }

    /**
     * 출력 비교형 개발 과제의 점검 입력: 숨은 테스트 대신 숨은 사례(입력과 정답으로 만든 기대 출력). 첫 줄 OUTPUT_MODE 로 출력 비교형 프롬프트를 고른다.
     * 보이는 파일에는 서버가 만든 Main, 공개 예시(cases/sample_N), 빈 my_1.in 이 들어 있다
     */
    static String outputDevInput(Check check, TaskGenRequest form, BlueprintDto bp, DevDraftDto d) {
        StringBuilder sb = new StringBuilder(OUTPUT_MODE).append(", 제한 시간: ").append(form.minutes()).append("분\n");
        switch (check) {
            case LEAK -> sb.append("[숨은 결함(출제자만 아는 정보)]\n").append(flaws(bp)).append(visibleDev(d));
            case BACKING -> {
                var bodies = OutputCaseService.caseBodies(d.cases());
                sb.append(OUTPUT_CASES_MARK).append('\n');
                if (bp != null && bp.cases() != null && !bp.cases().isEmpty()) {
                    // 근거는 사례 단계 끝에서 실제 출력을 보고 고른 것(사례 목록의 basis)을 먼저 쓴다. 설계도의 계획 기대 결과는 모델 어림이라 보이지 않고, 기대 출력은 사례 본문에 있다
                    java.util.Map<String, String> chosen = new java.util.HashMap<>();
                    nz(d.cases()).stream().filter(c -> c.basis() != null && !c.basis().isBlank()).forEach(c -> chosen.put(c.name(), c.basis()));
                    for (var c : bp.cases()) {
                        sb.append("사례 ").append(c.name()).append(" | 근거 문장: ").append(chosen.getOrDefault(c.name(), c.basis())).append('\n')
                                .append(bodies.getOrDefault(c.name(), "(이 이름의 사례 없음)")).append('\n');
                    }
                } else { // 설계도가 없으면(이미 만든 과제) 숨은 사례 전체
                    nz(d.cases()).stream().filter(c -> !c.sample()).forEach(c -> sb.append("사례 ").append(c.name()).append('\n').append(bodies.getOrDefault(c.name(), "")).append('\n'));
                }
                sb.append(visibleDev(d));
            }
            case CONSISTENCY -> {
                if (bp != null) sb.append("[상황] ").append(bp.scenario()).append('\n').append(intended(bp));
                sb.append(visibleDev(d));
            }
            case ALT -> {
                sb.append("[숨은 사례(입력과 기대 출력)]\n");
                OutputCaseService.caseBodies(nz(d.cases()).stream().filter(c -> !c.sample()).toList()).forEach((name, body) -> sb.append("사례 ").append(name).append('\n').append(body).append('\n'));
                sb.append(visibleDev(d));
                nz(d.solution()).forEach(f -> sb.append("\n[공식 정답 풀이 ").append(f.path()).append("]\n").append(f.content()).append('\n'));
            }
            default -> {
                return null;
            }
        }
        return sb.toString();
    }

    static String bizInput(Check check, TaskGenRequest form, BlueprintDto bp, BizDraftDto d) {
        if (!check.biz) return null;
        d = FillerService.withoutFillers(d, bp);
        StringBuilder sb = new StringBuilder("직군: BIZ, 제한 시간: ").append(form.minutes()).append("분\n");
        switch (check) {
            case LEAK -> {
                sb.append("[숨은 결함(출제자만 아는 정보)]\n").append(flaws(bp));
                if (bp != null && bp.conclusion() != null) sb.append("정답 결론: ").append(bp.conclusion().correct()).append(" / 함정에 빠진 결론: ").append(bp.conclusion().wrong()).append('\n');
                sb.append(intendedFacts(bp));
                sb.append(visibleBiz(d, true)).append(answers(d));
            }
            case ANSWER_KEY -> {
                sb.append("[함정(설계도, 출제자만 아는 정보. 아래 \"함정 예외\" 참고)]\n").append(flawsDetailed(bp));
                if (bp != null) {
                    List<String> settled = BizFairnessService.settledFlaws(bp, d.documents());
                    if (!settled.isEmpty()) sb.append("[지난 값으로 규칙이 정해진 함정]\n").append(String.join("\n", settled)).append('\n');
                }
                sb.append("[판단 지점(설계도)]\n").append(StageCallService.json(bp == null ? List.of() : bp.judgments())).append('\n');
                sb.append("[설계도 사례(기대 결과)]\n").append(StageCallService.json(bp == null ? List.of() : bp.cases())).append('\n');
                sb.append(questions(d, true));
                sb.append("\n[응시자 자료(문서·CSV)]\n").append(visibleBiz(d, false));
            }
            case CONSISTENCY -> {
                if (bp != null) sb.append("[상황] ").append(bp.scenario()).append('\n').append(intended(bp));
                sb.append(visibleBiz(d, false));
            }
            default -> {
                return null;
            }
        }
        return sb.toString();
    }

    /**
     * 관련 적은 자료 점검의 입력(E6·M6): 출제자만 아는 정보(결함, 사례 기대 결과, 정답 결론, 판단 지점)와 관련 적은 자료 글.
     * 관련 적은 자료가 없으면 null(점검하지 않음)
     */
    static String fillerInput(BlueprintDto bp, java.util.Map<String, String> fillerTexts) {
        if (bp == null || fillerTexts == null || fillerTexts.isEmpty()) return null;
        StringBuilder sb = new StringBuilder("[숨은 결함(출제자만 아는 정보)]\n").append(flaws(bp));
        for (var f : nz(bp.flaws())) sb.append("  결함 근거 문장: ").append(f.evidence()).append('\n');
        if (bp.conclusion() != null) sb.append("정답 결론: ").append(bp.conclusion().correct()).append(" / 함정에 빠진 결론: ").append(bp.conclusion().wrong()).append('\n');
        sb.append("[사례 기대 결과(출제자만 아는 정보)]\n");
        for (var cs : nz(bp.cases())) sb.append("- ").append(cs.name()).append(" | ").append(cs.situation()).append(" → ").append(cs.expected()).append('\n');
        sb.append("[판단 지점과 선택지 근거]\n");
        for (var j : nz(bp.judgments())) {
            sb.append("- ").append(j.question()).append('\n');
            for (var o : nz(j.options())) sb.append("  선택지: ").append(o.text()).append(" | 근거: ").append(o.fact()).append('\n');
        }
        sb.append("[관련 적은 자료]\n");
        fillerTexts.forEach((path, text) -> sb.append("\n[파일 ").append(path).append("]\n").append(text).append('\n'));
        return sb.toString();
    }

    /** 사례의 근거 문장이 요구사항 예(입력 → 기대 출력)이면 "예", 아니면 "사실" */
    static String basisKind(BlueprintDto bp, BlueprintDto.Case c) {
        var e = ExampleLineService.basisExample(bp, c);
        if (e == null) return "사실";
        return ExampleLineService.shown(bp, e) ? "예(요구사항 줄: " + ExampleLineService.line(e) + ")" : "예(기존 메서드라 요구사항에 안 나오고 공개 테스트에만 있음)";
    }

    /**
     * 함정을 근거 문장과 기대 오답까지 적은 것(일관성·정답 키 점검용). 함정 때문에 생기는 숫자·표기 차이를 자료 불일치로 보거나
     * 함정 근거가 간접 근거뿐이라고 결함으로 보는 오탐을 막는다
     */
    static String flawsDetailed(BlueprintDto bp) {
        if (bp == null) return "";
        StringBuilder sb = new StringBuilder();
        for (var f : bp.flaws()) {
            sb.append("- ").append(f.what()).append(" (위치: ").append(f.where()).append(')');
            if (f.evidence() != null && !f.evidence().isBlank()) sb.append(" | 근거 문장: ").append(f.evidence());
            if (f.wrongAnswer() != null && !f.wrongAnswer().isBlank()) sb.append(" | 함정에 빠진 기대 오답: ").append(f.wrongAnswer());
            if (f.caughtBy() != null && !f.caughtBy().isBlank()) sb.append(" | 확인 문항: ").append(f.caughtBy());
            sb.append('\n');
        }
        return sb.toString();
    }

    private static String flaws(BlueprintDto bp) {
        if (bp == null) return "";
        StringBuilder sb = new StringBuilder();
        for (var f : bp.flaws()) sb.append("- ").append(f.what()).append(" (위치: ").append(f.where()).append(")\n");
        return sb.toString();
    }

    /**
     * 답 노출 점검용(BIZ): 설계도가 결함 근거·판단 근거로 자료에 일부러 넣은 사실 문장. 이 문장이 자료에 그대로 있는 것은 위반이 아니다
     * (설계도 단계의 조기 점검이 이미 규칙·절차 말투인지 봤다). 이 문장에 계산 절차나 응시자 지시가 더 붙은 경우만 위반이다
     */
    static String intendedFacts(BlueprintDto bp) {
        if (bp == null) return "";
        java.util.LinkedHashSet<String> texts = new java.util.LinkedHashSet<>();
        for (var f : nz(bp.facts())) if (f != null && f.text() != null && !f.text().isBlank()) texts.add(f.text().strip());
        for (var f : nz(bp.flaws())) if (f != null && f.evidence() != null && !f.evidence().isBlank()) texts.add(f.evidence().strip());
        for (var j : nz(bp.judgments())) for (var o : nz(j.options())) if (o != null && o.fact() != null && !o.fact().isBlank()) texts.add(o.fact().strip());
        if (texts.isEmpty()) return "";
        StringBuilder sb = new StringBuilder("[자료에 의도적으로 넣은 근거 문장(이 문장 그대로는 위반이 아님. 계산 절차·응시자 지시·정답 문장이 더 붙었을 때만 위반)]\n");
        texts.forEach(t -> sb.append("- ").append(t).append('\n'));
        return sb.toString();
    }

    /** 일관성 경고용: 출제자가 일부러 넣은 것(모순으로 보지 않게 알린다) */
    static String intended(BlueprintDto bp) {
        StringBuilder sb = new StringBuilder("[의도한 결함(모순으로 보지 않음)]\n").append(flawsDetailed(bp)).append("[판단 지점(의도한 모호함)]\n");
        for (var j : nz(bp.judgments())) sb.append("- ").append(j.question()).append('\n');
        return sb.toString();
    }

    /** 응시자에게 보이는 글: 설명, 요구사항, 보이는 파일(시작 코드·공개 테스트·메모), 후속 질문 */
    private static String visibleDev(DevDraftDto d) {
        StringBuilder sb = new StringBuilder("[설명]\n").append(String.join("\n", nz(d.description()))).append("\n[요구사항]\n").append(String.join("\n", nz(d.requirements()))).append('\n');
        if (d.ticket() != null) sb.append("\n[업무 티켓]\n").append(TicketService.text(d.ticket())).append('\n');
        nz(d.files()).forEach(f -> sb.append("\n[보이는 파일 ").append(f.path()).append("]\n").append(f.content()).append('\n'));
        if (d.taskFollowUp() != null && !d.taskFollowUp().isBlank()) sb.append("\n[후속 질문]\n").append(d.taskFollowUp()).append('\n');
        return sb.toString();
    }

    private static String visibleBiz(BizDraftDto d, boolean withQuestions) {
        StringBuilder sb = new StringBuilder("[설명]\n").append(String.join("\n", nz(d.description()))).append("\n[요구사항]\n").append(String.join("\n", nz(d.requirements()))).append('\n');
        for (var doc : nz(d.documents())) {
            sb.append("\n[문서 ").append(doc.path()).append("]\n");
            for (int i = 0; i < nz(doc.pages()).size(); i++) sb.append('(').append(i + 1).append("쪽) ").append(doc.pages().get(i)).append('\n');
        }
        nz(d.csvFiles()).forEach(f -> sb.append("\n[CSV ").append(f.path()).append("]\n").append(f.content()).append('\n'));
        if (withQuestions) sb.append(questions(d, false));
        else {
            int n = 0;
            for (var q : nz(d.questions())) sb.append("\n[문항 ").append(++n).append("] ").append(q.content()).append('\n');
        }
        if (nz(d.followUps()).size() > 2) sb.append("\n[후속 질문]\n").append(d.followUps().get(2)).append('\n');
        return sb.toString();
    }

    /** 문항과 보기. withKey 면 정답 표시와 인정 답도 */
    private static String questions(BizDraftDto d, boolean withKey) {
        StringBuilder sb = new StringBuilder();
        int n = 0;
        for (var q : nz(d.questions())) {
            n++;
            sb.append("\n[문항 ").append(n).append(' ').append(q.type()).append("] ").append(q.content()).append('\n');
            int c = 0;
            for (var ch : nz(q.choices())) sb.append("  보기").append(++c).append(withKey && ch.correct() ? "(정답) " : " ").append(ch.content()).append('\n');
            if (withKey && !nz(q.accepted()).isEmpty()) sb.append("  인정 답: ").append(q.accepted()).append("  검산식: ").append(q.calc()).append('\n');
        }
        return sb.toString();
    }

    /** 문항별 정답(다른 문항에 노출됐는지 비교용) */
    private static String answers(BizDraftDto d) {
        StringBuilder sb = new StringBuilder("\n[정답 키(출제자만 아는 정보)]\n");
        int n = 0;
        for (var q : nz(d.questions())) {
            n++;
            if (q.type() == BizDraftDto.Type.SINGLE) {
                int right = 0;
                for (int i = 0; i < nz(q.choices()).size(); i++) if (q.choices().get(i).correct()) right = i + 1;
                sb.append("Q").append(n).append(": 보기").append(right).append('\n');
            } else sb.append("Q").append(n).append(": ").append(q.accepted()).append('\n');
        }
        return sb.toString();
    }

}
