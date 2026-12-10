package com.pair.domain.taskgen.service;

import com.pair.domain.taskgen.dto.GenCheckResultDto;
import com.pair.domain.taskgen.dto.StageUsageDto;
import com.pair.domain.taskgen.service.TaskPipelineService.Stage;
import com.pair.global.config.TaskGenProperties;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 생성 작업 하나의 다시 만들기 예산과 비용 어림(생성 작업마다 새로 만든다).
 * 예산: 글 문제 2번 + 테스트·정답 문제 2번(종류별로 따로), 설계도부터 새로 1번(비용 상한 안에서만). 최대 5번.
 * 그래도 안 되면 실패 이유와 함께 검수 전(HIDDEN)으로 저장한다.
 */
final class RegenBudgetService {

    static final int MAX_TEXT_REGENS = 2;
    static final int MAX_TEST_REGENS = 2;
    static final int MAX_RESTARTS = 1;
    /** 설계도 형식 조기 재시작(코드 검사 전)은 일반 재시작과 따로 센다(13차 welfare: 조기 재시작이 예산을 먼저 써 사례 단계 실패에서 멈춤) */
    static final int MAX_EARLY_RESTARTS = 1;
    /** 설계도가 출력 한도에서 끊겨 이어 만들기: 재시작 예산과 따로 최대 1번 */
    static final int MAX_BLUEPRINT_RESUMES = 1;

    /** 다음 다시 만들기 방법 */
    enum Redo {
        /** 실패를 낸 단계만 다시 */
        STAGES,
        /** 설계도부터 다시 */
        RESTART,
        /** 예산이 다했다: 더 만들지 않고 저장 */
        STOP
    }

    private final TaskGenProperties props;
    private final double cap;
    private final double baseCap;
    private final String capMode;
    private int textRegens, testRegens, restarts, stageRegens, earlyRestarts, blueprintResumes;
    private final List<Map<String, Object>> costEstimates = new ArrayList<>();
    private boolean capStopped;
    private String capDetail = "";
    /** 직전 시도의 실패 서명(검사 이름 + 설명)과, 같은 실패가 연달아 나온 시도 수(첫 실패 포함) */
    private Set<String> lastFailures = Set.of();
    private int sameStreak;
    static final int KEY_GATE_FAIL_STOP = 3;
    private int keyGateFails;
    private String sameFailDetail;

    /**
     * cap: 이 작업에 적용하는 비용 상한($, report cost.capUsd 에 남는다). baseCap: 직군·제한시간별 기준 상한(배치 기준).
     * capMode: NOW(즉시, 기준 상한에 배수를 곱함) 또는 BATCH(기준 그대로)
     */
    RegenBudgetService(TaskGenProperties props, double cap, double baseCap, String capMode) {
        this.props = props;
        this.cap = cap;
        this.baseCap = baseCap;
        this.capMode = capMode;
    }

