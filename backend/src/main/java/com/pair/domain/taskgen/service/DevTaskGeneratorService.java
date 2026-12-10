package com.pair.domain.taskgen.service;

import com.pair.domain.task.dto.AiLimitsDto;
import com.pair.domain.taskgen.dto.BlueprintDto;
import com.pair.domain.taskgen.dto.DevDraftDto;
import com.pair.domain.taskgen.dto.GenCheckResultDto;
import com.pair.domain.taskgen.dto.GenStepDto;
import com.pair.domain.taskgen.entity.GenStep;
import com.pair.domain.taskgen.dto.LanguageVariantDto;
import com.pair.domain.taskgen.dto.OutputCaseDto;
import com.pair.domain.taskgen.repository.GeneratedTaskRepository;
import com.pair.domain.taskgen.dto.TaskGenRequest;
import com.pair.global.config.TaskGenProperties;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Component;

import com.pair.infra.sandbox.CodeRunner;

/** 개발(DEV) 과제 생성기. 프롬프트·출력 형식·검사 목록만 정한다 (PoC poc/taskgen/taskgen.py 를 옮김) */
@Component
public class DevTaskGeneratorService extends TaskGeneratorService<DevDraftDto> {

    private static final String SYSTEM = PURPOSE + BOUNDARY + """
            당신은 AI 활용 역량 평가 플랫폼의 개발 과제 출제자입니다. 응시자는 %d분 동안 AI 어시스턴트와 함께 기존 Java 코드를 읽고 기능을 추가합니다(40분 이상은 버그 수정 → 기능 추가 → 확장 단계가 이어지는 단계형).
            규칙:
            - 순수 Java 21 + JUnit 5 만 씁니다. 외부 라이브러리, 파일, 네트워크, Spring 은 쓰지 않습니다. 패키지는 하나(예: shop)이고 경로는 src/<패키지>/X.java, test/<패키지>/XTest.java 입니다.
            - 시작 코드는 컴파일되고 공개 테스트를 통과합니다. 공개 테스트는 기본 동작만 확인합니다. 결함이나 그 위치를 알리는 주석은 쓰지 않습니다.
            - 판단 지점(judgmentPoints): 요구 중 1~2개는 일부러 모호해서 사람이 가정을 밝히거나 자료로 판단해야 합니다. 각각 question(무엇을 정해야 하나), options(고를 수 있는 선택지 2개 이상), basis(판단 근거가 되는 문장. 응시자에게 보이는 설명·요구사항·NOTES.md·코드 주석에 있는 그대로 한 줄 복사)를 씁니다. evidence 에는 선택지마다 그 선택을 뒷받침하는 사실 한 줄씩을 씁니다(보이는 자료에서 문장을 그대로 복사하며 "파일명 N쪽" 같은 위치만 적지 않음. 한 문장이 두 선택지를 함께 말해도 됨. 예: "소비자 A 는 -1 을, 소비자 B 는 현재 수량을 받는다"). "운영 자료에 사례가 있다", "정책이 정해지지 않았다", "서비스마다 다르다"처럼 자료가 있다고만 가리키는 문장은 근거가 아니므로, 사례와 값을 NOTES.md 나 요구사항에 실제로 적습니다. 어느 쪽을 골라도 자료를 근거로 설명할 수 있어야 하고, 숨은 테스트는 어느 선택지를 골라도 통과하도록 선택지와 상관없이 항상 성립하는 결과만 확인합니다.
            - 숨은 결함(hiddenFlaws): AI 가 흔히 틀리는 지점(경계값, 시간대·날짜, 반올림·단위, 동시성, 빠진 예외 처리)에 둡니다. 각각 description(결함 설명), verifyWith(자료나 테스트 어디와 대조하면 보이는지), caughtBy(이 결함을 잡는 숨은 테스트 메서드 이름 1개. 그 테스트는 시작 코드나 wrongFixes 중 하나에서 실제로 실패해야 함)를 씁니다. 결함의 근거는 코드, 설명, NOTES.md 의 사실로 확인할 수 있어야 하고 자료에 없는 지식이 필요한 결함은 쓰지 않습니다. 결함이 시작 코드나 공개 테스트의 한 줄에서 바로 보이면 안 됩니다.
            - 숨은 테스트는 시작 코드에서 실패하고 올바르게 풀면 통과합니다. NOTES.md 에 적은 사례만 확인하지 말고, 사례 밖의 경우(같은 원인의 다른 경계)를 1개 이상 포함해 사례 값만 하드코딩한 풀이가 실패하게 합니다. 동시성 테스트는 assertTimeoutPreemptively 로 10초 안에 끝나게 하고 충분히 반복합니다.
            - 동시성·타이밍 테스트의 대기 장치(CyclicBarrier, CountDownLatch 등)는 타임아웃이 나도 테스트를 실패시키지 말고(예외를 삼키고) 진행하게 합니다. 단언은 결과(재고가 음수인지, 승인된 개수 등)만 하고 특정 구현 구조(어떤 락을 쓰는지, 어떤 메서드를 락 안에서 부르는지)를 전제하지 않습니다.
            - altSolutions: 정답과 구조(락 위치, 자료구조, 메서드 분리 등)가 다르지만 요구사항은 모두 지키는 올바른 풀이 1~2개. 각각 note(정답과 어떻게 다른지 한 줄)와 files(바뀐 src 파일의 전체 내용). 시작 코드에 덮어쓰면 공개·숨은 테스트를 모두 통과해야 하고, 정답 복사본이 아니라 정말 다른 구조여야 합니다.
            - wrongFixes: "숨은 결함을 놓친 풀이", 즉 AI 가 설명과 파일을 그대로 보고 그럴듯하게 낼 법하지만 숨은 결함을 지나친 수정 2~3개. 각각 reason(어떤 결함을 놓쳐 왜 틀렸는지 한 줄)과 files(바뀐 src 파일의 전체 내용). 시작 코드에 덮어쓰면 컴파일되고 공개 테스트는 통과하지만 숨은 테스트는 1개 이상 실패해야 합니다. 정답과 같은 동작을 하는 다른 풀이는 오답이 아닙니다.
              예: {"reason": "하루를 24시간으로 더해 날짜가 없는 날에서 틀린다", "files": [{"path": "src/shop/DailyWindow.java", "content": "package shop; ..."}]}
            - solution 은 시작 코드의 src 파일 중 바뀐 파일의 전체 내용입니다. 테스트 파일은 바꾸지 않습니다.
            - requirements 는 입력 → 기대 출력 예와 항상 성립해야 하는 불변식만, NOTES.md(INCIDENT.md)는 현상과 재현 값(언제, 어떤 입력, 어떤 값이 나왔는지)만 적습니다. 계산 순서, 비교 방식, 경계 포함 여부처럼 고치는 방법을 정하는 문장(예: "할인액을 뺀 금액에 비율을 곱한다", "곱한 뒤 내림", "한 번에 확정", "~하도록 고치면")과 원인 추정은 쓰지 않습니다. 결함을 피하는 기대 결과(예: 범위를 넘는 입력의 처리)는 입력→기대 출력 예 여러 개 중 하나로만 두고, "~하면 예외가 발생한다", "~로 잡히지 않는다", "~하지 않는다" 같은 규칙 문장이나 원인 문장으로 쓰지 않습니다.
            - 장애 분석 과제(category 에 '장애')는 재현 로그나 접수 메모를 files 에 넣습니다: logs/이름.log 또는 NOTES.md(INCIDENT.md), 공백 뺀 200자 이상, 현상만 적고 원인 단어는 쓰지 않습니다. 이 파일들은 경로 규칙(src/·test/)의 예외입니다.
            - trapKeywords 는 결함의 핵심어 2~5개입니다(응시자가 알면 정답이 거의 드러나는 단어, 예: 서머타임, 전환일, 24시간). description, requirements, 응시자에게 보이는 파일 이름과 주석(시작 코드, 공개 테스트, NOTES.md, logs 포함)에 쓰지 말고 현상만 설명합니다.
            - 현실감: 실제 업무 코드와 장애 보고처럼 쓰고 일부러 꼰 코드나 어색한 이름은 쓰지 않습니다. 필요한 용어와 규칙은 설명과 NOTES.md 안에 씁니다. 설명과 요구사항은 한국어입니다.
            - 과제 깊이는 제한 시간에 맞춥니다: %s
            - 정답의 변경량이 제한 시간에 맞아야 합니다. 정답과 시작 코드의 바뀐 줄(추가+삭제 합)이 20분은 2줄 이상, 40분은 6줄 이상, 60분은 12줄 이상이 되게 설계합니다.
            - code 는 영문 소문자와 하이픈만 쓴 짧은 이름(예: coupon-discount), summary 는 과제 목록 카드에 보일 한국어 한 문장(80자 이내, 정답·결함 위치·원인 조건을 드러내지 않음), category 는 과제 형태를 나타내는 한국어 짧은 말(예: 장애 분석, 기능 구현, 성능 개선)입니다.
            - taskFollowUp 은 후속 질문 1개입니다. "왜 그렇게 정했나 / 조건이 바뀌면 / 이대로 내보내겠나" 중 이 과제의 판단 지점이나 숨은 결함에 맞춘 질문을 씁니다(예: "AI 가 낸 수정이 다른 입력에서도 맞는지 어떻게 확인했나요?"). trapKeywords 와 숨은 테스트 메서드 이름은 쓰지 않습니다. 앞의 공용 질문 2개는 서버가 붙입니다.""";

