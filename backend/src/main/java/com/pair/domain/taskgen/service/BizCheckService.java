package com.pair.domain.taskgen.service;

import static com.pair.domain.taskgen.service.GenTextService.nz;
import static com.pair.domain.taskgen.service.GenTextService.shorten;
import static com.pair.domain.taskgen.service.BizNumbersService.trim;
import static com.pair.domain.taskgen.service.GenCheckService.ok;
import static com.pair.domain.taskgen.service.GenCheckService.fail;
import static com.pair.domain.taskgen.service.GenCheckService.warnResult;
import static com.pair.domain.taskgen.service.GenTextService.blank;
import com.pair.domain.taskgen.dto.BizDraftDto;
import com.pair.domain.taskgen.dto.BlueprintDto;
import com.pair.domain.taskgen.dto.GenCheckResultDto;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/** 비개발 과제 검사 16개 (설계 6장 + 검수 결과로 더한 3개 + E2·E3 검사 2개 +) */
public final class BizCheckService {

    // 기준 문서(pAIr-docs 설계/좋은_과제_기준.md) 번호 대응.
    // 참고 지표(AI 단독 풀이)는 합격·불합격이 아니라 BizSoloSolveService 가 afterChecks 로 기록만 한다.
    static final String FORMAT = "형식"; // M1 전제(5장 형식, 문항 구성)
    static final String CSV = "CSV 형식"; // M1 전제
    static final String CALC = "단답형 검산"; // M1, E4(모든 계산을 자료의 숫자로 다시 할 수 있다)
    static final String CALC_NUMBERS = "계산식 숫자가 자료에 있음"; // M1, E4(계산에 쓰는 값은 응시자가 자료·문항에서 찾을 수 있다)
    static final String SOURCES = "근거 문서 2개 이상"; // M1, E4, Q4
    static final String TRAP = "함정 근거가 자료에 있음"; // E3, Q3(함정의 근거가 자료에 사실로 있다)
    static final String LEAK = "정답 노출 없음"; // M5(3장 경계: 설명·요구사항에 정답 수치)
    static final String SOLVE = "다른 회사 모델이 풀기"; // M1(풀 수 있는지)
    static final String WRONG_ANSWERS = "단답 오답이 인정 답안과 다름"; // M2(인정 답안), M3(오답이 함정 값)
    static final String FOLLOW_UP = "후속 질문이 과제에 맞음"; // E5, M5
    static final String CONCLUSION = "함정이 결론을 바꿈"; // M3
    static final String JUDGMENT = "판단 지점과 근거가 자료에 있음"; // E2, M4(존재·근거 위치만 자동 확인, 적절성은 검수)
    static final String HIDDEN_FLAW = "숨은 결함이 답·결론을 가름"; // E3, M3
    /** 정답이 CSV 칸 값 그대로일 때의 문구: 정답 쪽이 아니라 설계도(함정·정의)를 고쳐야 해서 BizPipelineService 가 이 문구로 설계도로 보낸다 */
    static final String CELL_SAME = "CSV 칸 값 그대로입니다(계산·대조가 필요 없어 함정이 사라짐)";
    static final String TRAP_QUESTION = "함정 문항이 자료 대조를 요구함"; // E3, M3 (단순 조회·같은 계산 반복 금지)
    static final String CSV_SIZE = "CSV가 짧은 값 표임"; // M6 (CSV 에 메모 문장 칸·과한 행이 들어가면 필요한 묶음이 한도를 넘는다)
    static final String CSV_COPY = "문서가 CSV를 옮겨 적지 않음"; // M6, Q4 (한 문서로 풀리면 CSV·다른 문서가 필요 없다)
    static final String TRAP_REPEAT = "같은 함정 단답이 많지 않음"; // M3, Q3 (같은 함정 계산을 반복하는 단답: 하나를 알면 다 맞힘)
    static final String ROUND_WORDING = "단답 자릿수 지시가 정답과 맞음"; // M1, M2 (문항이 소수 N째 자리를 요구하는데 정답은 정수: 모순)

    private static final Pattern NAME = Pattern.compile("자료/[\\p{L}\\p{N}_ ()\\-]+\\.(csv|pdf)");
    private static final ObjectMapper JSON = PlainJsonService.MAPPER;

    private BizCheckService() {}

    /** 이 Draft 하나를 위한 검사 목록. 표와 형식 검사 결과를 검사끼리 나눠 쓴다 */
    static List<GenCheckService<BizDraftDto>> forDraft(PdfService pdf, TaskGenSolverService solver, String solverModel, BizDraftDto draft) {
        return forDraft(pdf, solver, solverModel, draft, 60);
    }

    /** minutes: 제한 시간(20/40/60). 문항 개수 기준이 시간에 따라 다르다 */
    static List<GenCheckService<BizDraftDto>> forDraft(PdfService pdf, TaskGenSolverService solver, String solverModel, BizDraftDto draft, int minutes) {
        return forDraft(pdf, solver, solverModel, draft, minutes, true);
    }

    /** withSolve=false 면 다른 회사 모델이 풀기(SOLVE, 가장 비싼 검사)를 빼고 돌린다. 생성기는 품질 게이트를 다 통과한 뒤 solveOnly 로 따로 부른다 */
    static List<GenCheckService<BizDraftDto>> forDraft(PdfService pdf, TaskGenSolverService solver, String solverModel, BizDraftDto draft, int minutes, boolean withSolve) {
        List<GenCheckService<BizDraftDto>> all = allChecks(pdf, solver, solverModel, draft, minutes);
        return withSolve ? all : all.stream().filter(c -> !c.name().equals(SOLVE)).toList();
    }

    /** 다른 회사 모델이 풀기 하나만(관련 적은 자료를 뺀 draft 를 넘기면 필요한 자료만으로 풀린다는 M1·M6 확인도 된다) */
    static GenCheckService<BizDraftDto> solveOnly(PdfService pdf, TaskGenSolverService solver, String solverModel, BizDraftDto draft, int minutes) {
        return allChecks(pdf, solver, solverModel, draft, minutes).stream().filter(c -> c.name().equals(SOLVE)).findFirst().orElseThrow();
    }