    /** report cost.capBasis: 어떤 기준으로 상한을 계산했는지 */
    Map<String, Object> capBasis() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("mode", capMode);
        m.put("baseCapUsd", baseCap);
        m.put("multiplier", baseCap > 0 ? GenReportService.round4(cap / baseCap) : 1.0);
        return m;
    }

    double cap() {
        return cap;
    }

    boolean capStopped() {
        return capStopped;
    }

    String capDetail() {
        return capDetail;
    }

    List<Map<String, Object>> costEstimates() {
        return costEstimates;
    }

    /**
     * 실패를 낸 단계만(종류별 예산 안에서), 설계도 문제거나 예산이 다했으면 설계도부터(1번), 그것도 다했으면 멈춤.
     * natural: 실패가 설계도 문제를 가리킴. kinds: 실패의 종류(text·test)
     */
    Redo decide(boolean staged, boolean natural, Set<String> kinds) {
        boolean textLeft = textRegens < MAX_TEXT_REGENS, testLeft = testRegens < MAX_TEST_REGENS;
        boolean byStage = staged && !natural && kinds.stream().allMatch(k -> k.equals("text") ? textLeft : testLeft);
        if (byStage) return Redo.STAGES;
        return restarts >= MAX_RESTARTS ? Redo.STOP : Redo.RESTART;
    }

    /** 정한 방법으로 다시 만들기로 했으니 예산에서 뺀다 */
    void use(Redo redo, Set<String> kinds) {
        if (redo == Redo.STAGES) {
            stageRegens++;
            if (kinds.contains("text")) textRegens++;
            if (kinds.contains("test")) testRegens++;
        } else restarts++;
    }

    /** 작성·문항 글은 글 예산, 시작 코드·정답 쪽·관련 적은 자료는 테스트 예산, 설계도는 처음부터 예산 */
    boolean canResume(Stage stage) {
        return switch (kindOf(stage)) {
            case 0 -> textRegens < MAX_TEXT_REGENS;
            case 1 -> testRegens < MAX_TEST_REGENS;
            default -> blueprintResumes < MAX_BLUEPRINT_RESUMES; // 설계도가 끊겨 이어 만드는 것은 설계도부터 새로 하는 예산(재시작)을 쓰지 않는다
        };
    }

    /** 이어 만들기로 했으니 해당 예산에서 뺀다(단계 다시 만들기 횟수에는 넣지 않는다) */
    void useResume(Stage stage) {
        switch (kindOf(stage)) {
            case 0 -> textRegens++;
            case 1 -> testRegens++;
            default -> blueprintResumes++;
        }
    }

    boolean canEarlyRestart() {
        return earlyRestarts < MAX_EARLY_RESTARTS;
    }

    void useEarlyRestart() {
        earlyRestarts++;
    }

    private static int kindOf(Stage stage) {
        return stage == Stage.BLUEPRINT ? 2 : stage == Stage.WRITING || stage == Stage.QUESTIONS ? 0 : 1;
    }

    /**
     * 다음 다시 만들기 비용 = 다시 돌 단계들이 바로 앞 시도에서 쓴 비용 + 검사 비용(다시 돌 단계를 모르면 처음부터 만든 비용).
     * 어림 근거를 costEstimates 에 남기고, 지금까지 쓴 비용과 합쳐 상한을 넘으면 true(capDetail 에 이유를 적는다)
     */
    boolean overCap(int attempt, List<String> planned, List<StageUsageDto> usage, double createCost, double checkCost, double spent,
            List<GenCheckResultDto> failed) {
        Map<String, Double> stageUsd = new LinkedHashMap<>();
        for (String st : planned) stageUsd.put(st, lastStageCost(usage, st));
        double regenCost = planned.isEmpty() ? createCost : stageUsd.values().stream().mapToDouble(Double::doubleValue).sum();
        double estimate = regenCost + checkCost;
        Map<String, Object> est = new LinkedHashMap<>();
        est.put("attempt", attempt);
        est.put("method", planned.isEmpty() ? "처음부터 만든 비용 + 검사 비용" : "다시 돌 단계가 바로 앞 시도에서 쓴 비용 + 검사 비용");
        est.put("stages", planned);
        est.put("stageUsd", stageUsd.entrySet().stream().collect(Collectors.toMap(Map.Entry::getKey, e -> GenReportService.round4(e.getValue()), (a, b) -> a, LinkedHashMap::new)));
        est.put("regenUsd", GenReportService.round4(regenCost));
        est.put("checkUsd", GenReportService.round4(checkCost));
        est.put("spentUsd", GenReportService.round4(spent));
        est.put("estimateUsd", GenReportService.round4(estimate));
        // 설계도를 다시 돌리지 않는 단계 다시 만들기(필러만 등)는 이미 쓴 설계도 비용(부분 수정 포함)을 세지 않는다: 비싼 설계도가 상한을 먹었다고 싼 필러 재시도까지 막지 않는다
        double blueprintSpent = !planned.isEmpty() && !planned.contains(Stage.BLUEPRINT.name()) ? blueprintCost(usage) : 0;
        if (blueprintSpent > 0) est.put("blueprintExcludedUsd", GenReportService.round4(blueprintSpent));
        double counted = Math.max(0, spent - blueprintSpent);
        costEstimates.add(est);
        if (counted + estimate <= cap) return false;
        capStopped = true;
        capDetail = String.format(java.util.Locale.ROOT, "지금까지 $%.2f, 다음 다시 만들기 예상 $%.2f → 상한 $%.2f 초과. 마지막 실패: %s", counted, estimate, cap,
                failed.stream().map(c -> c.name() + ": " + TaskGeneratorService.clip(c.detail())).collect(Collectors.joining(" / ")));
        return true;
    }

    /** 설계도 호출(BLUEPRINT, BLUEPRINT:PATCH)에 쓴 비용 합($) */
    private double blueprintCost(List<StageUsageDto> usage) {
        return usage.stream().filter(u -> u.stage().equals(Stage.BLUEPRINT.name()) || u.stage().startsWith(Stage.BLUEPRINT.name() + ":"))
                .mapToDouble(u -> StageCallService.cost(props, u)).sum();
    }

    /** stage 를 마지막으로 부른 호출 하나의 비용($). 부른 적 없으면 0 */
    private double lastStageCost(List<StageUsageDto> usage, String stage) {
        for (int i = usage.size() - 1; i >= 0; i--) {
            StageUsageDto u = usage.get(i);
            if (u.stage().equals(stage)) return StageCallService.cost(props, u);
        }
        return 0;
    }

    /**
     * 이번 시도의 실패를 기록하고, 같은 실패 반복으로 멈춰야 하면 true(sameFailDetail 에 이유를 남긴다).
     * 같은 실패: 직전 시도의 실패가 모두 같은 이름과 같은 설명으로 다시 나옴(= 고쳐진 것이 없고 실패 집합이 줄지 않음).
     * 설명은 공백만 정리하고 그대로 비교한다(숫자나 사례 이름이 달라지면 다른 실패로 본다: 통과 가능성이 남은 시도를 멈추지 않도록 보수적으로).
     * 이런 시도가 props.sameFailStop() 번 연달아 나오면 멈춘다. 0 이면 끔
     */
    boolean sameFailureAgain(List<GenCheckResultDto> failed) {
        Set<String> now = failed.stream().map(RegenBudgetService::signature).collect(Collectors.toCollection(java.util.LinkedHashSet::new));
        boolean same = !lastFailures.isEmpty() && now.containsAll(lastFailures);
        sameStreak = same ? sameStreak + 1 : 1;
        lastFailures = now;
        int limit = props.sameFailStop();
        // 정답 키 점검이 시도 3번에서 실패하면(사이에 다른 검사가 끼어도) 답 노출 점검과 번갈아 반대로 요구하는 교착으로 보고 멈춘다(8차 regional-appointment)
        if (failed.stream().anyMatch(c -> TaskPipelineService.KEY_GATE.equals(c.name()))) keyGateFails++;
        if (limit != 0 && keyGateFails >= KEY_GATE_FAIL_STOP) {
            sameFailDetail = "정답 키 점검이 시도 " + keyGateFails + "번 실패해 남은 시도를 쓰지 않음: "
                    + failed.stream().map(c -> c.name() + ": " + TaskGeneratorService.clip(c.detail())).collect(Collectors.joining(" / "));
            return true;
        }
        if (limit == 0 || sameStreak < limit) return false;
        sameFailDetail = "시도 " + sameStreak + "번 연달아 같은 이유로 실패해 남은 시도를 쓰지 않음: "
                + failed.stream().map(c -> c.name() + ": " + TaskGeneratorService.clip(c.detail())).collect(Collectors.joining(" / "));
        return true;
    }

    /** 같은 실패 반복으로 멈췄으면 그 이유, 아니면 null */
    String sameFailDetail() {
        return sameFailDetail;
    }

    /**
     * 설계도를 다시 받아도 고쳐지지 않는 검사만 걸렸는가: 날짜, 문서 구조, 관련 적은 문서(필러), 자료 전체 분량.
     * 이런 실패는 글, 필러 단계 예산을 다 쓴 뒤에도 설계도 재시작(비용이 가장 큼)으로 가지 않고 멈춘다(19차: 필러 문장 하나, 표 한 줄 초과로 설계도부터 다시 받았다)
     */
    static boolean softOnly(List<GenCheckResultDto> failed) {
        return !failed.isEmpty() && failed.stream().allMatch(c -> BizDocDateGuardService.CHECK.equals(c.name()) || BizCheckService.isShape(c.name())
                || c.name().endsWith(BizPipelineService.FILLER_SUFFIX) || TaskPipelineService.M6_TOTAL_CHECK.equals(c.name()) || c.stages().equals(List.of("FILLER")));
    }

    private String restartSkipped;

    /** 설계도 재시작 대신 멈춘 이유를 report gates.budget 에 남긴다 */
    void noteRestartSkipped(List<GenCheckResultDto> failed) {
        restartSkipped = "예산을 다 쓴 뒤 남은 실패가 설계도로 고쳐지지 않는 종류(날짜, 문서 구조, 필러)뿐이라 설계도 재시작 없이 멈춤: "
                + failed.stream().map(c -> c.name() + ": " + TaskGeneratorService.clip(c.detail())).collect(Collectors.joining(" / "));
    }

    private boolean lifted;
    private List<String> falseAlarms = List.of();

    /**
     * 같은 실패 반복 정지를 한 번만 미룬다("올림": 글 단계 실패면 설계도 사실을 부분 수정해 다시 돈다, 예산 밖). 정지 이유가 같은 실패 연속이 아니거나(정답 키 교착 등) 이미 한 번 했으면 false.
     * 미루면 정지 이유를 지우고 연속 횟수를 1로 돌린다: 올린 뒤에도 같은 이유로 실패하면 그때 멈춘다
     */
    boolean lift() {
        if (lifted || sameFailDetail == null || keyGateFails >= KEY_GATE_FAIL_STOP) return false;
        lifted = true;
        sameFailDetail = null;
        sameStreak = 1;
        return true;
    }

    /** 같은 실패로 멈추는데 검사가 지목한 문장이 글에 정규화하면 실제 있으면(sentences) 검사 오탐 의심으로 정지 이유에 덧붙이고 report 에 남긴다 */
    void noteFalseAlarm(List<String> sentences) {
        if (sentences.isEmpty() || sameFailDetail == null) return;
        falseAlarms = List.copyOf(sentences);
        sameFailDetail += " [검사 오탐 의심: 검사가 지목한 문장이 글에 실제 들어 있음: " + String.join(" / ", sentences.stream().map(TaskGeneratorService::clip).toList()) + "]";
    }

    private static final java.util.regex.Pattern CASE_NAME = java.util.regex.Pattern.compile("(?<![A-Za-z0-9])Q\\d+");

    /**
     * 검사 이름과 실패한 사례 이름(Q1 …)이 같으면 같은 실패로 본다(설명 속 숫자만 달라지는 반복을 일찍 멈춘다, 10차 380: 기준 180일과 270일로 6번).
     * 설명에 사례 이름이 없으면 설명 전체를 비교한다(이유가 바뀐 정상 재시도를 막지 않게)
     */
    private static String signature(GenCheckResultDto c) {
        String detail = c.detail() == null ? "" : c.detail().strip().replaceAll("\\s+", " ");
        java.util.Set<String> cases = new java.util.TreeSet<>();
        java.util.regex.Matcher m = CASE_NAME.matcher(detail);
        while (m.find()) cases.add(m.group());
        return c.name() + "|" + (cases.isEmpty() ? detail : String.join(",", cases));
    }

    /** report gates.budget: 종류별로 쓴 다시 만들기(글 문제 text, 테스트·정답 문제 test, 설계도부터 restarts) */
    Map<String, Object> budgetRecord() {
        Map<String, Object> budget = new LinkedHashMap<>();
        budget.put("textRegens", textRegens);
        budget.put("maxTextRegens", MAX_TEXT_REGENS);
        budget.put("testRegens", testRegens);
        budget.put("maxTestRegens", MAX_TEST_REGENS);
        budget.put("stageRegens", stageRegens);
        budget.put("restarts", restarts);
        budget.put("maxRestarts", MAX_RESTARTS);
        if (blueprintResumes > 0) budget.put("blueprintResumes", blueprintResumes);
        if (lifted) budget.put("lifted", true);
        if (!falseAlarms.isEmpty()) budget.put("checkFalseAlarmSuspected", falseAlarms);
        if (sameFailDetail != null) budget.put("sameFailStopped", sameFailDetail);
        if (restartSkipped != null) budget.put("restartSkipped", restartSkipped);
        return budget;
    }
}