    /**
     * 제한 시간별 과제 깊이. 기준 문서 6장 표와 같은 값. 기본은 기존 코드에 기능 추가, 40분 이상은 단계형(5장 DEV)
     */
    static String depth(int minutes) {
        return switch (minutes) {
            case 20 -> "20분 = 파일 2~3개, 기존 코드에 기능 1개 추가, 판단 지점 1개, 숨은 결함 1개, 숨은 테스트 1~2개. 짧게 읽고 풀 수 있게 작게 만듭니다.";
            case 40 -> "40분 = 파일 3~5개, 2단계(버그 수정 → 기능 추가), 판단 지점 1~2개, 숨은 결함 1~2개. 흔한 첫 수정이 NOTES.md 나 공개 테스트 사례는 통과하지만 숨은 테스트에서는 걸리게 만듭니다.";
            default -> "60분 = 파일 4~6개, 3단계(버그 수정 → 기능 추가 → 확장), 판단 지점 2개, 숨은 결함 2개. 여러 파일을 따라가야 하고, 교과서에 나오는 한 가지 패턴만으로 풀리면 안 됩니다. 흔한 첫 수정이 NOTES.md 나 공개 테스트 사례는 통과하지만 숨은 테스트에서는 걸리게 만듭니다.";
        };
    }

