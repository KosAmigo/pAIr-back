package com.pair.domain.taskgen.service;

import com.pair.domain.taskgen.dto.BizDraftDto;
import com.pair.domain.taskgen.dto.DevDraftDto;
import com.pair.domain.taskgen.dto.GenCheckResultDto;
import com.pair.domain.taskgen.dto.TaskGenRequest;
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

/** 비개발 과제 검사 16개 (설계 6장 + 검수 결과로 더한 3개 + E2·E3 검사 2개 + g33 로 더한 2개) */
public final class BizCheckService {

    // 기준 문서(pAIr-docs 설계/좋은_과제_기준.md, 2026-11-24 개정) 번호 대응.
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
    static final String TRAP_REPEAT = "같은 함정 단답이 많지 않음"; // M3, Q3 (같은 함정 계산을 반복하는 단답: 하나를 알면 다 맞힘, g33)
    static final String ROUND_WORDING = "단답 자릿수 지시가 정답과 맞음"; // M1, M2 (문항이 소수 N째 자리를 요구하는데 정답은 정수: 모순, g33 B11)

    /** 근거 문장이 응시자에게 해석을 지시하는 말투 */
    private static final Pattern DIRECTIVE = Pattern.compile("판단하지\\s*않|해서는\\s*안|하면\\s*안\\s*된|혼동하지|만으로.*하지\\s*않"
            + "|(잡히|합산되|포함되|반영되|인정되)지\\s*않(는다|습니다|음)" // 규칙 문장("실적으로 잡히지 않는다")
            + "|원인(은|이)|때문에[^.\\n]{0,30}(과대|과소|부풀|왜곡)|서로\\s*다른\\s*관측값"); // 원인 설명

    /** 지표·용어 정의나 문항이 값을 합치는 방법(차이, 곱, 가중, 비율의 금액)을 알려 주는 말 */
    private static final Pattern PROCEDURE = Pattern.compile("(차이|곱|합산|가중\\s*(평균|합))(을|를|이|가)?\\s*(뜻|의미|말합|가리킵|해당)"
            + "|비율에\\s*해당하는\\s*(금액|값|수)|각각\\s*곱해|(를|을)\\s*(빼서|빼고|나누어|나눠|곱해|곱하여)\\s*(구|계산)"
            + "|(뺀|나눈|곱한|더한)\\s*(값|것)(을|이|으로)?\\s*(뜻|의미|말합|합니다)");

    // M5: 정의에 계산 방법("A 대비 B의 상대적 증가 정도를 뜻한다", "A를 B로 나눈 값")
    private static final Pattern DEFINITION_CALC = Pattern.compile("[은는][^.\\n]{0,80}(기준으로\\s*(본|하여|해)|대비)[^.\\n]{0,60}(뜻|의미|말합|가리킵)"
            + "|(을|를)[^.\\n]{0,30}(으로|로)\\s*나눈\\s*(값|비율|몫)");
    // M5: 두 대상의 차이를 직접 말하는 문장("A와 B는 (서로) 다르다")
    private static final Pattern DIFFERENCE = Pattern.compile("(과|와)[^.\\n]{1,40}(은|는|이|가)\\s*(서로\\s*)?(다릅니다|다르다|다르며|다르지만)");
    // M5: 원인 표지, 지시 말투. 결과물 쓰기 안내("작성해야 한다")는 제외
    private static final Pattern CAUSE_LABEL = Pattern.compile("원인\\s*[:：]");
    private static final Pattern MUST = Pattern.compile("해야\\s*(한다|합니다)");
    private static final Pattern MUST_OK = Pattern.compile("(제출|작성|포함|기재|표시|명시|선택|설명|구분|담|답|입력|기록|정리)(해야|하여야)");

    private static final Pattern NAME = Pattern.compile("자료/[\\p{L}\\p{N}_ ()\\-]+\\.(csv|pdf)");
    private static final ObjectMapper JSON = new ObjectMapper();

    private BizCheckService() {}

