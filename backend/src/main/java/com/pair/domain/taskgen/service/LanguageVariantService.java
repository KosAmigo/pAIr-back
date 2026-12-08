package com.pair.domain.taskgen.service;

import com.pair.domain.taskgen.dto.DevDraftDto;
import com.pair.global.error.BadRequestException;
import com.pair.domain.taskgen.dto.GenCheckResultDto;
import com.pair.domain.taskgen.dto.GenStepDto;
import com.pair.domain.taskgen.entity.GenStep;
import com.pair.domain.taskgen.dto.LanguageVariantDto;
import com.pair.domain.taskgen.dto.StageUsageDto;
import com.pair.domain.taskgen.dto.TaskGenRequest;
import com.pair.global.config.TaskGenTranslateProperties;
import com.pair.infra.sandbox.CodeRunner;
import com.pair.infra.sandbox.SourceLanguage;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/**
 * 같은 과제를 세 언어로 만드는 단계(설계 pAIr-docs 설계/같은_과제_여러_언어.md 2절).
 * Java 원본이 모든 검사를 통과한 뒤, Python·C++ 로 번역하고 → 언어별 실행 검사 → 동일성 검사(M8)를 한다.
 */
@Service
@Slf4j
public class LanguageVariantService {

    static final String STEP_TRANSLATING = "언어판 번역 중";
    /** 언어별로 돌리는 기존 실행 검사(DevCheckService): 시작 코드 통과, 숨은 테스트가 잡음, 정답 통과, 오답 걸러냄, 다른 풀이 통과 + 형식·시간·숨은 결함 */
    static final Set<String> EXECUTION_CHECKS = Set.of(DevCheckService.FORMAT, DevCheckService.NO_HINT, DevCheckService.START_PASSES,
            DevCheckService.HIDDEN_CATCHES, DevCheckService.SOLVED_PASSES, DevCheckService.WRONG_FIXES, DevCheckService.TIME,
            DevCheckService.ALT_SOLUTIONS, DevCheckService.HIDDEN_FLAW);
    private static final List<SourceLanguage> TARGETS = List.of(SourceLanguage.PYTHON, SourceLanguage.CPP);
    private static final int PROBLEM_CHARS = 300;
    private static final int FEEDBACK_CHARS = 1500;
    private static final int SIGNATURE_CHARS = 200;

    /** 번역 단계 전체 결과: 언어판들(성공·실패 모두), 사용한 토큰, 건너뛴 이유(건너뛰지 않았으면 null) */
    public record Outcome(List<LanguageVariantDto> variants, List<StageUsageDto> usage, String skipped) {}

    /**
     * 번역에 쓸 수 있는 예산: remainingUsd = 과제 비용 상한 - 번역 전까지 쓴 비용, cost = 호출 1번의 비용($).
     * 생성 작업 밖(이미 만든 과제에 언어판 붙이기, 테스트)은 UNLIMITED
     */
    public record Budget(double remainingUsd, java.util.function.ToDoubleFunction<StageUsageDto> cost) {
        public static final Budget UNLIMITED = new Budget(Double.POSITIVE_INFINITY, u -> 0);
    }

    static final String CAP_PROBLEM = "비용 상한";

    private final TranslationService translation;
    private final TaskGenRunService run;
    private final TaskGenTranslateProperties cfg;
    /** 출력 비교형 언어판의 Main 을 명령 목록으로 만든다(상태 없음) */
    private final OutputMainService mains = new OutputMainService();

    public LanguageVariantService(TranslationService translation, TaskGenRunService run, TaskGenTranslateProperties cfg) {
        this.translation = translation;
        this.run = run;
        this.cfg = cfg;
    }

    static final String LOCAL_MODE_MESSAGE = "개발 과제는 세 언어 검사가 필요해 실행 방식이 docker 또는 remote여야 합니다.";

    /** 개발 과제 생성을 시작하기 전에 부른다: 이 서버가 Python·C++ 를 실행할 수 없으면(pair.run.mode=local) 거절한다(BadRequestException → 400) */
    public void requireStartable() {
        if (cfg.requireDocker() && !run.multiLanguage()) throw new BadRequestException("RUN_MODE_UNSUPPORTED", LOCAL_MODE_MESSAGE);
        run.warnIfEnvironmentDiffers();
    }

    /** 설정(require-docker=false, 테스트용)이 local 실행을 허용했으면 번역 단계를 아예 돌리지 않는다 */
    boolean skipsAllLanguages() {
        return !cfg.requireDocker() && !run.multiLanguage();
    }