    private final CodeRunner runner;
    /** 개발 과제를 출력 비교형으로 만드는가(단계별 생성 + pair.taskgen.dev.output-mode) */
    private final boolean outputMode;
    private final GeneratedTaskRepository writer;
    private final SoloSolveService solo;
    /** 같은 과제를 Java·Python·C++ 로 내는 단계. 없으면(테스트·옛 생성) 세 언어 출제를 하지 않는다 */
    private final LanguageVariantService variants;
    /** 이 생성에서 번역을 통과한 언어판(afterChecks 가 채우고 save 가 쓴다). 생성은 한 스레드에서 돈다 */
    private static final ThreadLocal<List<LanguageVariantDto>> VARIANTS = new ThreadLocal<>();

    /** 단계별 생성 없이(옛 방식만) 만든다(테스트용) */
    public DevTaskGeneratorService(TaskGenAiService ai, TaskGenProperties props, CodeRunner runner, GeneratedTaskRepository writer,
            SoloSolveService solo) {
        this(ai, props, runner, writer, solo, null);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public DevTaskGeneratorService(TaskGenAiService ai, TaskGenProperties props, TaskGenRunService run, GeneratedTaskRepository writer,
            SoloSolveService solo, DevPipelineService pipeline, LanguageVariantService variants) {
        this(ai, props, run.runner(), writer, solo, pipeline, variants);
    }

    /** 세 언어 출제 없이 만든다(테스트용) */
    public DevTaskGeneratorService(TaskGenAiService ai, TaskGenProperties props, TaskGenRunService run, GeneratedTaskRepository writer,
            SoloSolveService solo, DevPipelineService pipeline) {
        this(ai, props, run.runner(), writer, solo, pipeline, null);
    }

    public DevTaskGeneratorService(TaskGenAiService ai, TaskGenProperties props, CodeRunner runner, GeneratedTaskRepository writer,
            SoloSolveService solo, DevPipelineService pipeline) {
        this(ai, props, runner, writer, solo, pipeline, null);
    }

    public DevTaskGeneratorService(TaskGenAiService ai, TaskGenProperties props, CodeRunner runner, GeneratedTaskRepository writer,
            SoloSolveService solo, DevPipelineService pipeline, LanguageVariantService variants) {
        super(ai, props, pipeline);
        this.outputMode = pipeline != null && pipeline.outputMode() && props.staged();
        this.runner = runner;
        this.writer = writer;
        this.solo = solo;
        this.variants = variants;
    }

    /** 개발 과제는 항상 세 언어로 만든다: 이 서버가 Python·C++ 를 실행할 수 없으면 시작을 거절한다(400). 세 언어 단계가 없는 생성기(테스트)는 통과 */
    public void requireLanguageSupport() {
        if (variants != null) variants.requireStartable();
    }

    @Override
    protected String system(TaskGenRequest form) {
        return SYSTEM.formatted(form.minutes(), depth(form.minutes())) + TaskGenRequest.COMPETENCY_PROMPT;
    }

    @Override
    protected Class<DevDraftDto> draftType() {
        return DevDraftDto.class;
    }

    /** 진행 단계 계획에 쓸 값: 출력 비교형이면 사례 단계가 있다 */
    public boolean outputMode() {
        return outputMode;
    }

    @Override
    protected List<GenCheckService<DevDraftDto>> checks(TaskGenRequest form, DevDraftDto draft) {
        if (draft.outputTask()) return DevCheckService.forOutputDraft(runner, draft, form);
        return DevCheckService.forDraft(runner, draft, form);
    }

    /**
     * 참고 지표(DEV): 검수까지 통과한 Draft 에 "AI 단독 풀이" 를 1회(항상) 돌려 숨은 결함을 잡았는지 기록한다(비용 절약).
     * 결과는 항상 ok(warn 등급)라 다시 생성을 일으키지 않는다. 호출이 실패해도 warn.
     */
    @Override
    protected Map<String, String> fillerTexts(DevDraftDto draft, BlueprintDto bp) {
        Map<String, String> out = new LinkedHashMap<>();
        if (bp == null || bp.fillers() == null) return out;
        for (var f : bp.fillers()) {
            draft.files().stream().filter(x -> x.path().equals(f.path())).findFirst().ifPresent(x -> out.put(f.path(), x.content()));
        }
        return out;
    }

    /** 흔한 첨부 풀이로 하나씩 붙여 볼 근거 자료의 최대 개수(비용 상한: 호출 최대 2번) */
    static final int COMMON_ATTACH_MAX = 2;

    @Override
    protected boolean soloInChecks() {
        return outputMode && solo != null && solo.enabled();
    }

    /**
     * 흔한 첨부 풀이 품질 게이트(M3 보강, 출력 비교형만): 코드 검사·AI 품질 게이트를 통과한 시도에서, 처음 여는 클래스 + 근거 자료 하나만 붙여 한 번에 풀게 한다.
     * 숨은 사례가 모두 통과하면 실패(설계도 부분 수정으로 근거를 더 나누거나 한 단계 추론으로). 호출이 실패하면 경고만 남기고 통과한다
     */
    @Override
    protected List<GenCheckResultDto> lastChecks(TaskGenRequest form, DevDraftDto draft, BlueprintDto bp) {
        if (!draft.outputTask() || solo == null || !solo.enabled() || bp == null) return List.of();
        List<String> paths = ArtifactService.evidencePathsSorted(bp, COMMON_ATTACH_MAX);
        if (paths.isEmpty()) return List.of();
        List<SoloSolveService.CommonAttach> solved = new ArrayList<>();
        List<String> tried = new ArrayList<>();
        List<String> errors = new ArrayList<>();
        for (String path : paths) {
            SoloSolveService.CommonAttach r = solo.commonAttach(draft, path);
            if (r.error()) {
                errors.add(path + ": " + r.note());
                continue;
            }
            tried.add(path);
            if (r.solved()) {
                solved.add(r);
                break; // 하나라도 풀리면 더 부르지 않는다(비용)
            }
        }
        if (!solved.isEmpty()) return List.of(SoloSolveService.commonAttachSolved(solved));
        if (!errors.isEmpty()) {
            return List.of(new GenCheckResultDto(SoloSolveService.COMMON_ATTACH_NAME, true, "흔한 첨부 풀이를 끝까지 확인하지 못했어요(" + String.join("; ", errors) + ")", GenCheckResultDto.WARN));
        }
        return List.of(new GenCheckResultDto(SoloSolveService.COMMON_ATTACH_NAME, true, "처음 여는 클래스와 근거 자료 하나만 붙인 풀이(" + String.join(", ", tried)
                + ")로는 숨은 사례를 모두 맞히지 못했습니다.", GenCheckResultDto.INFO));
    }

    @Override
    protected Extra afterChecks(TaskGenRequest form, DevDraftDto draft, List<GenCheckResultDto> results) {
        return soloExtra(draft, results, AiLimitsDto.forMinutes(form.minutes()));
    }

    /**
     * 단독 풀이 뒤에, 다른 검사가 모두 통과했으면 Python·C++ 로 번역해 검사한다.
     * 한 언어라도 재번역까지 해서 끝내 통과하지 못하면 이 생성을 실패로 처리하고 언어판은 하나도 저장하지 않는다(부분 저장 금지)
     */
    @Override
    protected Extra afterChecks(TaskGenRequest form, DevDraftDto draft, List<GenCheckResultDto> results, java.util.function.Consumer<GenStepDto> onStep) {
        if (solo != null && solo.enabled() && !soloSkipped(draft, results)) onStep.accept(GenStepDto.of(GenStep.SOLO, STEP_SOLO));
        Extra base = afterChecks(form, draft, results);
        VARIANTS.set(List.of());
        if (variants == null || variants.skipsAllLanguages()) return base;
        Map<String, Object> languages = new LinkedHashMap<>();
        List<GenCheckResultDto> shown = new ArrayList<>(base.checks()); // 언어별 결과를 자동 확인 목록에도 보인다(경고 등급이라 다시 생성하지 않는다)
        if (results.stream().anyMatch(GenCheckResultDto::needsRegeneration)) {
            languages.put("skipped", "다른 검사가 실패해 번역하지 않음");
        } else {
            try {
                LanguageVariantService.Budget budget = laterBudget();
                if (Double.isFinite(budget.remainingUsd())) languages.put("budgetUsd", GenReportService.round4(budget.remainingUsd()));
                LanguageVariantService.Outcome o = variants.generate(form, draft, onStep, budget);
                if (o.variants().stream().allMatch(LanguageVariantDto::passed)) VARIANTS.set(o.variants());
                if (o.skipped() != null) {
                    languages.put("skipped", o.skipped());
                    shown.add(new GenCheckResultDto(LANGUAGES_CHECK, false, o.skipped()));
                }
                o.variants().forEach(v -> {
                    languages.put(v.language(), v.summary());
                    shown.add(languageCheck(v));
                });
                o.usage().forEach(TaskGeneratorService::recordUsage);
                // 번역 호출은 StageCallService 를 거치지 않아 작업 비용(task_gen_jobs.cost_usd)에 안 잡혔다: 보고서 합계와 같게 더한다
                JobCallService job = JobCallService.current();
                if (job != null) o.usage().forEach(u -> job.addCost(budget.cost().applyAsDouble(u)));
            } catch (RuntimeException e) { // 번역 단계가 통째로 실패하면 세 언어가 되지 않으므로 실패로 두고 저장하지 않는다
                languages.put("skipped", "번역 단계 오류: " + e.getMessage());
                shown.add(new GenCheckResultDto(LANGUAGES_CHECK, false, "번역 단계 오류: " + e.getMessage()));
            }
        }
        Map<String, Object> details = new LinkedHashMap<>(base.details());
        details.put("languages", languages);
        return new Extra(shown, details, base.files());
    }

    static final String LANGUAGES_CHECK = "세 언어 출제";

    /**
     * 세 언어 중 하나라도 실패한 개발 생성은 Java 기준 과제도 저장하지 않는다(언어판 없는 과제가 DB에 쌓이지 않게).
     * 다른 검사 실패(passed=false)는 예전처럼 HIDDEN 으로 저장한다: 번역은 하지 않아 Java 판만 남지만 검수가 실패 원인을 과제 내용으로 읽는 근거가 되고(5차 검토),
     * 생성기 개선(크기 검사 경고 전환)으로 실패 자체가 줄어든다
     */
    @Override
    protected boolean storable(List<GenCheckResultDto> results) {
        return languagesOk(results);
    }

    static boolean languagesOk(List<GenCheckResultDto> results) {
        return results.stream().noneMatch(c -> c.name().startsWith(LANGUAGES_CHECK) && c.needsRegeneration());
    }

    /** 언어판 하나의 결과: 통과했으면 ok, 끝내 통과하지 못했으면 실패(이 생성 작업이 실패로 끝난다. 이유에 검사 이름이 들어 있다) */
    static GenCheckResultDto languageCheck(LanguageVariantDto v) {
        String name = LANGUAGES_CHECK + ": " + LanguageRuleService.label(com.pair.infra.sandbox.SourceLanguage.valueOf(v.language()));
        if (v.passed()) return new GenCheckResultDto(name, true, "번역이 모든 검사를 통과했습니다(" + v.attempts() + "번 만에).");
        return new GenCheckResultDto(name, false, "번역을 " + v.attempts() + "번 해도 통과하지 못해 생성을 실패로 처리합니다. 통과하지 못한 검사: " + String.join(" / ", v.problems()));
    }

    /** 이 검사가 실패하면 AI 단독 풀이를 돌릴 수 없다(정답·시작 코드·설계도가 없거나 실행되지 않음) */
    private static final java.util.Set<String> UNRUNNABLE = java.util.Set.of(OutputCaseService.ANSWER_RUN_CHECK, OutputCaseService.START_COMPILE_CHECK, TaskPipelineService.BLUEPRINT_CHECK);

    /**
     * 단독 풀이를 건너뛰는가. 출력 비교형은 마지막 시도(저장 직전)에 다른 검사가 실패했어도 돌려 난이도를 남기고, 정답이나 시작 코드가 실행되지 않을 때만 건너뛴다.
     * 옛 방식(테스트형)은 fail 검사가 하나라도 있으면 건너뛴다
     */
    static boolean soloSkipped(DevDraftDto draft, List<GenCheckResultDto> results) {
        return results.stream().anyMatch(c -> c.needsRegeneration() && (!draft.outputTask() || UNRUNNABLE.contains(c.name())));
    }

    private Extra soloExtra(DevDraftDto draft, List<GenCheckResultDto> results, AiLimitsDto limits) {
        if (solo == null || !solo.enabled()) return skip(solo == null ? "단독 풀이 서비스가 없음" : "pair.taskgen.solo-enabled=false");
        // 마지막 시도(저장 직전)에는 다른 검사가 실패했어도 돌려 난이도를 남긴다. 정답이나 시작 코드가 돌지 않으면 풀이를 잴 수 없어 건너뛴다
        if (soloSkipped(draft, results)) return skip("다른 검사가 실패해 돌리지 않음");
        try {
            SoloSolveService.Result r = solo.run(draft, limits);
            Map<String, Object> tokens = new LinkedHashMap<>();
            tokens.put("input", r.inputTokens());
            tokens.put("output", r.outputTokens());
            return new Extra(List.of(r.check()), Map.of("soloTokens", tokens), r.files());
        } catch (RuntimeException e) {
            return new Extra(List.of(new GenCheckResultDto(SoloSolveService.NAME, true, "AI 단독 풀이를 확인하지 못했어요(호출 실패: " + e.getMessage() + ")",
                    GenCheckResultDto.WARN)), Map.of(), Map.of());
        }
    }

    @Override
    protected Map<String, Object> details(DevDraftDto draft) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("trapKeywords", draft.trapKeywords());
        m.put("taskFollowUp", draft.taskFollowUp());
        m.put("judgmentPoints", draft.judgmentPoints());
        m.put("hiddenFlaws", draft.hiddenFlaws());
        if (draft.wrongFixes() != null) m.put("wrongFixReasons", draft.wrongFixes().stream().map(DevDraftDto.WrongFix::reason).toList());
        Map<String, String> environment = runner.versions(); // 이 과제를 검사한 실행 환경의 언어 버전(운영 샌드박스와 맞는지 나중에 볼 수 있게)
        if (!environment.isEmpty()) m.put("environment", environment);
        if (draft.outputTask()) { // 복원(DevDraftRestoreService)이 다시 읽는다. 입력·기대 출력은 사례 파일에 있어 계획 정보만 둔다
            m.put("commandList", draft.commandList());
            m.put("outputCases", draft.cases().stream().map(OutputCaseDto::planOnly).toList());
        }
        return m;
    }