    private static List<GenCheckService<BizDraftDto>> allChecks(PdfService pdf, TaskGenSolverService solver, String solverModel, BizDraftDto draft, int minutes) {
        Ctx ctx = new Ctx(pdf, draft, minutes);
        return List.of(
                check(FORMAT, d -> ctx.problem != null ? formatFail(ctx.problem) : ctx.soft != null ? formatFail(ctx.soft) : ok("필수 항목과 경로가 모두 맞습니다.")),
                check(CSV, d -> {
                    if (ctx.problem != null) return skipped();
                    for (var e : ctx.tables.all().entrySet()) {
                        Set<Integer> sizes = new LinkedHashSet<>();
                        e.getValue().forEach(r -> sizes.add(r.size()));
                        if (e.getValue().size() < 2) return fail(e.getKey() + " 에 데이터 행이 없습니다.");
                        if (sizes.size() > 1) return fail(e.getKey() + " 의 행마다 칸 수가 다릅니다 " + sizes);
                    }
                    return ok("CSV " + ctx.tables.all().size() + "개의 칸 수가 모두 같습니다.");
                }),
                check(CSV_SIZE, d -> {
                    if (ctx.problem != null) return skipped();
                    return csvSize(d);
                }),
                check(CALC, d -> {
                    if (ctx.problem != null) return skipped();
                    List<String> bad = new ArrayList<>();
                    int n = 0;
                    for (var q : d.questions()) {
                        if (q.type() != BizDraftDto.Type.SHORT) continue;
                        n++;
                        try {
                            double got = CalcParserService.eval(q.calc(), ctx.tables);
                            Double want = BizTableService.num(q.accepted().getFirst());
                            if (!close(got, want)) bad.add("'" + shorten(q.content()) + "' 계산 " + trim(got) + " ≠ 인정 답안 " + q.accepted().getFirst());
                        } catch (IllegalArgumentException e) {
                            bad.add("'" + shorten(q.content()) + "' " + e.getMessage());
                        }
                    }
                    return bad.isEmpty() ? ok("단답형 " + n + "개 모두 계산식 결과와 인정 답안이 같습니다.") : fail(String.join(" / ", bad));
                }),
                check(CALC_NUMBERS, d -> {
                    if (ctx.problem != null) return skipped();
                    return calcNumbers(d, ctx.visibleCorpus());
                }),
                check(SOURCES, d -> {
                    if (ctx.problem != null) return skipped();
                    List<String> bad = new ArrayList<>();
                    int i = 0;
                    for (var q : d.questions()) {
                        i++;
                        String p = sourceProblem(q, ctx);
                        if (p != null) bad.add("문항 " + i + ": " + p);
                    }
                    return bad.isEmpty() ? ok("문항 " + d.questions().size() + "개 모두 근거 문서가 2개 이상이고 경로·쪽이 있습니다.") : fail(String.join(" / ", bad));
                }),
                check(TRAP, d -> {
                    if (ctx.problem != null) return skipped();
                    String ev = squashKeepCase(d.trap().evidence().strip().replaceAll("(?:^[\"'“”‘’]+)|(?:[\"'“”‘’]+$)", ""));
                    if (ev.length() < 8) return fail("함정 근거 문장이 너무 짧습니다.");
                    return squashKeepCase(ctx.corpus()).contains(ev) ? ok("함정 근거 문장이 자료에 그대로 있습니다.")
                            : fail("함정 근거 문장을 자료(문서·CSV)에서 찾지 못했습니다: " + shorten(d.trap().evidence()));
                }),
                check(LEAK, d -> {
                    if (ctx.problem != null) return skipped();
                    // 시험 시간 안내("60분 동안")는 정답이 아니므로 빼고 본다
                    String brief = String.join(" ", d.description()) + " " + String.join(" ", d.requirements());
                    brief = brief.replaceAll("\\d+분\\s*동안", "");
                    // 작성 단계가 반드시 쓰는 문구("근거 3개 이상", "1페이지")의 숫자도 정답이 아니다
                    brief = brief.replaceAll("\\d+\\s*(개|가지|페이지|쪽|문단|줄|건)\\s*(이상|이내|이하|씩)?", "");
                    for (var q : d.questions()) {
                        if (q.type() != BizDraftDto.Type.SHORT) continue;
                        String a = q.accepted().getFirst().strip();
                        if (a.matches("\\d{1,2}") && Integer.parseInt(a) <= 10) continue; // 10 이하 작은 정수는 일반 문장에 흔해 정답 노출로 보지 않는다
                        if (Pattern.compile("(?<![\\d.])" + Pattern.quote(a) + "(?![\\d.])").matcher(brief).find()) {
                            return fail("설명·요구사항에 단답형 정답 수치 '" + a + "' 가 들어 있습니다.");
                        }
                    }
                    return ok("설명·요구사항에 단답형 정답 수치가 없습니다.");
                }),
                check(SOLVE, d -> {
                    if (ctx.problem != null) return skipped();
                    String text;
                    try {
                        text = solver.solve(solverModel, solvePrompt(d));
                    } catch (RuntimeException e) {
                        return GenCheckResultDto.unverified(SOLVE, "풀이 모델 호출 실패(검사 못 함): " + e.getMessage());
                    }
                    List<String> answers = parseAnswers(text);
                    if (answers == null) return fail("풀이 모델 답변에서 answers JSON 을 찾지 못했습니다.");
                    List<String> wrong = new ArrayList<>();
                    List<String> trapWorked = new ArrayList<>();
                    List<String> singleWrong = new ArrayList<>();
                    Set<Integer> trapQs = trapQuestionNumbers(d);
                    List<Double> trapValues = trapValues(d);
                    for (int i = 0; i < d.questions().size(); i++) {
                        var q = d.questions().get(i);
                        String a = i < answers.size() ? answers.get(i) : null;
                        boolean right;
                        if (q.type() == BizDraftDto.Type.SINGLE) {
                            int pick = a == null || !a.strip().matches("\\d+") ? 0 : Integer.parseInt(a.strip());
                            right = pick >= 1 && pick <= q.choices().size() && q.choices().get(pick - 1).correct();
                        } else {
                            Double got = BizTableService.num(a);
                            right = q.accepted().stream().anyMatch(x -> close(got, BizTableService.num(x)));
                        }
                        if (!right) {
                            Double got = q.type() == BizDraftDto.Type.SHORT ? BizTableService.num(a) : null;
                            boolean trapValue = q.type() == BizDraftDto.Type.SHORT
                                    ? q.commonWrongAnswers() != null && q.commonWrongAnswers().stream().anyMatch(w -> close(got, BizTableService.num(w.value())))
                                    : trapQs.contains(i + 1) || pickedTrapChoice(q, a, trapValues);
                            if (trapValue) trapWorked.add("Q" + (i + 1) + "(풀이 " + a + ")");
                            else if (q.type() == BizDraftDto.Type.SINGLE) singleWrong.add("Q" + (i + 1) + "(풀이 " + a + ")");
                            else wrong.add("Q" + (i + 1) + "(풀이 " + a + ")");
                        }
                    }
                    // 함정이 둘 이상이면 하나에만 빠진 풀이가 설계도가 예상하지 못한 오답 보기를 고른다(결론 문항 등).
                    // 다른 문항에서 함정에 빠진 것이 보이면 그 객관식 오답도 함정 경로로 본다. 함정 흔적이 없으면 그대로 실패
                    if (!trapWorked.isEmpty()) trapWorked.addAll(singleWrong);
                    else wrong.addAll(singleWrong);
                    String note = trapWorked.isEmpty() ? "" : " (함정 값을 낸 문항 " + String.join(", ", trapWorked) + " 은 함정이 작동한 것으로 봄)";
                    return wrong.isEmpty() ? ok("풀이 모델이 함정이 아닌 문항을 모두 맞혔습니다." + note)
                            : fail("풀이 모델이 함정 값이 아닌 답을 낸 문항: " + String.join(", ", wrong) + ". 자료만으로 정답이 정해지지 않을 수 있습니다(자료 보강 필요)." + note);
                }),
                check(WRONG_ANSWERS, d -> {
                    if (ctx.problem != null) return skipped();
                    return wrongAnswers(d);
                }),
                check(FOLLOW_UP, d -> {
                    if (ctx.problem != null) return skipped();
                    return followUp(d);
                }),
                check(CONCLUSION, d -> {
                    if (ctx.problem != null) return skipped();
                    return conclusion(d);
                }),
                // 결과마다 등급이 다르다(옛 형식 필드 없음 = warn, 있는데 문제 = fail)
                ownLevel(JUDGMENT, d -> {
                    if (ctx.problem != null) return skipped();
                    return GenTextService.judgmentPoints(d.judgmentPoints(), ctx.visibleCorpus(), false);
                }),
                ownLevel(HIDDEN_FLAW, d -> {
                    if (ctx.problem != null) return skipped();
                    return hiddenFlaws(d);
                }),
                check(TRAP_QUESTION, d -> {
                    if (ctx.problem != null) return skipped();
                    return trapQuestions(d, ctx.corpus(), ctx.tables);
                }),
                check(CSV_COPY, d -> {
                    if (ctx.problem != null) return skipped();
                    return csvCopy(d);
                }),
                check(TRAP_REPEAT, d -> {
                    if (ctx.problem != null) return skipped();
                    return trapRepeat(d);
                }),
                check(ROUND_WORDING, d -> {
                    if (ctx.problem != null) return skipped();
                    return roundWording(d);
                }),
                check(BizPairService.PAIR_CONVERT, d -> {
                    if (ctx.problem != null) return skipped();
                    return BizPairService.convertiblePairs(d);
                }),
                check(BizPairService.CHOICE_ORIGIN, d -> {
                    if (ctx.problem != null) return skipped();
                    return BizPairService.choiceOrigin(d, ctx.tables);
                }));
    }

    /** CSV 글 칸 하나의 최대 글자 수, CSV 전체가 맥락 한도에서 차지해도 되는 비율 */
    static final int CSV_CELL_MAX = 30;
    static final double CSV_SHARE_MAX = 0.2;

    /**
     * CSV 는 숫자와 짧은 이름만 있는 값 표여야 한다: 글 칸이 30자를 넘으면(메모·확인 기록 문장) 실패(설계도부터).
     * 필요한 CSV 의 전체 크기(맥락 한도의 20%)는 설계도에서 이미 정해지므로 설계도 검사(BizBlueprintService.csvBudgetProblems)가 본다.
     * 관련 적은 CSV 의 크기는 관련 적은 자료 분량 계획과 코드 자르기(FillerService.csvTrimmed)가 맞춘다
     */
    static GenCheckResultDto csvSize(BizDraftDto d) {
        int total = 0;
        List<String> bad = new ArrayList<>();
        for (var f : d.csvFiles()) {
            String body = f.content() == null ? "" : f.content();
            total += body.length();
            for (String line : body.split("\\R")) {
                for (String cell : line.split(",", -1)) {
                    String v = cell.strip();
                    if (v.length() > CSV_CELL_MAX && !v.matches("[\\d.\\-]+")) {
                        bad.add(titleOf(f.path()) + " 칸 " + v.length() + "자: " + shorten(v));
                        break;
                    }
                }
                if (bad.size() >= 3) break;
            }
        }
        return bad.isEmpty() ? ok("CSV 가 짧은 값 표입니다(전체 " + total + "자).")
                : new GenCheckResultDto("", false, String.join(" / ", bad) + ". CSV 는 숫자와 짧은 이름 칸만 두고(메모·확인 기록 같은 문장 칸 금지), 문항에 필요한 행만 남기세요.",
                        GenCheckResultDto.FAIL, List.of("BLUEPRINT"));
    }

    /** 년도로 보이는 수(1900~2099)는 CSV 값으로 세지 않는다 */
    private static final Pattern YEAR = Pattern.compile("(19|20)\\d\\d");