    /** 번역을 할 수 없는 이유. 할 수 있으면 null */
    String unavailable() {
        return run.multiLanguage() ? null : "pair.run.mode 가 local 이라 Python·C++ 를 실행할 수 없어 번역을 건너뜀(docker 또는 remote 필요)";
    }

    /** 예산 제한 없이 번역한다(이미 만든 과제에 언어판 붙이기) */
    public Outcome generate(TaskGenRequest form, DevDraftDto java, Consumer<GenStepDto> onStep) {
        return generate(form, java, onStep, Budget.UNLIMITED);
    }

    /**
     * Java 원본 draft(모든 검사 통과)를 Python·C++ 로 번역하고 검사한다. onStep 으로 진행 상황을 알린다.
     * 번역 호출 전마다 budget 에서 남은 돈을 보고, 다음 번역 어림 비용이 넘으면 그 언어를 실패로 처리한다(번역을 건너뛰지 않는다)
     */
    public Outcome generate(TaskGenRequest form, DevDraftDto java, Consumer<GenStepDto> onStep, Budget budget) {
        String why = unavailable();
        if (why != null) return new Outcome(List.of(), List.of(), why);
        CodeRunner runner = run.runner();
        List<LanguageVariantDto> variants = new ArrayList<>();
        List<StageUsageDto> usage = new ArrayList<>();
        Spend spend = new Spend(budget, cfg.attemptUsd());
        if (java.outputTask()) { // 출력 비교형: 클래스만 번역하고 Main 은 명령 목록으로 만든다. M8 은 같은 입력 → 같은 출력
            OutputRunService javaRuns = new OutputRunService(runner, java);
            for (SourceLanguage target : TARGETS) {
                TranslationService.OutputRetry retry = new TranslationService.OutputRetry();
                variants.add(one(java, target, onStep, usage, spend, fb -> translation.translateOutput(java, target, fb, mains, retry), t -> verifyOutput(javaRuns, t, runner),
                        retry::simplerTryLeft));
            }
            return new Outcome(variants, usage, null);
        }
        EquivalenceCheckService.Runs javaRuns = runs(new DevRunService(runner, java));
        for (SourceLanguage target : TARGETS) {
            variants.add(one(java, target, onStep, usage, spend, fb -> translation.translate(java, target, fb), t -> verify(form, java, javaRuns, t, runner), fb -> false));
        }
        return new Outcome(variants, usage, null);
    }

    /** 번역 단계에서 쓴 돈과 다음 번역 어림(첫 번역은 설정값, 그 뒤는 바로 앞 번역의 실제 비용) */
    private static final class Spend {
        private final Budget budget;
        private double spent;
        private double next;

        Spend(Budget budget, double firstEstimate) {
            this.budget = budget;
            this.next = firstEstimate;
        }

        /** 다음 번역을 하면 남은 예산을 넘는가 */
        boolean over() {
            return spent + next > budget.remainingUsd();
        }

        void add(StageUsageDto u) {
            double c = budget.cost().applyAsDouble(u);
            spent += c;
            next = c;
        }

        String detail() {
            return String.format(java.util.Locale.ROOT, "%s: 번역 전 남은 예산 $%.2f 중 번역에 $%.2f 를 썼고 다음 번역 어림 $%.2f 를 더하면 넘어 번역하지 않음",
                    CAP_PROBLEM, budget.remainingUsd(), spent, next);
        }
    }