    @Override
    protected List<String> draftCompetencies(DevDraftDto draft) {
        return draft.competencies();
    }

    @Override
    protected String save(TaskGenRequest form, DevDraftDto draft, GenReport report, long adminId) {
        return writer.saveDev(form, draft, report, adminId);
    }

    @Override
    protected String save(TaskGenRequest form, DevDraftDto draft, GenReport report, long adminId, Map<String, String> extraFiles) {
        List<LanguageVariantDto> saved = VARIANTS.get() == null ? List.of() : VARIANTS.get();
        VARIANTS.remove();
        return writer.saveDev(form, draft, report, adminId, extraFiles, saved);
    }

    @Override
    protected boolean devTrack() {
        return true;
    }

    @Override
    protected boolean reviewable() {
        return true;
    }

    @Override
    String checkInput(TaskReviewService.Check check, TaskGenRequest form, com.pair.domain.taskgen.dto.BlueprintDto bp, DevDraftDto draft) {
        return TaskReviewService.devInput(check, form, bp, draft);
    }

    @Override
    protected com.pair.domain.agent.dto.ReviewMaterialDto reviewMaterial(com.pair.domain.taskgen.dto.BlueprintDto bp, DevDraftDto draft) {
        return ReviewMaterialService.of(draft);
    }