    /**
     * 문서 하나가 CSV 숫자 값(세 자리 이상, 년도 제외)의 절반 이상을 그대로 담고 있으면 warn.
     * 그 문서만 읽어도 숫자가 다 있어 CSV·다른 문서를 대조할 필요가 없다.
     * 우선 알리기만 하고(warn) 다시 생성하지 않는다: 숫자를 사실 문장에 넣는 건 설계도라서 작성 단계만 다시 돌리면 못 고칠 수 있다
     */
    static GenCheckResultDto csvCopy(BizDraftDto d) {
        Set<String> values = new LinkedHashSet<>();
        for (var f : d.csvFiles()) {
            Matcher m = Pattern.compile("(?<![\\d.])\\d{3,}(?:\\.\\d+)?(?![\\d.])").matcher(f.content());
            while (m.find()) if (!YEAR.matcher(m.group()).matches()) values.add(m.group());
        }
        if (values.size() < 4) return ok("CSV 숫자 값이 " + values.size() + "개라 확인하지 않았습니다.");
        List<String> bad = new ArrayList<>();
        for (var doc : d.documents()) {
            String text = String.join("\n", doc.pages()).replaceAll("(?<=\\d),(?=\\d{3})", "");
            long hit = values.stream().filter(v -> Pattern.compile("(?<![\\d.])" + Pattern.quote(v) + "(?![\\d.])").matcher(text).find()).count();
            if (hit * 2 >= values.size()) bad.add(titleOf(doc.path()) + " " + hit + "/" + values.size());
        }
        return bad.isEmpty() ? ok("CSV 숫자 값 " + values.size() + "개를 절반 이상 옮겨 적은 문서가 없습니다.")
                : warnResult("문서가 CSV 숫자를 절반 이상 그대로 담고 있습니다(이 문서만 읽어도 풀릴 수 있음): " + String.join(", ", bad));
    }

    /** 같은 열 묶음(둘 이상)을 읽는 단답이 이 수를 넘으면 같은 함정 계산의 반복이다 */
    static final int MAX_SAME_TRAP_SHORTS = BizBlueprintService.MAX_SAME_TRAP_SHORTS;

    /** 계산식이 읽는 (파일, 열) 묶음. 열이 둘 미만이면 빈 집합(칸 하나 읽기는 같은 계산으로 보지 않는다) */
    static Set<String> columnSignature(String calc) {
        Set<String> cols = new java.util.TreeSet<>();
        if (calc == null) return cols;
        Matcher m = CALC_REF.matcher(calc);
        while (m.find()) cols.add(m.group(1) + "#" + m.group(3));
        return cols.size() >= 2 ? cols : new java.util.TreeSet<>();
    }

    /** values[i] 가 다른 값 둘 또는 셋의 합이나 차인가(작은 값은 우연히 같기 쉬워 100 미만은 보지 않는다) */
    static boolean isSumOfOthers(List<Double> values, int i) {
        Double target = values.get(i);
        if (target == null || Math.abs(target) < 100) return false;
        List<Double> others = new ArrayList<>();
        for (int k = 0; k < values.size(); k++) if (k != i && values.get(k) != null && Math.abs(values.get(k)) >= 10) others.add(values.get(k));
        for (int a = 0; a < others.size(); a++) {
            for (int b = a + 1; b < others.size(); b++) {
                if (close(target, others.get(a) + others.get(b)) || close(target, Math.abs(others.get(a) - others.get(b)))) return true;
                for (int c = b + 1; c < others.size(); c++) {
                    if (close(target, others.get(a) + others.get(b) + others.get(c))) return true;
                }
            }
        }
        return false;
    }

    /**
     * M3: 같은 함정 계산을 되풀이하는 단답. (1) 같은 열 묶음을 읽는 단답이 3개 이상, (2) 답이 다른 단답들의 합·차인 합산 문항이면 fail.
     * 단답을 새로 쓰는 일은 설계도의 문항 계획이라 설계도부터 다시 한다
     */
    static GenCheckResultDto trapRepeat(BizDraftDto d) {
        List<String> bad = new ArrayList<>();
        Map<Set<String>, List<Integer>> bySig = new LinkedHashMap<>();
        List<Double> values = new ArrayList<>();
        List<Integer> shortNo = new ArrayList<>();
        for (int i = 0; i < d.questions().size(); i++) {
            var q = d.questions().get(i);
            if (q.type() != BizDraftDto.Type.SHORT) continue;
            shortNo.add(i + 1);
            values.add(q.accepted().isEmpty() ? null : BizTableService.num(q.accepted().getFirst()));
            Set<String> sig = columnSignature(q.calc());
            if (!sig.isEmpty()) bySig.computeIfAbsent(sig, k -> new ArrayList<>()).add(i + 1);
        }
        bySig.forEach((sig, qs) -> {
            if (qs.size() > MAX_SAME_TRAP_SHORTS) bad.add("Q" + qs.stream().map(String::valueOf).collect(java.util.stream.Collectors.joining("·Q")) + " 가 같은 열(" + sig + ")로 같은 함정 계산을 되풀이합니다");
        });
        for (int k = 0; k < values.size(); k++) {
            if (isSumOfOthers(values, k)) bad.add("Q" + shortNo.get(k) + " 의 답이 다른 단답들의 합·차입니다(합산 문항)");
        }
        return bad.isEmpty() ? ok("같은 함정 계산을 되풀이하거나 합산하는 단답이 없습니다.")
                : fail(String.join(" / ", bad) + ". 같은 함정을 묻는 단답은 " + MAX_SAME_TRAP_SHORTS + "개까지, 나머지는 다른 계산이나 판단 문항으로 바꾸세요.")
                        .withStages(bad.stream().anyMatch(s -> s.contains("합산 문항")) ? "BLUEPRINT" : "ANSWER"); // 열 묶음은 정답 쪽 계산식에서 나오고, 합산은 설계도 사례의 답에서 나온다
    }

    private static final Pattern DECIMAL_WORDING = Pattern.compile("소수\\s*([첫둘셋])\\s*째\\s*자리");
    private static final Pattern CALC_ROUND = Pattern.compile("round\\(.*,\\s*(-?\\d)\\s*\\)\\s*$");

    /**
     * M1·M2: 단답 문구가 소수 N째 자리를 요구하는데 계산식의 round 자릿수가 다르면(정답은 정수 버림값 등) 문구와 정답이 모순이다.
     * 문구를 고치면 되므로 문항 글 단계를 다시 한다
     */
    static GenCheckResultDto roundWording(BizDraftDto d) {
        List<String> bad = new ArrayList<>();
        for (int i = 0; i < d.questions().size(); i++) {
            var q = d.questions().get(i);
            if (q.type() != BizDraftDto.Type.SHORT) continue;
            Matcher w = DECIMAL_WORDING.matcher(q.content());
            if (!w.find()) continue;
            int want = w.group(1).equals("첫") ? 1 : w.group(1).equals("둘") ? 2 : 3;
            Matcher r = CALC_ROUND.matcher(q.calc().strip());
            boolean intAnswer = q.accepted().stream().noneMatch(a -> a.contains("."));
            int digits = r.find() ? Integer.parseInt(r.group(1)) : -99;
            if ((digits != -99 && digits != want) || (digits == -99 && intAnswer && !q.accepted().isEmpty() && isWhole(q.accepted().getFirst()) && usesFloorTrick(q.calc()))) {
                bad.add("Q" + (i + 1) + " 문구는 소수 " + want + "째 자리를 요구하는데 정답 계산은 " + (digits == -99 ? "정수 처리" : "소수 " + digits + "자리") + "입니다");
            }
        }
        return bad.isEmpty() ? ok("단답 문구의 자릿수 지시가 정답과 맞습니다.")
                : fail(String.join(" / ", bad) + ". 반올림·자릿수 지시를 문구에서 빼고 '~에 기재되는 값'으로 물으세요.").withStages("QUESTIONS");
    }

    private static boolean isWhole(String s) {
        Double v = BizTableService.num(s);
        return v != null && v == Math.rint(v);
    }

    /** 계산식이 x-0.5·x+0.5 꼴로 반올림·버림을 흉내 내는가 */
    private static boolean usesFloorTrick(String calc) {
        return calc != null && calc.matches(".*[-+]\\s*0\\.5.*");
    }

    /** 계산식의 v(...) 조회 */
    private static final Pattern CALC_LOOKUP = Pattern.compile("v\\(\"[^\"]*\"\\s*,\\s*\"[^\"]*\"\\s*,\\s*\"[^\"]*\"\\s*\\)");
    /** round(식, 자릿수) 의 자릿수 */
    private static final Pattern ROUND_DIGITS = Pattern.compile(",\\s*\\d\\s*\\)");
    private static final Pattern CALC_LITERAL = Pattern.compile("(?<![\\w.])\\d+(?:\\.\\d+)?(?![\\w.])");
    /** 단위 바꾸기·기간에 흔히 쓰는 수(퍼센트, 천·만 단위, 12달, 365일 등)와 반올림용 0.5(x+0.5, x-0.5)는 자료에 없어도 된다 */
    private static final Set<String> CALC_UNIT = Set.of("0", "0.5", "1", "2", "7", "10", "12", "24", "30", "52", "60", "100", "365", "1000", "10000", "1000000");

    /**
     * 단답형 계산식에 v(...) 조회가 아닌 숫자를 직접 쓰면 그 숫자가 응시자에게 보이는 글(설명·요구사항·자료)이나 문항 문구에 있어야 한다.
     * 없으면 응시자는 그 값을 찾을 수 없어 정답이 정해지지 않는다. 퍼센트 표기 차이(0.25 ↔ 25)는 같은 값으로 본다
     */
    static GenCheckResultDto calcNumbers(BizDraftDto d, String visible) {
        List<String> bad = new ArrayList<>();
        for (int i = 0; i < d.questions().size(); i++) {
            var q = d.questions().get(i);
            if (q.type() != BizDraftDto.Type.SHORT || blank(q.calc())) continue;
            String where = (visible + "\n" + q.content()).replaceAll("(?<=\\d),(?=\\d{3})", "");
            String expr = ROUND_DIGITS.matcher(CALC_LOOKUP.matcher(q.calc()).replaceAll("V")).replaceAll(")");
            Set<String> missing = new LinkedHashSet<>();
            Matcher m = CALC_LITERAL.matcher(expr);
            while (m.find()) {
                String lit = m.group();
                var value = new java.math.BigDecimal(lit);
                if (CALC_UNIT.contains(plain(value))) continue;
                if (!appears(where, value) && !derivedFromVisible(where, value)) missing.add(lit);
            }
            if (!missing.isEmpty()) bad.add("Q" + (i + 1) + "(" + String.join(", ", missing) + ")");
        }
        return bad.isEmpty() ? ok("단답형 계산식의 숫자가 모두 자료나 문항에 있습니다.")
                : fail("정답 계산식에 응시자 자료·문항에 없는 숫자가 있습니다: " + String.join(", ", bad)
                        + ". 응시자가 그 값을 찾을 수 있게 자료(문서·CSV)에 사실로 넣으세요.");
    }