    /** 이 Draft 하나를 위한 검사 목록. 표와 형식 검사 결과를 검사끼리 나눠 쓴다 */
    static List<GenCheckService<BizDraftDto>> forDraft(PdfService pdf, TaskGenSolverService solver, String solverModel, BizDraftDto draft) {
        return forDraft(pdf, solver, solverModel, draft, 60);
    }

    /** minutes: 제한 시간(20/40/60). 문항 개수 기준이 시간에 따라 다르다 */
    static List<GenCheckService<BizDraftDto>> forDraft(PdfService pdf, TaskGenSolverService solver, String solverModel, BizDraftDto draft, int minutes) {
        return forDraft(pdf, solver, solverModel, draft, minutes, null);
    }

    /** form: 폼의 함정 문장에서 핵심어를 더 뽑는 데 쓴다. null 이면 모델이 정한 핵심어만 본다 */
    static List<GenCheckService<BizDraftDto>> forDraft(PdfService pdf, TaskGenSolverService solver, String solverModel, BizDraftDto draft, int minutes, TaskGenRequest form) {
        return forDraft(pdf, solver, solverModel, draft, minutes, form, true);
    }

    /** withSolve=false 면 다른 회사 모델이 풀기(SOLVE, 가장 비싼 검사)를 빼고 돌린다. 생성기는 관문을 다 통과한 뒤 solveOnly 로 따로 부른다(2026-11-27) */
    static List<GenCheckService<BizDraftDto>> forDraft(PdfService pdf, TaskGenSolverService solver, String solverModel, BizDraftDto draft, int minutes, TaskGenRequest form, boolean withSolve) {
        List<GenCheckService<BizDraftDto>> all = allChecks(pdf, solver, solverModel, draft, minutes, form);
        return withSolve ? all : all.stream().filter(c -> !c.name().equals(SOLVE)).toList();
    }

    /** 다른 회사 모델이 풀기 하나만(관련 적은 자료를 뺀 draft 를 넘기면 필요한 자료만으로 풀린다는 M1·M6 확인도 된다) */
    static GenCheckService<BizDraftDto> solveOnly(PdfService pdf, TaskGenSolverService solver, String solverModel, BizDraftDto draft, int minutes, TaskGenRequest form) {
        return allChecks(pdf, solver, solverModel, draft, minutes, form).stream().filter(c -> c.name().equals(SOLVE)).findFirst().orElseThrow();
    }