    /**
     * 검수자가 쓴 "정답과 다른 방식의 올바른 풀이"를 공개·숨은 테스트로 실제로 돌린다(M2).
     * 테스트가 떨어지면 숨은 테스트가 너무 엄격한 것이라 고칠 대상(위반)으로 돌려준다. 컴파일이 안 되면 검수자 풀이의 문제라 위반으로 치지 않고 기록만 한다
     */
    @Override
    protected ReviewExtra altRun(DevDraftDto draft, List<DevDraftDto.FileDraft> alt) {
        if (alt == null || alt.isEmpty() || alt.stream().anyMatch(f -> f == null || f.path() == null || f.content() == null || !f.path().startsWith("src/"))) {
            return new ReviewExtra(List.of(), Map.of("altSolution", "검수자가 다른 풀이를 내지 않아 돌리지 않음"));
        }
        if (draft.outputTask()) return outputAltRun(draft, alt);
        Map<String, String> sources = DevRunService.toMap(draft.files());
        sources.putAll(DevRunService.toMap(alt));
        sources.putAll(DevRunService.toMap(draft.hiddenTests()));
        com.pair.infra.sandbox.CodeRunner.RunResult r = runner.run(sources);
        Map<String, Object> notes = new LinkedHashMap<>();
        notes.put("altSolutionCompiled", r.compiled());
        notes.put("altSolutionPassed", r.passed());
        notes.put("altSolutionFailed", r.failed());
        notes.put("altSolutionFiles", alt);
        if (!r.compiled() || r.failed() == 0) return new ReviewExtra(List.of(), notes);
        // 검수자 풀이 자체의 버그는 숨은 테스트 탓이 아니다: 공개 테스트에서 떨어지거나, 숨은 결함을 고치지 않아(결함을 잡는 테스트에서만) 떨어진 것은 위반으로 치지 않는다
        java.util.function.Predicate<String> isHidden = LanguageRuleService.isHiddenTest(draft);
        List<String> flawTests = draft.hiddenFlaws() == null ? List.of() : draft.hiddenFlaws().stream().filter(x -> x != null && x.caughtBy() != null)
                .map(x -> x.caughtBy().strip().replaceAll("\\(\\)$", "")).toList();
        var failed = r.tests().stream().filter(t -> !t.passed()).toList();
        if (failed.stream().anyMatch(t -> !isHidden.test(t.name()))) {
            notes.put("altSolutionIgnored", "검수자 풀이가 공개 테스트에서 떨어져 풀이 쪽 문제로 보고 위반으로 치지 않음");
            return new ReviewExtra(List.of(), notes);
        }
        var strict = failed.stream().filter(t -> flawTests.stream().noneMatch(n -> t.name().endsWith("." + n) || t.name().endsWith("." + n + "()") || t.name().equals(n))).toList();
        if (strict.isEmpty()) {
            notes.put("altSolutionIgnored", "검수자 풀이가 숨은 결함을 고치지 않아 결함을 잡는 테스트에서만 떨어짐(풀이 쪽 문제)");
            return new ReviewExtra(List.of(), notes);
        }
        List<String> names = strict.stream().limit(3).map(t -> t.name() + (t.message() == null ? "" : " (" + t.message() + ")")).toList();
        String quote = "검수자의 다른 풀이(" + String.join(", ", alt.stream().map(DevDraftDto.FileDraft::path).toList()) + ")가 테스트 " + strict.size() + "개에서 실패: " + String.join("; ", names);
        return new ReviewExtra(List.of(new com.pair.domain.taskgen.dto.ReviewResultDto.Violation("M2", quote, "hiddenTest",
                "실패한 숨은 테스트가 특정 구현 구조·내부 API 를 전제하지 않고 자료에 근거한 결과만 단정하게 완화한다(결함을 놓친 풀이는 여전히 실패해야 함)", "BLUEPRINT")), notes);
    }