    private LanguageVariantDto one(DevDraftDto java, SourceLanguage target, Consumer<GenStepDto> onStep, List<StageUsageDto> usage, Spend spend,
            Function<String, TranslationService.Translated> translate, Function<DevDraftDto, List<GenCheckResultDto>> verify,
            java.util.function.Predicate<String> simplerTryLeft) {
        String label = LanguageRuleService.label(target);
        List<Map<String, Object>> attemptLog = new ArrayList<>();
        String feedback = "";
        DevDraftDto last = null;
        List<String> problems = List.of();
        int maxAttempts = 1 + cfg.maxRetries();
        String previous = null;
        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            if (spend.over()) { // 세 언어가 필수라 건너뛰지 않고 이 언어를 실패로 둔다(이 생성 작업이 실패한다)
                Map<String, Object> stop = new LinkedHashMap<>();
                stop.put("attempt", attempt);
                stop.put("stoppedByCap", spend.detail());
                attemptLog.add(stop);
                List<String> why = new ArrayList<>(problems);
                why.add(spend.detail());
                return new LanguageVariantDto(target.name(), false, attempt - 1, last, why, attemptLog);
            }
            String progress = label + " " + attempt + "/" + maxAttempts;
            onStep.accept(GenStepDto.of(GenStep.TRANSLATE, STEP_TRANSLATING + ": " + progress + (attempt == 1 ? "" : " (다시 번역)"), progress));
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("attempt", attempt);
            boolean translated = false;
            try {
                TranslationService.Translated t = translate.apply(feedback);
                usage.add(t.usage());
                spend.add(t.usage());
                entry.put("tokens", t.usage().inputTokens() + "+" + t.usage().outputTokens());
                entry.put("seconds", t.usage().seconds());
                last = t.draft();
                translated = true;
                List<GenCheckResultDto> failed = verify.apply(last);
                GenCheckResultDto style = LanguageStyleService.check(java, last);
                if (!style.ok()) entry.put("warnings", List.of(style.name() + ": " + clip(style.detail())));
                problems = failed.stream().map(c -> c.name() + ": " + clip(c.detail())).toList();
                entry.put("passed", failed.isEmpty());
                entry.put("problems", problems);
                attemptLog.add(entry);
                if (failed.isEmpty()) return new LanguageVariantDto(target.name(), true, attempt, last, List.of(), attemptLog);
                String signature = signature(failed);
                String nextFeedback = feedback(failed, style);
                // 같은 검사가 같은 오류로 두 번 연속 실패하면 세 번째는 같은 결과라 비용만 든다. 다만 필러 파일만 고치는 재시도는 아직 "더 단순하게" 한 번이 남았으면 계속한다
                if (signature.equals(previous) && !simplerTryLeft.test(nextFeedback)) {
                    entry.put("stoppedEarly", "같은 검사가 같은 오류로 2번 연속 실패해 더 번역하지 않음");
                    return new LanguageVariantDto(target.name(), false, attempt, last, problems, attemptLog);
                }
                previous = signature;
                feedback = nextFeedback;
            } catch (RuntimeException e) { // 호출·실행이 실패해도 다른 언어와 Java 원본은 그대로 간다
                log.warn("{} 번역 {}번째 시도 실패: {}", label, attempt, e.toString());
                problems = List.of("번역·검사 중 오류: " + clip(String.valueOf(e.getMessage())));
                entry.put("passed", false);
                entry.put("problems", problems);
                attemptLog.add(entry);
                // 번역 호출이 실패했으면 앞 피드백을 그대로 두고, 번역은 됐는데 검사(실행) 중 오류가 났으면 그 오류를 알린다
                if (translated) feedback = "- 검사 중 오류: " + clip(String.valueOf(e.getMessage()));
            }
        }
        return new LanguageVariantDto(target.name(), false, maxAttempts, last, problems, attemptLog);
    }

    /** 실패의 모양: 실패한 검사 이름과 설명 앞부분(오류 첫 줄). 두 번 연속 같으면 같은 오류로 본다 */
    static String signature(List<GenCheckResultDto> failed) {
        return failed.stream().map(c -> c.name() + "|" + clip(c.detail() == null ? "" : c.detail().strip(), SIGNATURE_CHARS)).sorted().collect(java.util.stream.Collectors.joining(" / "));
    }

    /** 다시 번역할 때 모델에 보내는 글: 통과하지 못한 검사마다 "- 이름: 설명"(길면 줄임, 컴파일 로그가 길다) + 언어 관례 경고 */
    static String feedback(List<GenCheckResultDto> failed, GenCheckResultDto style) {
        List<String> lines = new ArrayList<>(failed.stream().map(c -> "- " + c.name() + ": " + clip(c.detail(), FEEDBACK_CHARS)).toList());
        if (!style.ok()) lines.add("- (경고) " + style.name() + ": " + clip(style.detail(), FEEDBACK_CHARS));
        failed.forEach(c -> nameClashHint(c.detail()).ifPresent(lines::add));
        return String.join("\n", lines);
    }

    private static final java.util.regex.Pattern NO_MATCHING_CALL = java.util.regex.Pattern.compile("no matching function for call to '(?:[\\w<>:, ]*::)?(\\w+)\\(");
    private static final java.util.regex.Pattern AMBIGUOUS_CALL = java.util.regex.Pattern.compile("(?:call of overloaded|reference to) '(?:[\\w<>:, ]*::)?(\\w+)(?:\\(|')[^\\n]*ambiguous");

    /**
     * C++ 컴파일 오류가 클래스 멤버와 std 함수의 이름 충돌(no matching function, ambiguous)이면 그 이름을 짚어 고칠 방향을 준다.
     * 멤버(remove 등) 안에서 부른 표준 함수가 멤버로 잡힌 경우다. std 에 같은 이름이 있는 것만 짚는다
     */
    static java.util.Optional<String> nameClashHint(String detail) {
        if (detail == null) return java.util.Optional.empty();
        for (var p : List.of(NO_MATCHING_CALL, AMBIGUOUS_CALL)) {
            var m = p.matcher(detail);
            while (m.find()) {
                String name = m.group(1);
                if (LanguageStyleService.STD_SHADOWABLE.contains(name)) {
                    return java.util.Optional.of("- 고칠 방향(이름 충돌): 클래스에 '" + name + "' 멤버가 있어 안에서 부른 " + name + "(...) 가 멤버로 잡혔습니다. 표준 함수는 std::" + name + " 으로 부르세요(멤버와 이름이 겹치는 호출만 std:: 를 붙이고 나머지는 using namespace std; 를 그대로 씁니다)");
                }
            }
        }
        return java.util.Optional.empty();
    }

    /** 번역본 하나를 검사한다: 언어별 기존 실행 검사 + 동일성 검사. 통과하지 못한 검사를 돌려준다(비면 통과) */
    List<GenCheckResultDto> verify(TaskGenRequest form, DevDraftDto java, EquivalenceCheckService.Runs javaRuns, DevDraftDto target, CodeRunner runner) {
        List<GenCheckResultDto> failed = new ArrayList<>();
        if (LanguageRuleService.of(target) == SourceLanguage.CPP) {
            GenCheckResultDto header = CppHeaderService.check(target);
            if (header.needsRegeneration()) return List.of(header);
        }
        DevRunService targetRun = new DevRunService(runner, target);
        for (GenCheckService<DevDraftDto> c : DevCheckService.forDraft(runner, target, form, targetRun)) {
            if (!EXECUTION_CHECKS.contains(c.name())) continue;
            GenCheckResultDto r = c.run(target);
            if (r.needsRegeneration()) failed.add(r);
        }
        if (!failed.isEmpty() && failed.stream().anyMatch(c -> DevCheckService.FORMAT.equals(c.name()))) return failed;
        EquivalenceCheckService.Runs targetRuns = runs(targetRun);
        EquivalenceCheckService.check(java, javaRuns, target, targetRuns).stream().filter(GenCheckResultDto::needsRegeneration).forEach(failed::add);
        return failed;
    }

    /**
     * 출력 비교형 번역본 하나를 검사한다: (C++) 헤더 선언, 결함·정답 힌트 주석, M8 같은 입력 → 같은 출력(정답은 기대 출력과, 시작 코드는 Java 시작 코드 출력과 줄마다 같음, 재현성, 시간). 다른 풀이·오답은 번역하지 않으므로 검사하지 않는다.
     * 테스트 이름·입력값·API 모양 비교는 하지 않는다(Main 을 코드로 만들어 API 는 컴파일로 확인). 통과하지 못한 검사를 돌려준다(비면 통과)
     */
    List<GenCheckResultDto> verifyOutput(OutputRunService javaRuns, DevDraftDto target, CodeRunner runner) {
        if (LanguageRuleService.of(target) == SourceLanguage.CPP) {
            GenCheckResultDto header = CppHeaderService.check(target);
            if (header.needsRegeneration()) return List.of(header);
        }
        List<GenCheckResultDto> failed = new ArrayList<>();
        for (GenCheckService<DevDraftDto> c : DevCheckService.forDraft(runner, target, null, null)) {
            if (!DevCheckService.NO_HINT.equals(c.name())) continue;
            GenCheckResultDto r = c.run(target);
            if (r.needsRegeneration()) failed.add(r);
        }
        EquivalenceCheckService.output(javaRuns, new OutputRunService(runner, target)).stream().filter(GenCheckResultDto::needsRegeneration).forEach(failed::add);
        return failed;
    }

    private static EquivalenceCheckService.Runs runs(DevRunService runs) {
        return new EquivalenceCheckService.Runs(runs.startHidden(), runs.solved(), runs.wrongRuns().stream().map(DevRunService.WrongRun::result).toList());
    }

    private static String clip(String s) {
        return clip(s, PROBLEM_CHARS);
    }

    private static String clip(String s, int max) {
        return s == null ? "" : s.length() > max ? s.substring(0, max) + "…" : s;
    }
}