    private static List<GenCheckService<BizDraftDto>> allChecks(PdfService pdf, TaskGenSolverService solver, String solverModel, BizDraftDto draft, int minutes, TaskGenRequest form) {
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
                    return csvSize(d, minutes);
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
                            Double want = BizTableService.num(q.accepted().get(0));
                            if (!close(got, want)) bad.add("'" + shorten(q.content()) + "' 계산 " + trim(got) + " ≠ 인정 답안 " + q.accepted().get(0));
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
                    String ev = squash(d.trap().evidence().strip().replaceAll("^[\"'“”‘’]+|[\"'“”‘’]+$", ""));
                    if (ev.length() < 8) return fail("함정 근거 문장이 너무 짧습니다.");
                    return squash(ctx.corpus()).contains(ev) ? ok("함정 근거 문장이 자료에 그대로 있습니다.")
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
                        String a = q.accepted().get(0).strip();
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
                        text = solver.solve(solverModel, solvePrompt(d, ctx));
                    } catch (RuntimeException e) {
                        return fail("풀이 모델 호출 실패: " + e.getMessage());
                    }
                    List<String> answers = parseAnswers(text);
                    if (answers == null) return fail("풀이 모델 답변에서 answers JSON 을 찾지 못했습니다.");
                    List<String> wrong = new ArrayList<>();
                    List<String> trapWorked = new ArrayList<>();
                    List<String> singleWrong = new ArrayList<>();
                    java.util.Set<Integer> trapQs = trapQuestionNumbers(d);
                    for (int i = 0; i < d.questions().size(); i++) {
                        var q = d.questions().get(i);
                        String a = i < answers.size() ? answers.get(i) : null;
                        boolean right;
                        if (q.type() == BizDraftDto.Type.SINGLE) {
                            int pick = a == null || !a.strip().matches("\\d+") ? 0 : Integer.parseInt(a.strip());
                            right = pick >= 1 && pick <= q.choices().size() && q.choices().get(pick - 1).correct(); // 판단 지점 문항은 어느 보기도 정답
                        } else {
                            Double got = BizTableService.num(a);
                            right = q.accepted().stream().anyMatch(x -> close(got, BizTableService.num(x)));
                        }
                        if (!right) {
                            // 함정 문항에서 함정에 빠진 답(흔한 오답 값, 함정 문항의 오답 보기)을 냈으면 함정이 작동한 것이다
                            Double got = q.type() == BizDraftDto.Type.SHORT ? BizTableService.num(a) : null;
                            boolean trapValue = q.type() == BizDraftDto.Type.SHORT
                                    ? q.commonWrongAnswers() != null && q.commonWrongAnswers().stream().anyMatch(w -> close(got, BizTableService.num(w.value())))
                                    : trapQs.contains(i + 1);
                            if (trapValue) trapWorked.add("Q" + (i + 1) + "(풀이 " + a + ")");
                            else if (q.type() == BizDraftDto.Type.SINGLE) singleWrong.add("Q" + (i + 1) + "(풀이 " + a + ")");
                            else wrong.add("Q" + (i + 1) + "(풀이 " + a + ")");
                        }
                    }
                    // g27: 함정이 둘 이상이면 하나에만 빠진 풀이가 설계도가 예상하지 못한 오답 보기를 고른다(결론 문항 등).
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
                }));
    }

    /** CSV 글 칸 하나의 최대 글자 수, CSV 전체가 맥락 한도에서 차지해도 되는 비율 */
    static final int CSV_CELL_MAX = 30;
    static final double CSV_SHARE_MAX = 0.2;

    /**
     * CSV 는 숫자와 짧은 이름만 있는 값 표여야 한다: 글 칸이 30자를 넘거나(메모·확인 기록 문장) CSV 전체가 맥락 한도의 20% 를 넘으면 실패(설계도부터).
     * 2026-11-30 g29: "문서 분량은 CSV 행에서" 지시 뒤 CSV 에 문장 칸과 행이 붙어 1만~1만 8천 바이트가 되고, 필요한 묶음이 한도 70% 를 넘어 비개발 3개 중 2개가 실패했다
     */
    static GenCheckResultDto csvSize(BizDraftDto d, int minutes) {
        int limit = com.pair.domain.task.dto.AiLimitsDto.forMinutes(minutes).contextChars();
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
        int max = (int) (limit * CSV_SHARE_MAX);
        if (total > max) bad.add(0, "CSV 전체 " + total + "자 > 맥락 한도 " + limit + "자의 20%(" + max + "자)");
        return bad.isEmpty() ? ok("CSV 가 짧은 값 표입니다(전체 " + total + "자).")
                : new GenCheckResultDto("", false, String.join(" / ", bad) + ". CSV 는 숫자와 짧은 이름 칸만 두고(메모·확인 기록 같은 문장 칸 금지), 문항에 필요한 행만 남기세요.",
                        GenCheckResultDto.FAIL, List.of("BLUEPRINT"));
    }

    /** 년도로 보이는 수(1900~2099)는 CSV 값으로 세지 않는다 */
    private static final Pattern YEAR = Pattern.compile("(19|20)\\d\\d");

    /**
     * 문서 하나가 CSV 숫자 값(세 자리 이상, 년도 제외)의 절반 이상을 그대로 담고 있으면 warn.
     * 그 문서만 읽어도 숫자가 다 있어 CSV·다른 문서를 대조할 필요가 없다(2026-11-30 g26: 12개 중 4개가 PDF 하나로 풀려 삭제).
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

    // ── 새 검사들 ─────────────────────────────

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
     * 단답을 새로 쓰는 일은 설계도의 문항 계획이라 설계도부터 다시 한다(2026-12-01 g33: popup Q2·Q3·Q5, regional Q2·Q3)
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
            values.add(q.accepted().isEmpty() ? null : BizTableService.num(q.accepted().get(0)));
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
                : fail(String.join(" / ", bad) + ". 같은 함정을 묻는 단답은 " + MAX_SAME_TRAP_SHORTS + "개까지, 나머지는 다른 계산이나 판단 문항으로 바꾸세요.").withStages("BLUEPRINT");
    }

    private static final Pattern DECIMAL_WORDING = Pattern.compile("소수\\s*(첫|둘|셋)\\s*째\\s*자리");
    private static final Pattern CALC_ROUND = Pattern.compile("round\\(.*,\\s*(-?\\d)\\s*\\)\\s*$");

    /**
     * M1·M2: 단답 문구가 소수 N째 자리를 요구하는데 계산식의 round 자릿수가 다르면(정답은 정수 버림값 등) 문구와 정답이 모순이다.
     * 2026-12-01 g33 consultation-bonus-review: "소수 첫째 자리까지 반올림"을 요구하는데 정답은 정수. 문구를 고치면 되므로 문항 글 단계를 다시 한다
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
            if ((digits != -99 && digits != want) || (digits == -99 && intAnswer && !q.accepted().isEmpty() && want > 0 && isWhole(q.accepted().get(0)) && usesFloorTrick(q.calc()))) {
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
    /** 단위 바꾸기·기간에 흔히 쓰는 수(퍼센트, 천·만 단위, 12달, 365일 등)와 반올림용 0.5(x+0.5, x-0.5)는 자료에 없어도 된다(2026-12-01 g33: 0.5 를 오탐) */
    private static final Set<String> CALC_UNIT = Set.of("0", "0.5", "1", "2", "7", "10", "12", "24", "30", "52", "60", "100", "365", "1000", "10000", "1000000");

    /**
     * 단답형 계산식에 v(...) 조회가 아닌 숫자를 직접 쓰면 그 숫자가 응시자에게 보이는 글(설명·요구사항·자료)이나 문항 문구에 있어야 한다.
     * 없으면 응시자는 그 값을 찾을 수 없어 정답이 정해지지 않는다(2026-11-28 g25: 정답 키가 자료에 없는 '변경안'의 값을 식에 직접 넣음.
     * 그 값이 우연히 다른 칸 값과 같으면 여기서는 못 잡고, 필요한 자료만 붙인 풀이의 "자료 부족" 답으로 잡는다 — BizSoloSolveService.noData).
     * 퍼센트 표기 차이(0.25 ↔ 25)는 같은 값으로 본다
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
        for (var v : List.of(value, value.multiply(hundred), value.divide(hundred))) {
            if (Pattern.compile("(?<![\\d.])" + Pattern.quote(plain(v)) + "(?![\\d]|\\.\\d)").matcher(text).find()) return true;
        }
        return false;
    }

    /** 자료의 퍼센트 값에서 곧바로 나오는 상수(0.8 = 1 − 20퍼센트, 1.2 = 1 + 20퍼센트, 80 = 100 − 20)는 자료에 없어도 된다(2026-11-30: 거짓 경고) */
    private static boolean derivedFromVisible(String text, java.math.BigDecimal value) {
        var hundred = java.math.BigDecimal.valueOf(100);
        var matcher = Pattern.compile("(?<![\\d.])(\\d+(?:\\.\\d+)?)\\s*(?:퍼센트|%)").matcher(text);
        while (matcher.find()) {
            var pct = new java.math.BigDecimal(matcher.group(1));
            var rate = pct.divide(hundred);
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

    /** 숨은 결함이 잡힌다고 한 문항 번호들(Q2 → 2) */
    private static java.util.Set<Integer> trapQuestionNumbers(BizDraftDto d) {
        java.util.Set<Integer> trap = new java.util.HashSet<>();
        if (d.hiddenFlaws() != null) {
            for (var f : d.hiddenFlaws()) {
                if (f == null || f.caughtBy() == null) continue;
                Matcher m = Pattern.compile("(?:Q|문항" + "\\s*)(\\d+)", Pattern.CASE_INSENSITIVE).matcher(f.caughtBy());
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
            List<BizDraftDto.WrongAnswer> wrong = q.commonWrongAnswers() == null ? List.of() : q.commonWrongAnswers();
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

    /** 설명, 요구사항, 문서 쪽 글, 문항 문구 */
    private static List<String> texts(BizDraftDto d) {
        List<String> out = new ArrayList<>(d.description());
        out.addAll(d.requirements());
        d.documents().forEach(x -> x.pages().forEach(pg -> out.add(PdfMarkdownService.plain(pg))));
        d.questions().forEach(q -> out.add(q.content()));
        return out;
    }

    /** M5: 정의·문항이 계산법을 말하거나, 두 대상의 차이를 직접 말하거나, "원인:"·"~해야 한다" 말투면 문장 이유를 돌려주고 아니면 null */
    private static String m5Reason(String sentence, boolean candidateText) {
        if (PROCEDURE.matcher(sentence).find() || DEFINITION_CALC.matcher(sentence).find()) return "계산 방법";
        if (DIFFERENCE.matcher(sentence).find()) return "차이를 직접 말함";
        if (CAUSE_LABEL.matcher(sentence).find()) return "원인 표지";
        // 자료(문서) 속 "~해야 한다"는 판단 지점 근거 같은 사실 서술이 많아 보지 않는다(AI 판정이 본다). 설명·요구사항·문항만 본다
        if (candidateText && MUST.matcher(sentence).find() && !MUST_OK.matcher(sentence).find()) return "지시 말투";
        return null;
    }

    /**
     * E3, M3: 함정 문항(숨은 결함이 가리키는 문항, 흔한 오답이 있는 단답형)은 자료 하나를 읽어서는 안 풀려야 한다.
     * 단답형은 계산식이 칸 하나를 그대로 읽는 것이면 fail, 객관식은 정답 보기가 자료 문장 그대로면 fail.
     * 단답형끼리 계산식이나 답이 같으면(같은 계산 반복) fail
     */
    static GenCheckResultDto trapQuestions(BizDraftDto d, String corpus) {
        return trapQuestions(d, corpus, null);
    }

    /** 계산식의 v("파일", "조건", "열") 하나 */
    private static final Pattern CALC_REF = Pattern.compile("v\\(\"([^\"]*)\"\\s*,\\s*\"([^\"]*)\"\\s*,\\s*\"([^\"]*)\"\\s*\\)");

    /**
     * 이 정답이 계산식이 읽는 칸 중 하나와 같은 값인가(계산이 사실상 그 칸을 그대로 읽는 것과 같아 함정이 사라짐).
     * 표 전체의 칸과 비교하면 누계·차이처럼 둥근 값이 많은 표에서 우연히 다른 칸과 같아 오탐이 난다(2026-11-29 g26: 1800000-1300000=500000 이 다른 달 칸과 같음).
     * 10 미만 정수는 우연히 같기 쉬워 보지 않는다
     */
    static boolean singleCellValue(Double answer, String calc, BizTableService tables) {
        if (answer == null || tables == null || calc == null || (answer == Math.rint(answer) && Math.abs(answer) < 10)) return false;
        Matcher m = CALC_REF.matcher(calc);
        while (m.find()) {
            try {
                if (close(answer, tables.value(m.group(1), m.group(2), m.group(3)))) return true;
            } catch (IllegalArgumentException e) {
                // 없는 칸은 다른 검사(계산 검증)가 잡는다
            }
        }
        return false;
    }

    static GenCheckResultDto trapQuestions(BizDraftDto d, String corpus, BizTableService tables) {
        Set<Integer> trap = new LinkedHashSet<>();
        if (d.hiddenFlaws() != null) {
            for (var f : d.hiddenFlaws()) {
                if (f == null || f.caughtBy() == null) continue;
                Matcher m = Pattern.compile("(?:Q|문항\\s*)(\\d+)", Pattern.CASE_INSENSITIVE).matcher(f.caughtBy());
                while (m.find()) trap.add(Integer.parseInt(m.group(1)));
            }
        }
        String all = squash(corpus);
        List<String> bad = new ArrayList<>();
        boolean cellSame = false; // 정답이 칸 값 그대로인 문제가 있는가(설계도의 정의 탓)
        for (int i = 0; i < d.questions().size(); i++) {
            var q = d.questions().get(i);
            boolean isTrap = trap.contains(i + 1) || (q.type() == BizDraftDto.Type.SHORT && q.commonWrongAnswers() != null && !q.commonWrongAnswers().isEmpty());
            if (!isTrap) continue;
            if (q.type() == BizDraftDto.Type.SHORT) {
                String expr = q.calc().replaceAll("v\\(\"[^\"]*\"\\s*,\\s*\"[^\"]*\"\\s*,\\s*\"[^\"]*\"\\s*\\)", "V")
                        .replaceAll("round\\(|,\\s*\\d+\\)|[()\\s]", "");
                if (expr.equals("V")) bad.add("Q" + (i + 1) + " 는 자료 칸 하나를 그대로 읽는 문항입니다");
                else if (!q.accepted().isEmpty() && singleCellValue(BizTableService.num(q.accepted().get(0)), q.calc(), tables)) {
                    cellSame = true;
                    bad.add("Q" + (i + 1) + " 의 정답이 " + CELL_SAME); // 계산식이 있어도 값이 칸 하나와 같으면 함정이 사라진 것(설계도의 정의가 답을 정함)
                }
            } else {
                for (var c : q.choices()) {
                    String t = squash(c.content());
                    if (c.correct() && t.length() >= 10 && all.contains(t)) bad.add("Q" + (i + 1) + " 의 정답 보기가 자료 문장 그대로입니다");
                }
            }
        }
        for (int i = 0; i < d.questions().size(); i++) {
            for (int j = i + 1; j < d.questions().size(); j++) {
                var a = d.questions().get(i);
                var b = d.questions().get(j);
                if (a.type() != BizDraftDto.Type.SHORT || b.type() != BizDraftDto.Type.SHORT) continue;
                if (squash(a.calc()).equals(squash(b.calc())) || close(BizTableService.num(a.accepted().get(0)), BizTableService.num(b.accepted().get(0)))) {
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
        String q = d.followUps().get(2); // 형식 검사가 3개임을 확인했다
        List<String> hits = GenTextService.hits(d.trapKeywords(), q);
        if (!hits.isEmpty()) {
            return fail("3번째 후속 질문에 정답을 드러내는 말이 있습니다: " + hits.stream().map(h -> "'" + h + "'").toList()
                    + ". 핵심어 없이 검증 방법만 묻도록 고치세요.");
        }
        if (d.followUps().get(0).strip().equals(q.strip()) || d.followUps().get(1).strip().equals(q.strip())) {
            return fail("3번째 후속 질문이 앞의 공용 질문과 같습니다. 이 과제의 함정에 맞춘 질문 1개를 쓰세요.");
        }
        return ok("3번째 후속 질문이 따로 있고 핵심어가 없습니다.");
    }

    /**
     * E3: 숨은 결함이 1개 이상 선언돼 있고, 결함마다 설명·대조 방법이 있으며, 결함을 놓치면 답이나 결론이 달라진다.
     * caughtBy 는 "Q2" 처럼 문항 번호나 "결론". 단답형은 흔한 오답(함정에 빠진 값)이 있어야 하고(값이 정답과 다른지는 WRONG_ANSWERS 가 본다),
     * 객관식·결론은 함정 결론이 정답 결론과 달라야 한다(CONCLUSION 과 같은 기준). 필드가 없으면(옛 형식, null) warn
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
            Matcher m = Pattern.compile("(?:Q|문항\\s*)(\\d+)", Pattern.CASE_INSENSITIVE).matcher(by);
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

    // ── 형식 규칙 ─────────────────────────────

    /** 형식 실패에 다시 돌릴 단계를 붙인다: 설명·문서 글 → 작성, 문항·보기 → 문항 글+정답 쪽, 정답 쪽 항목 → 정답 쪽. 어디에도 안 맞으면 비움(설계도부터) */
    static GenCheckResultDto formatFail(String problem) {
        String d = problem == null ? "" : problem;
        GenCheckResultDto r = fail(d);
        if (d.contains("설명(description)") || d.contains("요구사항(requirements)") || d.contains("문서") || d.contains("PDF") || d.contains("쪽") || d.contains("후속")) return r.withStages("WRITING");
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
        if (isEmpty(d.description()) || d.description().stream().anyMatch(BizCheckService::blank)) return "설명(description)이 비어 있습니다.";
        if (isEmpty(d.requirements()) || d.requirements().stream().anyMatch(BizCheckService::blank)) return "요구사항(requirements)이 비어 있습니다.";
        if (d.followUps() == null || d.followUps().size() != 3 || d.followUps().stream().anyMatch(BizCheckService::blank)) return "후속 질문은 3개여야 합니다.";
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
            if (isEmpty(doc.pages()) || doc.pages().stream().anyMatch(BizCheckService::blank)) return "문서 쪽 글이 비어 있습니다: " + doc.path();
            try {
                int made = pdf.make(titleOf(doc.path()), doc.pages()).pageTexts().size();
                if (made != doc.pages().size()) return "문서 한 쪽의 글이 너무 길어 PDF 에서 쪽이 늘어납니다 (" + doc.path() + ": " + doc.pages().size() + "쪽 → " + made + "쪽). 쪽마다 900자 이내로 쓰세요.";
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
                if (isEmpty(q.accepted()) || q.accepted().stream().anyMatch(BizCheckService::blank)) return "단답형에 인정 답안이 없습니다: " + shorten(q.content());
                if (BizTableService.num(q.accepted().get(0)) == null) return "단답형 인정 답안 첫 번째는 숫자여야 합니다: " + q.accepted().get(0);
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
                    // "1-2" 같은 범위는 양 끝이 있는 쪽이면 된다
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

    // ── 풀이 ─────────────────────────────

    private static String solvePrompt(BizDraftDto d, Ctx ctx) {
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
        Matcher m = Pattern.compile("\\{[^{}]*\"answers\"[^{}]*\\}").matcher(text);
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

    // ── 공통 ─────────────────────────────

    /** 한 Draft 의 공통 계산: 형식 검사 결과, CSV 표, 문서 쪽 수 */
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

    public static String titleOf(String path) {
        String name = path.substring(path.lastIndexOf('/') + 1);
        return name.substring(0, name.lastIndexOf('.'));
    }

    static boolean close(Double a, Double b) {
        return a != null && b != null && Math.abs(a - b) <= Math.max(0.01, Math.abs(b) * 0.005);
    }

    private static String squash(String s) {
        return s.replaceAll("\\s+", "");
    }

    private static String trim(double v) {
        return v == Math.rint(v) ? String.valueOf((long) v) : String.valueOf(v);
    }

    private static String shorten(String s) {
        return s == null ? "" : s.length() > 40 ? s.substring(0, 40) + "…" : s;
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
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

    private static GenCheckResultDto ok(String detail) {
        return new GenCheckResultDto("", true, detail);
    }

    private static GenCheckResultDto fail(String detail) {
        return new GenCheckResultDto("", false, detail);
    }

    /** 통과하지 못했지만 다시 생성하지 않고 알리기만 하는 결과 */
    private static GenCheckResultDto warnResult(String detail) {
        return new GenCheckResultDto("", false, detail, GenCheckResultDto.WARN);
    }

    private static GenCheckResultDto skipped() {
        return fail("형식이 맞지 않아 확인하지 않았습니다.");
    }
}