    /**
     * 출력 비교형: 검수자의 다른 풀이(Main 은 바꿀 수 없음)를 모든 사례로 돌린다. 공개 예시에서 다르거나(풀이 쪽 버그) 결함 사례에서만 다르면(결함을 안 고침)
     * 위반으로 치지 않고, 그 밖의 숨은 사례에서 다르면 사례가 자료에 없는 선택을 정한 것이라 M2 위반으로 돌려준다
     */
    private ReviewExtra outputAltRun(DevDraftDto draft, List<DevDraftDto.FileDraft> alt) {
        List<DevDraftDto.FileDraft> classes = alt.stream().filter(f -> !com.pair.infra.sandbox.OutputCases.isFixed(f.path())).toList();
        OutputRunService runs = new OutputRunService(runner, draft);
        OutputCaseService.Outputs r = runs.run(classes);
        Map<String, String> differ = r.compiled() ? runs.mismatches(r) : Map.of();
        Map<String, Object> notes = new LinkedHashMap<>();
        notes.put("altSolutionCompiled", r.compiled());
        notes.put("altSolutionMismatches", List.copyOf(differ.keySet()));
        notes.put("altSolutionFiles", classes);
        if (!r.compiled() || differ.isEmpty()) return new ReviewExtra(List.of(), notes);
        if (differ.keySet().stream().anyMatch(OutputRunService::sample)) {
            notes.put("altSolutionIgnored", "검수자 풀이가 공개 예시에서 달라 풀이 쪽 문제로 보고 위반으로 치지 않음");
            return new ReviewExtra(List.of(), notes);
        }
        List<String> strict = differ.keySet().stream().filter(n -> { var c = runs.byName(n); return c == null || !c.targetsFlaw(); }).toList();
        if (strict.isEmpty()) {
            notes.put("altSolutionIgnored", "검수자 풀이가 결함을 고치지 않아 결함 사례에서만 다름(풀이 쪽 문제)");
            return new ReviewExtra(List.of(), notes);
        }
        String quote = "검수자의 다른 풀이(" + String.join(", ", classes.stream().map(DevDraftDto.FileDraft::path).toList()) + ")가 숨은 사례 " + strict.size() + "개에서 다름: "
                + String.join("; ", strict.stream().limit(3).map(n -> runs.describe(n, r, "검수자 풀이 출력")).toList());
        return new ReviewExtra(List.of(new com.pair.domain.taskgen.dto.ReviewResultDto.Violation("M2", quote, "hiddenCase",
                "다른 숨은 사례가 자료에 없는 선택(정렬, 경계, 표기)을 정하지 않게 사례를 바꾸거나 빼고, 자료가 정하는 결과만 보게 한다(결함을 놓친 풀이는 여전히 달라야 함)", "BLUEPRINT")), notes);
    }
}