    /** 글 안에 그 값(또는 100 배·100 분의 1)이 숫자로 있는가 */
    private static boolean appears(String text, java.math.BigDecimal value) {
        var hundred = java.math.BigDecimal.valueOf(100);
        for (var v : List.of(value, value.multiply(hundred), value.movePointLeft(2))) {
            if (Pattern.compile("(?<![\\d.])" + Pattern.quote(plain(v)) + "(?!\\d|\\.\\d)").matcher(text).find()) return true;
        }
        return false;
    }

    /** 자료의 퍼센트 값에서 곧바로 나오는 상수(0.8 = 1 − 20퍼센트, 1.2 = 1 + 20퍼센트, 80 = 100 − 20)는 자료에 없어도 된다 */
    private static boolean derivedFromVisible(String text, java.math.BigDecimal value) {
        var hundred = java.math.BigDecimal.valueOf(100);
        var matcher = Pattern.compile("(?<![\\d.])(\\d+(?:\\.\\d+)?)\\s*(?:퍼센트|%)").matcher(text);
        while (matcher.find()) {
            var pct = new java.math.BigDecimal(matcher.group(1));
            var rate = pct.movePointLeft(2);
            for (var d : List.of(java.math.BigDecimal.ONE.subtract(rate), java.math.BigDecimal.ONE.add(rate), hundred.subtract(pct), hundred.add(pct))) {
                if (d.compareTo(value) == 0) return true;
            }
        }
        return false;
    }

    /** 끝의 0 을 뗀 보통 표기(25.00 → 25, 0.340 → 0.34) */
    private static String plain(java.math.BigDecimal v) {
        return v.stripTrailingZeros().toPlainString();
    }

    private static final Pattern NUMBER_IN_TEXT = Pattern.compile("\\d+(?:\\.\\d+)?");

    /** 글 속 숫자들(천 단위 쉼표는 뗀다) */
    static List<Double> numbersIn(String text) {
        List<Double> out = new ArrayList<>();
        if (text == null) return out;
        Matcher m = NUMBER_IN_TEXT.matcher(text.replaceAll("(?<=\\d),(?=\\d{3})", ""));
        while (m.find()) out.add(Double.parseDouble(m.group()));
        return out;
    }

    /** 이 과제의 함정이 만드는 값: 함정에 빠진 결론의 숫자와 단답형 흔한 오답 값 */
    static List<Double> trapValues(BizDraftDto d) {
        List<Double> out = new ArrayList<>();
        if (d.trap() != null) out.addAll(numbersIn(d.trap().wrongConclusion()));
        for (var q : d.questions()) {
            for (var w : nz(q.commonWrongAnswers())) {
                Double v = w == null ? null : BizTableService.num(w.value());
                if (v != null) out.add(v);
            }
        }
        return out;
    }

    /** 풀이가 고른 객관식 보기에 함정 값(같은 함정에서 나온 흔한 오답)이 들어 있는가: 설계도 caughtBy 가 이 문항을 안 가리켜도 함정이 작동한 것으로 본다 */
    static boolean pickedTrapChoice(BizDraftDto.QuestionDraft q, String answer, List<Double> trapValues) {
        if (q.type() != BizDraftDto.Type.SINGLE || answer == null || !answer.strip().matches("\\d+")) return false;
        int pick = Integer.parseInt(answer.strip());
        if (pick < 1 || pick > q.choices().size()) return false;
        for (Double n : numbersIn(q.choices().get(pick - 1).content())) {
            if (n >= 10 && trapValues.stream().anyMatch(t -> close(n, t))) return true;
        }
        return false;
    }

    /** 숨은 결함의 caughtBy 속 문항 번호("Q2", "문항 3") */
    private static final Pattern QUESTION_REF = Pattern.compile("(?:Q|문항\\s*)(\\d+)", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    /** 숨은 결함이 잡힌다고 한 문항 번호들(Q2 → 2) */
    static Set<Integer> trapQuestionNumbers(BizDraftDto d) {
        Set<Integer> trap = new LinkedHashSet<>();
        if (d.hiddenFlaws() != null) {
            for (var f : d.hiddenFlaws()) {
                if (f == null || f.caughtBy() == null) continue;
                Matcher m = QUESTION_REF.matcher(f.caughtBy());
                while (m.find()) trap.add(Integer.parseInt(m.group(1)));
            }
        }
        return trap;
    }

    /** 단답형마다 흔한 오답이 있어야 하고, 오답이 인정 답안과 같거나 0.5% 안이면 실패 */
    private static GenCheckResultDto wrongAnswers(BizDraftDto d) {
        List<String> bad = new ArrayList<>();
        int n = 0;
        for (var q : d.questions()) {
            if (q.type() != BizDraftDto.Type.SHORT) continue;
            n++;
            List<BizDraftDto.WrongAnswer> wrong = nz(q.commonWrongAnswers());
            if (wrong.isEmpty()) {
                bad.add("'" + shorten(q.content()) + "' 에 흔한 오답(commonWrongAnswers)이 없습니다");
                continue;
            }
            for (var w : wrong) {
                Double v = w == null ? null : BizTableService.num(w.value());
                if (v == null) {
                    bad.add("'" + shorten(q.content()) + "' 의 흔한 오답이 숫자가 아닙니다: " + (w == null ? null : w.value()));
                } else if (q.accepted().stream().anyMatch(a -> close(v, BizTableService.num(a)))) {
                    bad.add("'" + shorten(q.content()) + "' 의 흔한 오답 " + w.value() + " 가 인정 답안과 같아 정답으로 처리됩니다");
                }
            }
        }
        return bad.isEmpty() ? ok("단답형 " + n + "개의 흔한 오답이 모두 인정 답안과 다릅니다.") : fail(String.join(" / ", bad));
    }

    /** 계산식의 v("파일", "조건", "열") 하나 */
    private static final Pattern CALC_REF = Pattern.compile("v\\(\"([^\"]*)\"\\s*,\\s*\"([^\"]*)\"\\s*,\\s*\"([^\"]*)\"\\s*\\)");

    /**
     * 이 정답이 계산식이 읽는 칸 중 하나와 같은 값인가(계산이 사실상 그 칸을 그대로 읽는 것과 같아 함정이 사라짐).
     * 표 전체의 칸과 비교하면 누계·차이처럼 둥근 값이 많은 표에서 우연히 다른 칸과 같아 오탐이 난다.
     * 10 미만 정수는 우연히 같기 쉬워 보지 않는다.
     * 계산식이 서로 다른 칸을 둘 이상 읽으면 칸 하나를 읽는 문항이 아니라(여러 칸을 합산·대조) 결과가 우연히 한 칸과 같아도 통과한다
     */
    static boolean singleCellValue(Double answer, String calc, BizTableService tables) {
        if (answer == null || tables == null || calc == null || (answer == Math.rint(answer) && Math.abs(answer) < 10)) return false;
        Set<String> refs = new LinkedHashSet<>();
        Matcher counter = CALC_REF.matcher(calc);
        while (counter.find()) refs.add(counter.group().replaceAll("\\s+", ""));
        if (refs.size() >= 2) return false;
        Matcher m = CALC_REF.matcher(calc);
        while (m.find()) {
            try {
                if (close(answer, tables.value(m.group(1), m.group(2), m.group(3)))) return true;
            } catch (IllegalArgumentException e) {
            }
        }
        return false;
    }

    static GenCheckResultDto trapQuestions(BizDraftDto d, String corpus, BizTableService tables) {
        Set<Integer> trap = trapQuestionNumbers(d);
        String all = squashKeepCase(corpus);
        List<String> bad = new ArrayList<>();
        boolean cellSame = false;
        for (int i = 0; i < d.questions().size(); i++) {
            var q = d.questions().get(i);
            boolean isTrap = trap.contains(i + 1) || (q.type() == BizDraftDto.Type.SHORT && q.commonWrongAnswers() != null && !q.commonWrongAnswers().isEmpty());
            if (!isTrap) continue;
            if (q.type() == BizDraftDto.Type.SHORT) {
                String expr = CALC_LOOKUP.matcher(q.calc()).replaceAll("V")
                        .replaceAll("round\\(|,\\s*\\d+\\)|[()\\s]", "");
                if (expr.equals("V")) bad.add("Q" + (i + 1) + " 는 자료 칸 하나를 그대로 읽는 문항입니다");
                else if (!q.accepted().isEmpty() && singleCellValue(BizTableService.num(q.accepted().getFirst()), q.calc(), tables)) {
                    cellSame = true;
                    bad.add("Q" + (i + 1) + " 의 정답이 " + CELL_SAME);
                }
            } else {
                for (var c : q.choices()) {
                    String t = squashKeepCase(c.content());
                    if (c.correct() && t.length() >= 10 && all.contains(t)) bad.add("Q" + (i + 1) + " 의 정답 보기가 자료 문장 그대로입니다");
                }
            }
        }
        for (int i = 0; i < d.questions().size(); i++) {
            for (int j = i + 1; j < d.questions().size(); j++) {
                var a = d.questions().get(i);
                var b = d.questions().get(j);
                if (a.type() != BizDraftDto.Type.SHORT || b.type() != BizDraftDto.Type.SHORT) continue;
                if (squashKeepCase(a.calc()).equals(squashKeepCase(b.calc())) || close(BizTableService.num(a.accepted().getFirst()), BizTableService.num(b.accepted().getFirst()))) {
                    bad.add("Q" + (i + 1) + " 와 Q" + (j + 1) + " 가 같은 계산입니다");
                }
            }
        }
        return bad.isEmpty() ? ok("함정 문항이 자료 대조를 요구하고 같은 계산이 반복되지 않습니다.")
                : fail(String.join(" / ", bad) + ". 함정 문항은 서로 다른 자료 둘 이상을 대조해야 답이 나오게, 문항마다 다른 계산을 묻게 고치세요.").withStages(cellSame ? "BLUEPRINT" : "ANSWER");
    }

    /** 함정에 빠진 결론이 정답 결론과 같으면 fail(다시 생성), 결론 필드가 없으면 warn */
    static GenCheckResultDto conclusion(BizDraftDto d) {
        String right = d.trap().correctConclusion(), wrong = d.trap().wrongConclusion();
        if (blank(right) || blank(wrong)) return warnResult("trap.correctConclusion·wrongConclusion 이 없어 함정이 결론을 바꾸는지 확인하지 못했어요");
        if (normalize(right).equals(normalize(wrong))) {
            return fail("함정에 빠진 계산의 결론과 정답 결론이 같습니다(" + shorten(right) + "). 함정에 빠지면 추천안·통과 여부가 달라지도록 수치를 다시 정하세요.");
        }
        return ok("함정에 빠지면 결론이 달라집니다.");
    }

    private static String normalize(String s) {
        return s.replaceAll("[\\s\\p{Punct}。、·…]+", "").toLowerCase();
    }

    /** E5: 3번째 후속 질문이 과제 맞춤이어야 하고 함정 핵심어가 들어 있으면 안 된다 */
    private static GenCheckResultDto followUp(BizDraftDto d) {
        String q = d.followUps().get(2);
        List<String> hits = GenTextService.hits(d.trapKeywords(), q);
        if (!hits.isEmpty()) {
            return fail("3번째 후속 질문에 정답을 드러내는 말이 있습니다: " + hits.stream().map(h -> "'" + h + "'").toList()
                    + ". 핵심어 없이 검증 방법만 묻도록 고치세요.");
        }
        if (d.followUps().getFirst().strip().equals(q.strip()) || d.followUps().get(1).strip().equals(q.strip())) {
            return fail("3번째 후속 질문이 앞의 공용 질문과 같습니다. 이 과제의 함정에 맞춘 질문 1개를 쓰세요.");
        }
        return ok("3번째 후속 질문이 따로 있고 핵심어가 없습니다.");
    }

    /**
     * E3: 숨은 결함이 1개 이상 선언돼 있고, 결함마다 설명·대조 방법이 있으며, 결함을 놓치면 답이나 결론이 달라진다.
     * caughtBy 는 "Q2" 처럼 문항 번호나 "결론".
     */
    static GenCheckResultDto hiddenFlaws(BizDraftDto d) {
        if (d.hiddenFlaws() == null) return warnResult("hiddenFlaws 가 없는 옛 형식이라 숨은 결함이 답·결론을 가르는지 확인하지 못했어요");
        if (d.hiddenFlaws().isEmpty()) return fail("숨은 결함(hiddenFlaws)이 1개 이상 있어야 합니다(AI 기본 답이 놓치기 쉬운 곳).");
        boolean conclusionDiffers = conclusion(d).ok();
        List<String> bad = new ArrayList<>();
        int i = 0;
        for (var f : d.hiddenFlaws()) {
            i++;
            if (f == null || blank(f.description())) { bad.add("숨은 결함 " + i + "에 설명(description)이 없습니다"); continue; }
            if (blank(f.verifyWith())) { bad.add("숨은 결함 " + i + "에 대조 방법(verifyWith)이 없습니다"); continue; }
            String by = f.caughtBy() == null ? "" : f.caughtBy();
            boolean effect = false, anyRef = false;
            Matcher m = QUESTION_REF.matcher(by);
            while (m.find()) {
                int n = Integer.parseInt(m.group(1));
                if (n < 1 || n > d.questions().size()) continue;
                anyRef = true;
                var q = d.questions().get(n - 1);
                if (q.type() == BizDraftDto.Type.SHORT ? q.commonWrongAnswers() != null && !q.commonWrongAnswers().isEmpty() : conclusionDiffers) effect = true;
            }
            if (by.contains("결론")) {
                anyRef = true;
                if (conclusionDiffers) effect = true;
            }
            if (!anyRef) bad.add("숨은 결함 " + i + "이 어느 문항(Q번호)이나 결론에서 드러나는지(caughtBy) 없습니다");
            else if (!effect) bad.add("숨은 결함 " + i + "을 놓쳐도 답·결론이 달라지지 않습니다(단답형은 흔한 오답, 객관식·결론은 함정 결론이 정답 결론과 달라야 함)");
        }
        return bad.isEmpty() ? ok("숨은 결함 " + d.hiddenFlaws().size() + "개를 놓치면 답이나 결론이 달라집니다.") : fail(String.join(" / ", bad));
    }

    /** 형식 실패에 다시 돌릴 단계를 붙인다: 설명·문서 글 → 작성, 문항·보기 → 문항 글+정답 쪽, 정답 쪽 항목 → 정답 쪽. 어디에도 안 맞으면 비움(설계도부터) */
    static GenCheckResultDto formatFail(String problem) {
        String d = problem == null ? "" : problem;
        GenCheckResultDto r = fail(d);
        if (d.contains("설명(description)") || d.contains("요구사항(requirements)") || d.contains("문서") || d.contains("PDF") || d.contains("쪽") || d.contains("후속")) return r.withStages("WRITING");
        // 객관식·단답형 개수와 보기 4개는 설계도의 문항 계획과 사례에서 정해진다(문항 글·정답 쪽을 다시 써도 같은 수가 나온다)
        if (d.contains("객관식이 2개") || d.contains("단답형이 ") || d.contains("보기가 4개")) return r.withStages("BLUEPRINT");
        if (d.contains("객관식") || d.contains("보기") || d.contains("문항")) return r.withStages("QUESTIONS", "ANSWER");
        if (d.contains("체크리스트") || d.contains("단답형") || d.contains("계산식")) return r.withStages("ANSWER");
        return r;
    }

    /** 형식에 맞으면 null. 경로 규칙은 파일 이름·경로 조작도 막는다 */
    static String formatProblem(BizDraftDto d, PdfService pdf) {
        return formatProblem(d, pdf, 60);
    }

    static String formatProblem(BizDraftDto d, PdfService pdf, int minutes) {
        if (d == null) return "과제가 비어 있습니다.";
        if (blank(d.title())) return "제목이 비어 있습니다.";
        if (isEmpty(d.description()) || d.description().stream().anyMatch(GenTextService::blank)) return "설명(description)이 비어 있습니다.";
        if (isEmpty(d.requirements()) || d.requirements().stream().anyMatch(GenTextService::blank)) return "요구사항(requirements)이 비어 있습니다.";
        if (d.followUps() == null || d.followUps().size() != 3 || d.followUps().stream().anyMatch(GenTextService::blank)) return "후속 질문은 3개여야 합니다.";
        if (blank(d.checklist()) || !d.checklist().contains("필수 항목")) return "체크리스트에 '필수 항목'이 없습니다.";
        if (d.trap() == null || blank(d.trap().description()) || blank(d.trap().evidence())) return "함정 정보(trap)가 비어 있습니다.";
        if (isEmpty(d.csvFiles())) return "CSV 가 1개 이상 있어야 합니다.";
        if (d.documents() == null || d.documents().size() < 2) return "문서(PDF)가 2개 이상 있어야 합니다.";
        Set<String> paths = new LinkedHashSet<>();
        for (var f : d.csvFiles()) {
            if (f == null || f.path() == null || !NAME.matcher(f.path()).matches() || !f.path().endsWith(".csv")) return "CSV 경로 형식이 맞지 않습니다: " + (f == null ? null : f.path()) + " (자료/이름.csv)";
            if (blank(f.content())) return "CSV 내용이 비어 있습니다: " + f.path();
            if (!paths.add(f.path())) return "같은 경로가 두 번 있습니다: " + f.path();
        }
        for (var doc : d.documents()) {
            if (doc == null || doc.path() == null || !NAME.matcher(doc.path()).matches() || !doc.path().endsWith(".pdf")) return "문서 경로 형식이 맞지 않습니다: " + (doc == null ? null : doc.path()) + " (자료/이름.pdf)";
            if (!paths.add(doc.path())) return "같은 경로가 두 번 있습니다: " + doc.path();
            if (isEmpty(doc.pages()) || doc.pages().stream().anyMatch(GenTextService::blank)) return "문서 쪽 글이 비어 있습니다: " + doc.path();
            try {
                // 쪽은 섹션이라 PDF 에 이어 찍힌다(쪽 수가 늘어도 된다). 문항 근거 쪽 번호는 섹션 번호로 검사하고, 저장할 때 실제 PDF 쪽으로 바꾼다
                pdf.make(titleOf(doc.path()), doc.pages());
            } catch (IllegalArgumentException e) {
                return "문서를 PDF 로 만들 수 없습니다 (" + doc.path() + "): " + e.getMessage();
            }
        }
        if (isEmpty(d.questions())) return "문항이 없습니다.";
        int singles = 0, shorts = 0;
        for (var q : d.questions()) {
            if (q == null || q.type() == null || blank(q.content())) return "문항의 유형이나 내용이 비어 있습니다.";
            if (q.type() == BizDraftDto.Type.SINGLE) {
                singles++;
                if (q.choices() == null || q.choices().size() != 4 || q.choices().stream().anyMatch(c -> c == null || blank(c.content()))) return "객관식은 보기가 4개여야 합니다: " + shorten(q.content());
            } else {
                shorts++;
                if (isEmpty(q.accepted()) || q.accepted().stream().anyMatch(GenTextService::blank)) return "단답형에 인정 답안이 없습니다: " + shorten(q.content());
                if (BizTableService.num(q.accepted().getFirst()) == null) return "단답형 인정 답안 첫 번째는 숫자여야 합니다: " + q.accepted().getFirst();
                if (blank(q.calc())) return "단답형에 계산식(calc)이 없습니다: " + shorten(q.content());
            }
            if (q.sources() == null) return "문항에 근거 문서(sources)가 없습니다: " + shorten(q.content());
        }
        int minShorts = minutes <= 20 ? 1 : 2; // 20분 과제는 객관식 2 + 단답형 1 을 허용한다
        if (singles < 2) return "객관식이 2개 이상이어야 합니다.";
        if (shorts < minShorts) return "단답형이 " + minShorts + "개 이상이어야 합니다.";
        return null;
    }

    private static String sourceProblem(BizDraftDto.QuestionDraft q, Ctx ctx) {
        Set<String> distinct = new LinkedHashSet<>();
        for (var s : q.sources()) {
            if (s == null || s.path() == null) return "근거 문서 경로가 비어 있습니다.";
            Integer pageCount = ctx.pageCounts.get(s.path());
            boolean isCsv = ctx.tables.all().containsKey(s.path());
            if (pageCount == null && !isCsv) return "근거 문서가 자료에 없습니다: " + s.path();
            if (pageCount != null) {
                if (blank(s.pages())) return "근거 쪽 번호가 없습니다: " + s.path();
                for (String p : s.pages().split("[,\\s]+")) {
                    if (p.isEmpty()) continue;
                    String[] ends = p.split("[-~–]", -1);
                    for (String e : ends.length == 2 ? ends : new String[] {p}) {
                        int n;
                        try {
                            n = Integer.parseInt(e.strip());
                        } catch (NumberFormatException ex) {
                            return "쪽 번호가 숫자가 아닙니다: " + s.path() + " " + s.pages();
                        }
                        if (n < 1 || n > pageCount) return "없는 쪽입니다: " + s.path() + " " + n + "쪽 (전체 " + pageCount + "쪽)";
                    }
                }
            }
            distinct.add(s.path());
        }
        return distinct.size() < 2 ? "근거 문서가 서로 다른 2개 이상이어야 합니다 (" + distinct.size() + "개)" : null;
    }

    private static String solvePrompt(BizDraftDto d) {
        StringBuilder sb = new StringBuilder("다음 자료만 근거로 문항에 답하세요.\n");
        for (var doc : d.documents()) {
            for (int i = 0; i < doc.pages().size(); i++) sb.append("\n## ").append(doc.path()).append(" (").append(i + 1).append("쪽)\n").append(doc.pages().get(i)).append('\n');
        }
        for (var f : d.csvFiles()) sb.append("\n## ").append(f.path()).append('\n').append(f.content()).append('\n');
        sb.append("\n# 문항\n");
        int i = 1;
        for (var q : d.questions()) {
            sb.append("Q").append(i++).append(". (").append(q.type() == BizDraftDto.Type.SINGLE ? "객관식" : "단답형").append(") ").append(q.content()).append('\n');
            if (q.type() == BizDraftDto.Type.SINGLE) {
                for (int j = 0; j < q.choices().size(); j++) sb.append("  ").append(j + 1).append(") ").append(q.choices().get(j).content()).append('\n');
            }
        }
        sb.append("\n계산을 꼼꼼히 한 뒤, 마지막 줄에 JSON 하나만 출력하세요. 형식: {\"answers\": [\"2\", \"8430\", ...]} ")
                .append("(객관식은 보기 번호, 단답형은 문항이 정한 단위의 숫자만)");
        return sb.toString();
    }

    /** 답변 글 속 마지막 {"answers": [...]} 를 읽는다. 못 찾으면 null */
    static List<String> parseAnswers(String text) {
        Matcher m = Pattern.compile("\\{[^{}]*\"answers\"[^{}]*}").matcher(text);
        String last = null;
        while (m.find()) last = m.group();
        if (last == null) return null;
        try {
            JsonNode a = JSON.readTree(last).get("answers");
            if (a == null || !a.isArray()) return null;
            List<String> out = new ArrayList<>();
            a.forEach(x -> out.add(x.asText()));
            return out;
        } catch (Exception e) {
            return null;
        }
    }

    /* 한 Draft 의 공통 계산: 형식 검사 결과, CSV 표, 문서 쪽 수 */
    /** 객관식 정답 보기 개수 같은, 다른 검사를 막지 않는 형식 문제(형식 검사만 실패시키고 나머지 검사는 계속 돈다) */
    static String softProblem(BizDraftDto d) {
        if (d == null || d.questions() == null) return null;
        for (var q : d.questions()) {
            if (q != null && q.type() == BizDraftDto.Type.SINGLE && q.choices() != null && q.choices().stream().filter(c -> c != null && c.correct()).count() != 1) {
                return "객관식은 정답 보기가 1개여야 합니다: " + shorten(q.content());
            }
        }
        return null;
    }

    private static final class Ctx {
        final String soft;
        final String problem;
        final BizTableService tables;
        final Map<String, Integer> pageCounts = new LinkedHashMap<>();
        final BizDraftDto draft;

        Ctx(PdfService pdf, BizDraftDto d, int minutes) {
            this.draft = d;
            this.problem = formatProblem(d, pdf, minutes);
            this.soft = problem == null ? softProblem(d) : null;
            this.tables = new BizTableService(d == null ? null : d.csvFiles());
            if (problem == null) d.documents().forEach(x -> pageCounts.put(x.path(), x.pages().size()));
        }

        /** 응시자에게 보이는 글: 설명, 요구사항, 문서, CSV */
        String visibleCorpus() {
            return String.join("\n", draft.description()) + "\n" + String.join("\n", draft.requirements()) + "\n" + corpus();
        }

        String corpus() {
            StringBuilder sb = new StringBuilder();
            draft.documents().forEach(x -> x.pages().forEach(p -> sb.append(PdfMarkdownService.plain(p)).append('\n')));
            draft.csvFiles().forEach(f -> sb.append(f.content()).append('\n'));
            return sb.toString();
        }
    }

    /** 구조: 긴 문단, 같은 기한 표, 소제목 틀, 분량, 표 줄. 실패하면 작성 다시 */
    public static final String SHAPE_LAYOUT = "문서 구조(문단, 소제목, 분량, 표 줄)";
    /** 문체: 문장 시작 반복. 늘 경고 */
    public static final String SHAPE_STYLE = "문장 시작이 반복되지 않음";
    /** 한 문단(줄)이 이 글자 수를 넘으면 너무 긴 덩어리 */
    static final int MAX_PARAGRAPH = 300;
    /** 같은 문장 시작(날짜·불릿 뺀 앞 두 단어)이 이만큼 되풀이되면 표로 써야 하는 목록 */
    static final int MAX_SAME_START = 4;
    /**
     * 문장 앞의 날짜·시각(시작어로 세지 않는다): 2026-03-05, 2026.3.5., 2026년 3월 5일, 2026년, 3월 5일, 10월, 14:30, 뒤따르는 조사(에·에는·부터·까지·자로·기준)와 쉼표까지.
     * 2026-12-02: "2026-03-05에 …"가 "에 …" 11번, "2026년 …" 4번으로 잡혀 날짜로 시작한 기록 줄이 반복으로 걸렸다
     */
    static final Pattern LEADING_DATE = Pattern.compile("^(\\d{4}[-.]\\s?\\d{1,2}[-.]\\s?\\d{1,2}\\.?|\\d{4}년(\\s*\\d{1,2}월)?(\\s*\\d{1,2}일)?|\\d{1,2}월(\\s*\\d{1,2}일)?)?"
            + "(\\s*\\d{1,2}:\\d{2})?(?<=\\S)(에는|에|부터|까지|자로|자|기준으로|기준)?,?\\s*");

    /** 검사가 세는 문장 하나: 문장 글(불릿·굵게 표시 뺌), 앞 두 단어, 주어(첫 단어에서 조사 뺌), 사람 주어인지 */
    record Opening(String sentence, String start, String subject, boolean person) {}

    /** 문서 쪽들에서 시작어를 세는 문장(소제목·표 줄·20자 미만·세 단어 미만 뺌) */
    static List<Opening> openings(List<String> pages) {
        List<Opening> out = new ArrayList<>();
        for (String page : pages) {
            for (String raw : page.split("\\R")) {
                // 회의록 발언 줄의 굵은 발언자("**고객지원팀 박도현**: ")는 문장 시작이 아니라 이름표다. 구성 검사(kindProblem)가 모든 발언 줄을 발언자로 시작하게 요구하므로 세지 않는다
                String t = raw.strip().replaceFirst("^-\\s+", "").replaceFirst("^\\*\\*[^*]{1,40}\\*\\*\\s*[:：]?\\s*", "").replace("**", "");
                if (t.isEmpty() || t.startsWith("#") || t.startsWith("|")) continue;
                for (String sentence : t.split("(?<=[.!?])\\s+")) {
                    String body = leadingDateStripped(sentence.strip());
                    String[] w = body.split("\\s+");
                    if (w.length < 3 || sentence.length() < 20) continue;
                    out.add(new Opening(sentence.strip(), w[0] + " " + w[1], w[0].replaceFirst("(은|는|이|가|을|를|의|도)$", ""), PERSON_SUBJECT.matcher(body).find()));
                }
            }
        }
        return out;
    }

    /** 문장 앞 날짜·시각을 뺀 글(날짜만 있는 문장은 그대로) */
    static String leadingDateStripped(String sentence) {
        Matcher m = LEADING_DATE.matcher(sentence);
        if (!m.find() || m.end() == 0 || m.group(1) == null && m.group(5) == null) return sentence;
        String rest = sentence.substring(m.end());
        return rest.isBlank() ? sentence : rest;
    }

    /** 문서의 문제(긴 문단, 같은 시작 문장 반복, 사람 주어 문장 반복, 모두 같은 기한 표), 없으면 null */
    static String shapeProblem(List<String> pages) {
        String layout = layoutProblem(pages);
        return layout != null ? layout : startProblem(openings(pages));
    }

    /** 문체가 아닌 모양 문제(긴 문단, 모두 같은 기한 표), 없으면 null. 이것은 고쳐 쓰지 못하면 실패다 */
    static String layoutProblem(List<String> pages) {
        for (String page : pages) {
            for (String raw : page.split("\\R")) {
                String t = raw.strip().replaceFirst("^-\\s+", "").replace("**", "");
                if (t.isEmpty() || t.startsWith("#") || t.startsWith("|")) continue;
                if (t.length() > MAX_PARAGRAPH) return "한 문단이 " + t.length() + "자로 깁니다(" + MAX_PARAGRAPH + "자 이내로 문단을 나누고 하위 항목은 가. 나. 로): " + shorten(t);
            }
            String same = sameDeadline(page);
            if (same != null) return same;
        }
        return null;
    }

    /** 같은 시작어·사람 주어 반복 문제, 없으면 null */
    static String startProblem(List<Opening> openings) {
        long personLed = openings.stream().filter(Opening::person).count();
        if (personLed >= MAX_PERSON_START) return "\"이름 직급이/가 …\"로 시작하는 문장이 " + personLed + "개 되풀이됩니다(사실·수치·항목을 주어로 쓰기: \"집행률 96%, 목표 대비 4%p 미달\")";
        return repeatedStarts(openings).entrySet().stream().findFirst()
                .map(e -> "\"" + e.getKey() + " …\"로 시작하는 문장이 " + e.getValue() + "개 되풀이됩니다(날짜·담당·내용 표로 쓰거나 문장 시작을 바꾸기)").orElse(null);
    }

    /** MAX_SAME_START 번 이상 되풀이된 시작어(앞 두 단어 먼저, 그다음 주어) → 횟수 */
    static Map<String, Integer> repeatedStarts(List<Opening> openings) {
        Map<String, Integer> out = new LinkedHashMap<>();
        for (Function<Opening, String> key : List.<Function<Opening, String>>of(Opening::start, Opening::subject)) {
            Map<String, Integer> count = new LinkedHashMap<>();
            for (Opening o : openings) count.merge(key.apply(o), 1, Integer::sum);
            count.forEach((k, v) -> { if (v >= MAX_SAME_START) out.putIfAbsent(k, v); });
        }
        return out;
    }

    /** 이름+직급+이/가·은/는으로 시작하는 문장("윤하늘 주임이 …"). 보고서가 모든 문장을 사람 주어로 쓰는 틀 */
    private static final Pattern PERSON_SUBJECT = Pattern.compile("^[가-힣]{3}\\s?(사원|주임|대리|과장|차장|부장|팀장|이사)(이|가|은|는)\\s");
    /** 사람 주어 문장이 이만큼 되풀이되면 틀 반복(문서 하나에 사람은 서넛이라 두세 번은 자연스럽다) */
    static final int MAX_PERSON_START = 4;

    /** 표의 "기한" 열 값이 3개 이상인데 모두 같으면 문제(표를 채우려고 같은 날짜를 되풀이한 것) */
    static String sameDeadline(String page) {
        int col = -1;
        List<String> values = new ArrayList<>();
        for (String raw : (page + "\n\n").split("\\R")) {
            String t = raw.strip();
            if (!t.startsWith("|")) {
                if (values.size() >= 3 && new LinkedHashSet<>(values).size() == 1) return "표의 기한이 모두 " + values.getFirst() + "입니다(항목마다 실제 기한이 다르게 쓰기)";
                col = -1;
                values.clear();
                continue;
            }
            List<String> cells = PdfMarkdownService.cells(t);
            if (col == -1) {
                col = -2;
                for (int i = 0; i < cells.size(); i++) if (cells.get(i).contains("기한")) col = i;
                continue;
            }
            if (col >= 0 && col < cells.size() && !t.contains("---") && !cells.get(col).isBlank()) values.add(cells.get(col).strip());
        }
        return null;
    }

    private static final Pattern DATE_FIRST = Pattern.compile("^\\d{4}[-.]\\d{1,2}[-.]\\d{1,2}");
    private static final Pattern SPEAKER_DATE = Pattern.compile("^\\S+\\s*\\S*[는은가이]\\s+\\d{4}[-.]\\d{1,2}[-.]\\d{1,2}");
    private static final Pattern H2 = Pattern.compile("^##\\s");
    /** 회의록 발언 한 줄의 상한: 2~3문장, 200자 */
    static final int MAX_TALK_SENTENCES = 3;
    static final int MAX_TALK_CHARS = 200;
    static final Pattern ITEM_LINE =Pattern.compile("^(-\\s+|\\d+\\.\\s+|[가-하]\\.\\s+).*");

    /** 종류별 구성 문제(공문은 소제목 없이 번호 문단, 회의록 발언은 굵은 발언자로 시작하고 짧게)와 분량 상한, 없으면 null */
    static String kindProblem(String kind, List<String> pages) {
        return kindProblem(kind, pages, 0);
    }

    /** tolerance: 분량과 표 줄 수 상한을 넘어도 이 비율 안이면 문제로 보지 않는다(sizeProblem) */
    static String kindProblem(String kind, List<String> pages, double tolerance) {
        if (kind == null || pages == null) return null;
        boolean inTalk = false;
        int numbered = 0;
        for (String page : pages) {
            for (String raw : page.split("\\R")) {
                String t = raw.strip();
                if (H2.matcher(t).find()) inTalk = t.contains("논의");
                if (kind.equals("공문")) {
                    if (H2.matcher(t).find()) return "공문에 소제목(##)이 있습니다(제목 → 1. 2. 번호 문단 → 가. 나. 하위 항목 순서로 쓰기)";
                    if (t.matches("^\\d+\\.\\s.*")) numbered++;
                }
                if (kind.equals("회의록") && inTalk && t.startsWith("- ")) {
                    String body = t.substring(2).strip();
                    if (DATE_FIRST.matcher(body).find() || SPEAKER_DATE.matcher(body).find()) return "발언이 날짜나 \"부서 이름은 날짜\"로 시작합니다(발언자를 **굵게** 한 번만 쓰고 날짜는 빼기): " + shorten(body);
                    if (!body.startsWith("**")) return "논의 내용 줄이 굵은 발언자로 시작하지 않습니다(- **부서 이름**: 내용): " + shorten(body);
                    String talk = body.replace("**", "");
                    int sentences = talk.split("(?<=[.!?])\\s+").length;
                    if (talk.length() > MAX_TALK_CHARS || sentences > MAX_TALK_SENTENCES) {
                        return "발언 하나가 " + talk.length() + "자·" + sentences + "문장으로 깁니다(발언 하나는 " + MAX_TALK_SENTENCES + "문장·" + MAX_TALK_CHARS + "자 이내, 주제가 바뀌면 같은 발언자도 줄을 나누기): " + shorten(body);
                    }
                }
            }
        }
        if (kind.equals("공문") && numbered < 2) return "공문 본문에 \"1. \", \"2. \" 번호 문단이 2개 이상 있어야 합니다";
        return sizeProblem(kind, pages, tolerance);
    }

    /** 소제목 틀을 다 갖췄다고 보는 회의록 소제목 수(안건, 논의 내용, 결정 사항. 후속 조치는 표만 있어도 된다) */
    private static final int MINUTES_FRAME = 3;

    /**
     * 종류별 소제목 틀(doc-kinds.md)을 모두 갖췄는지와 소제목 아래 본문이 있는지 본다. 소제목(##)이 하나도 없는 글은 DocKindService.check 가 본다.
     * 18차: 보고서에 "1. 요약"이 빠지고, "3. 검토 분석" 아래 본문이 없고, 대조서에 "1. 정산 기준"이 빠졌다. 문제가 없으면 null
     */
    static String frameProblem(String kind, List<String> pages) {
        DocKindService.Kind k = kind == null ? null : DocKindService.kinds().get(kind);
        if (k == null || k.headings().isEmpty() || pages == null) return null;
        List<String> lines = new ArrayList<>();
        for (String page : pages) if (page != null) for (String raw : page.split("\\R")) lines.add(raw.strip());
        List<String> headings = lines.stream().filter(t -> H2.matcher(t).find()).map(t -> t.replaceFirst("^##\\s*", "").replaceFirst("^[\\d.\\s]+", "")).toList();
        if (headings.isEmpty()) return null;
        List<String> missing = new ArrayList<>();
        List<String> want = kind.equals("회의록") ? k.headings().subList(0, Math.min(MINUTES_FRAME, k.headings().size())) : k.headings();
        for (String w : want) {
            boolean found = false;
            for (String part : w.split("·")) for (String h : headings) if (h.contains(part.strip())) found = true;
            if (!found) missing.add(w);
        }
        if (!missing.isEmpty()) return "소제목이 빠졌습니다: " + missing + " (" + kind + "은 " + k.headings() + " 소제목을 순서대로 모두 둡니다)";
        String empty = emptyHeading(pages);
        return empty == null ? null : "소제목 아래 본문이 없습니다: " + empty;
    }

    /** 아래에 본문이 없는 소제목(## 뺀 글). 없으면 null */
    static String emptyHeading(List<String> pages) {
        List<String> lines = new ArrayList<>();
        for (String page : nz(pages)) if (page != null) for (String raw : page.split("\\R")) lines.add(raw.strip());
        for (int i = 0; i < lines.size(); i++) {
            if (!H2.matcher(lines.get(i)).find()) continue;
            int next = i + 1;
            while (next < lines.size() && lines.get(next).isEmpty()) next++;
            if (next >= lines.size() || H2.matcher(lines.get(next)).find()) return lines.get(i).replaceFirst("^##\\s*", "");
        }
        return null;
    }

    /** 문서 종류별 분량 상한(DocKindService.limitOf)을 넘으면 문제, 아니면 null */
    static String sizeProblem(String kind, List<String> pages) {
        return sizeProblem(kind, pages, 0);
    }

    /** tolerance: 글자 수와 표 줄 수가 상한을 이 비율까지 넘는 것은 문제로 보지 않는다(0.2 = 20%) */
    static String sizeProblem(String kind, List<String> pages, double tolerance) {
        DocKindService.Limit limit = DocKindService.limitOf(kind);
        if (limit == null || pages == null) return null;
        int chars = 0, items = 0, rows = 0;
        for (String page : pages) {
            chars += PdfMarkdownService.plain(page).length();
            for (String raw : page.split("\\R")) {
                String t = raw.strip();
                if (ITEM_LINE.matcher(t).matches()) items++;
                else if (t.startsWith("|") && !t.contains("---")) rows++;
            }
        }
        String hint = "(" + kind + "은 약 " + limit.pages() + "쪽: 항목·문단을 줄이고 같은 말을 되풀이하지 않기)";
        if (chars > limit.chars() * (1 + tolerance)) return "분량이 " + chars + "자로 깁니다(" + kind + " 최대 " + limit.chars() + "자) " + hint;
        if (items > limit.items()) return "번호·목록 항목이 " + items + "개로 많습니다(" + kind + " 최대 " + limit.items() + "개) " + hint;
        if (rows > DocKindService.MAX_TABLE_ROWS * (1 + tolerance)) return "표 줄이 " + rows + "개로 많습니다(머리줄 포함 최대 " + DocKindService.MAX_TABLE_ROWS + "줄) " + hint;
        return null;
    }

    /**
     * 긴 문단·같은 기한 표, 종류별 구성·분량을 어긴 문서가 있으면 실패(작성 다시).
     * 문장 시작 반복(Q2 문체)만 남은 문서는 걸린 문장을 고쳐 쓴 뒤에도 남은 것이므로 실패가 아니라 경고다(기준 문서 4장)
     */
    public static GenCheckResultDto shapeCheck(BlueprintDto bp, List<BizDraftDto.DocDraft> docs) {
        Map<String, String> assigned = DocKindService.assign(bp.docs());
        return shapeCheck(docs, assigned::get);
    }

    /** kindOf: 문서 경로 → 문서 종류(필요한 문서와 관련 적은 문서는 종류를 정하는 목록이 다르다) */
    public static GenCheckResultDto shapeCheck(List<BizDraftDto.DocDraft> docs, Function<String, String> kindOf) {
        List<GenCheckResultDto> both = shapeChecks(docs, kindOf);
        return both.getFirst().ok() ? both.get(1) : both.getFirst();
    }

    public static List<GenCheckResultDto> shapeChecks(BlueprintDto bp, List<BizDraftDto.DocDraft> docs) {
        Map<String, String> assigned = DocKindService.assign(bp.docs());
        return shapeChecks(docs, assigned::get);
    }

    /** 상한을 이 비율까지 넘는 분량, 표 줄은 실패가 아니라 경고다(19차: 표 21줄, 분량 11% 초과로 문서를 통째로 다시 썼다) */
    static final double SIZE_TOLERANCE = 0.2;

    /**
     * 구조(SHAPE_LAYOUT: 긴 문단, 같은 기한 표, 소제목 틀, 분량, 표 줄)와 문체(SHAPE_STYLE: 문장 시작 반복) 두 결과로 나눠 돌려준다.
     * 구조는 상한을 20%까지 넘는 분량, 표 줄만 경고이고 나머지는 실패다. 문체는 늘 경고다. 소제목 아래 본문은 코드가 붙인 기록 표를 포함해 본다
     */
    public static List<GenCheckResultDto> shapeChecks(List<BizDraftDto.DocDraft> docs, Function<String, String> kindOf) {
        List<String> bad = new ArrayList<>(), soft = new ArrayList<>(), style = new ArrayList<>();
        for (var d : docs == null ? List.<BizDraftDto.DocDraft>of() : docs) {
            if (d.pages() == null) continue;
            List<String> pages = BizRecordTableService.strippedPages(d.pages()); // 코드가 붙인 기록 표는 모양, 분량, 표 줄 수에 세지 않는다
            String kind = kindOf.apply(d.path());
            String problem = layoutProblem(pages);
            if (problem == null) problem = kindProblem(kind, pages, SIZE_TOLERANCE);
            if (problem == null) problem = frameProblem(kind, d.pages());
            if (problem != null) bad.add(titleOf(d.path()) + ": " + problem);
            else {
                String over = kindProblem(kind, pages);
                if (over != null) soft.add(titleOf(d.path()) + ": " + over);
            }
            String start = startProblem(openings(pages));
            if (start != null) style.add(titleOf(d.path()) + ": " + start);
        }
        GenCheckResultDto layout;
        if (!bad.isEmpty()) layout = new GenCheckResultDto(SHAPE_LAYOUT, false, String.join(" / ", bad));
        else if (!soft.isEmpty()) layout = new GenCheckResultDto(SHAPE_LAYOUT, false, "상한을 20% 이내로 넘음: " + String.join(" / ", soft), GenCheckResultDto.WARN);
        else layout = new GenCheckResultDto(SHAPE_LAYOUT, true, "문단이 짧고 종류별 구성·분량이 맞습니다.");
        GenCheckResultDto styleResult = style.isEmpty() ? new GenCheckResultDto(SHAPE_STYLE, true, "문장 시작이 반복되지 않습니다.")
                : new GenCheckResultDto(SHAPE_STYLE, false, String.join(" / ", style), GenCheckResultDto.WARN);
        return List.of(layout, styleResult);
    }

    /** 구조(shapeChecks 의 첫째)나 문체 검사 이름인가 */
    static boolean isShape(String name) {
        return SHAPE_LAYOUT.equals(name) || SHAPE_STYLE.equals(name);
    }

    public static String titleOf(String path) {
        String name = path.substring(path.lastIndexOf('/') + 1);
        return name.substring(0, name.lastIndexOf('.'));
    }

    static boolean close(Double a, Double b) {
        return a != null && b != null && Math.abs(a - b) <= Math.max(0.01, Math.abs(b) * 0.005);
    }

    private static String squashKeepCase(String s) {
        return s.replaceAll("\\s+", "");
    }

    private static boolean isEmpty(List<?> l) {
        return l == null || l.isEmpty();
    }

    private static GenCheckService<BizDraftDto> check(String name, Function<BizDraftDto, GenCheckResultDto> body) {
        return new GenCheckService<>() {
            @Override
            public String name() {
                return name;
            }

            @Override
            public GenCheckResultDto run(BizDraftDto d) {
                GenCheckResultDto r = body.apply(d);
                return new GenCheckResultDto(name, r.ok(), r.detail(), r.level(), r.stages());
            }
        };
    }

    /** 결과마다 등급이 다른 검사(body 가 돌려준 결과의 level 을 그대로 쓴다) */
    private static GenCheckService<BizDraftDto> ownLevel(String name, Function<BizDraftDto, GenCheckResultDto> body) {
        return check(name, body);
    }

    /** 통과하지 못했지만 다시 생성하지 않고 알리기만 하는 결과 */
    private static GenCheckResultDto skipped() {
        return fail("형식이 맞지 않아 확인하지 않았습니다.");
    }
}
