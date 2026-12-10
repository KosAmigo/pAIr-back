package com.pair.domain.taskgen.service;

import static com.pair.domain.taskgen.service.GenTextService.shorten;
import static com.pair.domain.taskgen.service.GenTextService.blank;
import static com.pair.domain.taskgen.service.BlueprintService.nz;

import com.pair.domain.taskgen.dto.BlueprintDto;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * BIZ 설계도 형식 검사. 체크리스트는 TaskPromptService.bizBlueprint 끝의 목록과 1:1 이다.
 * 공통 검사는 BlueprintService.commonProblems. 모델을 부르지 않는다
 */
final class BizBlueprintService {

    private BizBlueprintService() {}

    /** BIZ 형식 검사: 공통 + 문서·표 경로, 결론, 함정 근거, 문항 계획, 문항 보기, 숫자표, 다른 문항 정답 */
    static List<String> problems(BlueprintDto b) {
        List<String> bad = new ArrayList<>(BlueprintService.commonProblems(b));
        List<String> caseNames = b.cases().stream().map(BlueprintDto.Case::name).toList();
        if (b.flaws().stream().anyMatch(f -> !blank(f.caughtBy()) && !f.caughtBy().contains("결론") && caseNames.stream().noneMatch(n -> n != null && f.caughtBy().contains(n)))) {
            bad.add("결함의 caughtBy 는 사례(cases)의 name 중 하나여야 합니다");
        }
        if (b.docs().size() < 2 || b.docs().stream().anyMatch(d -> blank(d.path()) || !d.path().matches("자료/[\\p{L}\\p{N}_ ()\\-]+\\.pdf"))) bad.add("문서 계획(docs)이 2개 이상, 경로는 자료/이름.pdf 여야 합니다");
        if (b.tables().isEmpty()) bad.add("숫자표의 표(tables)가 1개 이상 있어야 합니다");
        for (var t : b.tables()) {
            if (t.path() == null || !BlueprintService.CSV_PATH.matcher(t.path()).matches()) bad.add("표 경로는 자료/이름.csv 여야 합니다: " + t.path());
            else if (nz(t.columns()).isEmpty() || nz(t.rows()).isEmpty() || t.rows().stream().anyMatch(r -> r.size() != t.columns().size())) bad.add("표 " + t.path() + " 는 머리글과 데이터 행이 있고 칸 수가 같아야 합니다");
        }
        List<String> paths = new ArrayList<>();
        b.tables().forEach(t -> paths.add(t.path()));
        b.docs().forEach(d -> paths.add(d.path()));
        paths.stream().filter(p -> paths.indexOf(p) != paths.lastIndexOf(p)).distinct().forEach(p -> bad.add("자료 경로가 두 번 있습니다: " + p + " (표와 문서 경로는 모두 달라야 합니다)"));
        if (b.conclusion() == null || blank(b.conclusion().correct()) || blank(b.conclusion().wrong())
                || GenTextService.norm(b.conclusion().correct()).equals(GenTextService.norm(b.conclusion().wrong()))) {
            bad.add("정답 결론과 함정에 빠진 결론(conclusion)이 서로 달라야 합니다");
        }
        if (b.flaws().stream().anyMatch(f -> blank(f.evidence()))) bad.add("숨은 결함마다 근거 문장(evidence)이 있어야 합니다");
        if (b.questionPlan().size() < 3) bad.add("문항 계획(questionPlan)이 3개 이상 있어야 합니다");
        for (var c : b.cases()) {
            if (blank(c.ask())) bad.add("사례 " + c.name() + " 에 구할 값(ask)이 있어야 합니다");
            int n = nz(c.choices()).size();
            boolean judgment = BizQuestionService.isJudgment(b, c);
            if (n > 0 && ((judgment ? n < 2 : n != 4) || (!judgment && BizQuestionService.correctIndex(nz(c.choices()), c.expected()) < 0))) {
                bad.add("사례 " + c.name() + " 의 보기(choices)는 정확히 4개이고 정답(expected)과 같은 값이 하나 있어야 합니다(판단 지점은 2개 이상)");
            }
            if (!judgment) {
                String shape = BizQuestionService.choiceShapeProblem(c);
                if (shape != null) bad.add(shape);
            }
        }
        bad.addAll(oneLetterIdProblems(b));
        bad.addAll(BizQuestionService.sameAnswerProblems(b));
        bad.addAll(BizNumbersService.blueprintProblems(b));
        bad.addAll(optionConflicts(b));
        return bad;
    }

    private static final Pattern ONE_HANGUL = Pattern.compile("^\\p{IsHangul}$");
    private static final Pattern ID_COLUMN = Pattern.compile("(?iu)\\bid\\b|ID|아이디|코드|번호|거래처|식별");

    /** CSV 의 식별 칸(거래 ID·코드)이 한 글자 한글("가", "나", "다")이면 응시자가 문항과 답에서 계속 그 글자를 본다(기준 Q8). 표 하나에 칸이 한 글자 한글인 곳이 있으면 문제 */
    static List<String> oneLetterIdProblems(BlueprintDto b) {
        List<String> bad = new ArrayList<>();
        for (var t : nz(b.tables())) {
            List<String> cols = nz(t.columns());
            for (int i = 0; i < cols.size(); i++) {
                final int col = i;
                if (cols.get(i) == null || !ID_COLUMN.matcher(cols.get(i)).find()) continue;
                List<String> cells = nz(t.rows()).stream().filter(r -> col < r.size() && r.get(col) != null).map(r -> r.get(col).strip()).toList();
                if (cells.stream().anyMatch(c -> ONE_HANGUL.matcher(c).matches())) {
                    bad.add("표 " + t.path() + " 의 '" + cols.get(i) + "' 열에 한 글자 한글 값(가, 나, 다 …)이 있습니다. 거래·항목 번호는 TX-001, 12-03-A 처럼 영문 숫자 묶음이나 이름으로 바꾸세요");
                    break;
                }
            }
        }
        return bad;
    }

    /** 필요한 문서 이름에서 주제어로 보지 않는 흔한 말(과제 제목의 낱말 중) */
    private static final Set<String> GENERIC_TITLE_WORDS = Set.of("검토", "보고", "보고서", "분석", "현황", "점검", "확인", "정리", "결산", "계획", "평가", "비교", "대조", "요약", "기획", "제안", "의사결정", "회신");

    /** 필요한 PDF 이름이 과제 제목의 주제어(3글자 이상)를 되풀이하면 이름만으로 필요한 문서가 드러난다(기준 6장 "필요한 문서는 과제 주제어를 되풀이하지 않고") */
    static List<String> topicNameProblems(BlueprintDto b) {
        if (blank(b.title())) return List.of();
        List<String> words = java.util.Arrays.stream(b.title().split("[\\s,·/()\\-]+")).map(String::strip)
                .filter(w -> w.length() >= 3 && w.matches("[\\p{IsHangul}]+") && !GENERIC_TITLE_WORDS.contains(w)).toList();
        List<String> bad = new ArrayList<>();
        for (String n : nz(b.neededFiles())) {
            if (!n.endsWith(".pdf")) continue;
            String stem = n.substring(n.lastIndexOf('/') + 1);
            words.stream().filter(stem::contains).findFirst().ifPresent(w -> bad.add("필요한 문서 이름 '" + stem + "' 이 과제 주제어 '" + w
                    + "' 를 되풀이합니다. 이름만으로 필요한 문서가 드러나니, 주제어 없이 발신 부서와 문서 종류 위주로 지으세요(관련 적은 자료와 같은 짜임으로)"));
        }
        return bad;
    }

    /** E6·M6 BIZ 목록 검사: 필요한 묶음 개수, 묶음은 문서·표 경로, 관련 적은 자료 꼴, 자료 전체 파일 수 */
    static List<String> materialProblems(BlueprintDto b, int minutes) {
        List<String> bad = new ArrayList<>();
        int[] r = BlueprintService.materialRange(true, minutes);
        List<String> planned = new ArrayList<>();
        nz(b.docs()).forEach(d -> planned.add(d.path()));
        nz(b.tables()).forEach(t -> planned.add(t.path()));
        BlueprintService.neededCount(bad, b, r, minutes);
        bad.addAll(topicNameProblems(b));
        for (String n : nz(b.neededFiles())) if (!planned.contains(n)) bad.add("필요한 묶음 파일이 문서 계획(docs)·표(tables)에 없습니다: " + n);
        BlueprintService.fillerShape(bad, b, planned, p -> p.matches("자료/[\\p{L}\\p{N}_ ()\\-]+\\.(pdf|csv)"), "자료/이름.pdf 또는 자료/이름.csv");
        Set<String> all = new LinkedHashSet<>(nz(b.neededFiles()));
        nz(b.fillers()).forEach(f -> all.add(f.path()));
        all.addAll(planned);
        BlueprintService.fileCount(bad, b, all.size(), r[2], r[3], minutes, "자료 전체(문서·CSV·관련 적은 자료)");
        return bad;
    }

    /**
     * 필요한 CSV(설계도 표) 전체가 맥락 한도의 20% 를 넘으면 문제(M6). 필요한 CSV 내용은 전부 설계도 표에서 오므로 설계도 때 바로 알 수 있다.
     * 관련 적은 CSV 는 세지 않는다(그 크기는 관련 적은 자료 단계가 맞춘다)
     */
    static List<String> csvBudgetProblems(BlueprintDto b, int minutes) {
        int csvMax = (int) (com.pair.domain.task.dto.AiLimitsDto.forMinutes(minutes).contextChars() * BizCheckService.CSV_SHARE_MAX);
        int csvTotal = nz(b.tables()).stream().mapToInt(BizLengthService::csvChars).sum();
        if (csvTotal <= csvMax) return List.of();
        return List.of("표(CSV) 전체가 약 " + csvTotal + "자로 맥락 한도의 20%(" + csvMax + "자)를 넘습니다. 문항에 필요한 행과 짧은 이름의 칸만 남기세요(머리글·쉼표·줄바꿈도 글자 수에 듭니다)");
    }

    /** 한 문항의 정답 값이 다른 문항의 보기나 문구(구할 값)에 들어 있으면 그 문항을 풀며 이 문항의 답이 드러난다 */
    static List<String> optionConflicts(BlueprintDto b) {
        List<String> bad = new ArrayList<>();
        for (var ci : nz(b.cases())) {
            if (ci.judgment() || blank(ci.expected())) continue;
            Pattern token = Pattern.compile("(?<![0-9.])" + Pattern.quote(ci.expected().strip()) + "(?![0-9.])");
            for (var cj : nz(b.cases())) {
                if (cj == ci || cj.name() == null || cj.name().equals(ci.name())) continue;
                if (nz(cj.choices()).stream().anyMatch(ch -> sameAnswer(ch, ci.expected()))) {
                    bad.add("사례 " + ci.name() + " 의 정답 값(" + ci.expected() + ")이 사례 " + cj.name() + " 의 보기에 있습니다. 다른 문항의 보기에는 이 값을 쓰지 마세요");
                } else if (ci.expected().strip().length() >= 3 && !blank(cj.ask()) && token.matcher(cj.ask()).find() && !namesOtherChoice(cj.ask(), ci)) {
                    bad.add("사례 " + ci.name() + " 의 정답 값(" + ci.expected() + ")이 사례 " + cj.name() + " 의 구할 값 문구에 있습니다");
                }
            }
        }
        return bad.stream().distinct().toList();
    }

    private static final Pattern NUMBER_TOKEN = Pattern.compile("-?\\d[\\d,]*(?:\\.\\d+)?");

    /**
     * 보기 글이 정답과 같은 값을 말하는가. 단위가 둘 다 적혔는데 다르면("2곳"과 "2회") 다른 값이다.
     * 한쪽만 단위가 있으면 0~9 같은 작은 정수는 우연히 겹치기 쉬워 같은 값으로 보지 않는다
     */
    static boolean sameAnswer(String choice, String expected) {
        if (blank(choice) || blank(expected)) return false;
        if (GenTextService.norm(choice).equals(GenTextService.norm(expected))) return true;
        if (!ValueService.same(choice, expected)) return false;
        String u1 = unitOf(choice), u2 = unitOf(expected);
        if (!u1.isEmpty() && !u2.isEmpty()) return u1.equals(u2);
        if (u1.equals(u2)) return true;
        return ValueService.values(expected).stream().noneMatch(ValueService::trivial);
    }

    /** 숫자를 뺀 나머지 글(단위·말). "2곳" → "곳", "총 600,000원 배정" → "총원배정" */
    private static String unitOf(String text) {
        return NUMBER_TOKEN.matcher(text).replaceAll("").replaceAll("[\\s.,]", "");
    }

    /** 문구가 이 정답과 함께 정답이 아닌 다른 보기(후보)도 부르면, 이름이 나온 것만으로는 답이 드러나지 않는다("가람뜰과 물결마당의 합계") */
    private static boolean namesOtherChoice(String ask, BlueprintDto.Case ci) {
        return nz(ci.choices()).stream().filter(ch -> !blank(ch) && !sameAnswer(ch, ci.expected())).anyMatch(ch -> ask.contains(ch.strip()));
    }

    private static final Pattern VALUE_NUM = Pattern.compile("(?<![\\d.,])\\d{1,3}(?:,\\d{3})+(?:\\.\\d+)?|(?<![\\d.,])\\d+(?:\\.\\d+)?");
    /** 값이 아닌 단위. "일"은 뺀다: "N월 N일"은 앞의 maskDates 가 지우므로, 남은 "270일"은 일수 기준 같은 문서 값이다(10차 380) */
    private static final Pattern NOT_VALUE = Pattern.compile("^\\s*(월|년|분기|쪽|페이지|번째|차|시(?!간))");
    private static final Pattern TYPE_TAG = Pattern.compile("^\\s*\\[?([RB]\\d+)");
    private static final Pattern Q_NUM = Pattern.compile("Q\\s*(\\d+)");
    /** 근거 문장 하나에 허용하는 값 숫자 수(입력 둘과 결과가 한 문장에 있으면 계산 규칙이 드러난다) */
    static final int MAX_EVIDENCE_NUMBERS = 2;
    /** 사실 문장이 CSV 칸 값을 옮겨 적어도 되는 수(한 문서만 읽어도 풀리는 것을 막는다) */
    static final int MAX_CSV_RESTATED_FACTS = 2;
    /** 근거·판단·사례로 쓰이지 않는 문서 배경 사실의 상한(제한시간별)과, 그중 숫자가 없는 것의 상한 */
    static int maxBackgroundFacts(int minutes) {
        return minutes <= 30 ? 6 : minutes <= 50 ? 10 : 14;
    }
    static final int MAX_BACKGROUND_WITHOUT_NUMBER = 5;

    /** 값 숫자(날짜·쪽·차례 단위 제외)를 정리해 모은다 */
    static Set<String> valueNumbers(String text) {
        Set<String> out = new LinkedHashSet<>();
        if (text == null) return out;
        text = BizNumbersService.maskDates(text);
        Matcher m = VALUE_NUM.matcher(text);
        while (m.find()) {
            if (NOT_VALUE.matcher(text.substring(m.end())).find()) continue;
            out.add(new BigDecimal(m.group().replace(",", "")).stripTrailingZeros().toPlainString());
        }
        return out;
    }

    /** 함정이 AI 기본 해석과 같지 않은지, 한 자료로 풀리지 않는지, 군더더기 사실이 없는지 본다. formTrap 은 "[B8 적용 순서] …" 꼴 */
    static List<String> qualityProblems(BlueprintDto b, int minutes, String formTrap) {
        List<String> bad = new ArrayList<>();
        for (var f : nz(b.flaws())) {
            String ref = f.caughtBy() == null ? "" : f.caughtBy();
            if (blank(f.wrongAnswer())) {
                bad.add("함정 '" + shorten(f.what()) + "' 에 defaultAnswer(함정을 놓치고 AI 기본 해석으로 풀었을 때 " + (ref.contains("결론") ? "결론" : ref + " 의 답") + ")가 있어야 합니다");
                continue;
            }
            Matcher q = Q_NUM.matcher(ref);
            if (!q.find()) continue;
            var c = nz(b.cases()).stream().filter(x -> x.name() != null && x.name().replace(" ", "").equalsIgnoreCase("Q" + q.group(1))).findFirst().orElse(null);
            if (c == null) continue;
            if (sameValue(f.wrongAnswer(), c.expected())) {
                bad.add(c.name() + " 의 정답(" + c.expected() + ")이 AI 기본 해석의 답과 같습니다. 자료를 읽지 않아도 맞히는 함정이니, 회사 해석이 기본 해석과 다른 규칙으로 바꾸세요");
            } else if (!nz(c.choices()).isEmpty() && nz(c.choices()).stream().noneMatch(ch -> sameValue(ch, f.wrongAnswer()))) {
                bad.add(c.name() + " 의 보기에 AI 기본 해석의 답(" + f.wrongAnswer() + ")이 있어야 합니다(다른 행의 값이 아니라 이 함정에 빠진 값을 오답 보기로)");
            }
        }
        // 2. 근거 문장 하나에 값 숫자 3개 이상이면 입력과 결과가 함께 있어 규칙이 드러난다
        for (var f : nz(b.flaws())) {
            if (valueNumbers(f.evidence()).size() > MAX_EVIDENCE_NUMBERS) {
                bad.add("함정 근거 문장에 값 숫자가 " + valueNumbers(f.evidence()).size() + "개입니다(" + MAX_EVIDENCE_NUMBERS + "개까지). 지난 사례의 입력은 CSV나 다른 문서에 두고, 이 문장에는 결과만 쓰세요: " + shorten(f.evidence()));
            }
        }
        // 3. 사실 문장이 CSV 칸 값을 옮겨 적으면 그 문서 하나로 풀린다
        Set<String> cells = BizNumbersService.tableNumbers(b);
        Set<String> figures = new LinkedHashSet<>();
        nz(b.figures()).forEach(x -> figures.addAll(BizNumbersService.numbers(x.value())));
        long restated = nz(b.facts()).stream().filter(f -> !"description".equals(f.place())).filter(f -> {
            Set<String> v = valueNumbers(f.text());
            return v.stream().anyMatch(n -> n.replace(".", "").length() >= 3 && cells.contains(n) && !figures.contains(n));
        }).count();
        if (restated > MAX_CSV_RESTATED_FACTS) {
            bad.add("사실 문장 " + restated + "개가 CSV 칸 값을 그대로 옮겨 적었습니다(" + MAX_CSV_RESTATED_FACTS + "개까지). 항목별 값은 CSV에만 두고, 문서에는 기준·기록·지난 합계만 쓰세요");
        }
        // 4. 근거·판단·사례로 쓰이지 않는 배경 사실은 적게(사람 행동만 적은 군더더기로 분량을 채우지 않는다)
        Set<String> used = usedFactTexts(b);
        List<BlueprintDto.Fact> background = nz(b.facts()).stream().filter(f -> !"description".equals(f.place()) && !used.contains(GenTextService.norm(f.text()))).toList();
        Set<String> items = itemNames(b);
        long noNumber = background.stream().filter(f -> BizNumbersService.numbers(f.text()).isEmpty() && items.stream().noneMatch(f.text()::contains)).count();
        if (background.size() > maxBackgroundFacts(minutes)) {
            bad.add("근거·판단·사례로 쓰이지 않는 배경 사실이 " + background.size() + "개입니다(" + minutes + "분은 " + maxBackgroundFacts(minutes) + "개까지). 사람이 무엇을 했다는 문장으로 분량을 채우지 말고 줄이세요");
        } else if (noNumber > MAX_BACKGROUND_WITHOUT_NUMBER) {
            bad.add("숫자가 없는 배경 사실이 " + noNumber + "개입니다(" + MAX_BACKGROUND_WITHOUT_NUMBER + "개까지). 기록 값·항목 이름이 있는 사실로 바꾸거나 줄이세요");
        }
        String assigned = tag(formTrap);
        for (var f : nz(b.flaws())) {
            String code = tag(f.what());
            if ("B5".equals(code) && !"B5".equals(assigned)) bad.add("누계 대 월별 값(B5)은 배정된 유형이 아닙니다. 배정된 유형(" + (assigned.isEmpty() ? "없음" : assigned) + ")만 쓰세요");
        }
        // 5-2. 같은 유형 함정 둘 이상이면 한 가지 눈치만으로 모두 풀린다(10차 379: 함정 3개가 모두 B5)
        java.util.Map<String, Integer> kinds = new java.util.TreeMap<>();
        for (var f : nz(b.flaws())) {
            String code = tag(f.what());
            if (!code.isEmpty()) kinds.merge(code, 1, Integer::sum);
        }
        kinds.forEach((code, n) -> {
            if (n > 1) bad.add("같은 유형 함정(" + code + ")이 " + n + "개입니다. 함정마다 다른 유형을 쓰세요");
        });
        // 6. 모든 문항이 함정 하나에 걸리면 기계적이다
        Set<Integer> caught = new LinkedHashSet<>();
        for (var f : nz(b.flaws())) {
            Matcher m = Q_NUM.matcher(f.caughtBy() == null ? "" : f.caughtBy());
            while (m.find()) caught.add(Integer.parseInt(m.group(1)));
        }
        long questions = nz(b.cases()).stream().filter(c -> !c.judgment()).count();
        if (questions >= 4 && caught.size() >= questions) bad.add("모든 문항이 함정에 걸립니다. 함정과 상관없이 자료 두 곳을 읽어야 하는 문항을 하나 이상 두세요");
        // 7. 60분 과제는 함정 둘 이상(12차 426: 설계도 재시도 중 하나가 빠져 비함정 4문항을 AI가 모두 맞힘)
        if (minutes >= MIN_MINUTES_TWO_TRAPS && nz(b.flaws()).size() < 2) bad.add(minutes + "분 과제는 함정이 2개 이상이어야 합니다(지금 " + nz(b.flaws()).size() + "개). 다른 유형의 함정을 하나 더 넣으세요");
        bad.addAll(b9ValueProblems(b));
        bad.addAll(csvOnlyProblems(b));
        bad.addAll(trapFactProblems(b));
        bad.addAll(repeatedTrapProblems(b));
        bad.addAll(evidenceNamesRuleProblems(b));
        bad.addAll(b10NameProblems(b));
        bad.addAll(BizExposureService.proceduralProblems(b));
        bad.addAll(BizExposureService.confirmedValueProblems(b));
        bad.addAll(BizExposureService.alternativeProblems(b));
        bad.addAll(BizExposureService.askProblems(b));
        return bad;
    }

    static final int MIN_MINUTES_TWO_TRAPS = 60;
    private static final Pattern EXCLUDE_VALUE = Pattern.compile("취소|중복|재처리|환불|반품|무효|재주문|체험");

    /**
     * B9 실적 정의 함정인데 CSV 한 열의 값이 첫 완료, 취소, 중복, 재처리처럼 포함과 제외를 행 값으로 나눠 놓으면 열을 훑는 것만으로 규칙이 드러난다
     * (12차 424: AI가 "첫 완료만"으로 읽어 함정을 맞혔다). 열 이름이 아니라 열 값을 본다
     */
    static List<String> b9ValueProblems(BlueprintDto b) {
        if (nz(b.flaws()).stream().noneMatch(f -> "B9".equals(tag(f.what())))) return List.of();
        List<String> bad = new ArrayList<>();
        for (var t : nz(b.tables())) {
            int cols = nz(t.columns()).size();
            for (int c = 0; c < cols; c++) {
                Set<String> kinds = new LinkedHashSet<>();
                for (var row : nz(t.rows())) {
                    if (c >= row.size() || row.get(c) == null) continue;
                    Matcher m = EXCLUDE_VALUE.matcher(row.get(c));
                    if (m.find()) kinds.add(m.group());
                }
                if (kinds.size() >= 2) {
                    bad.add("B9 실적 정의 함정인데 " + t.path() + " 의 '" + t.columns().get(c) + "' 열 값이 포함과 제외(" + String.join(", ", kinds) + ")를 행마다 나눠 적어 규칙이 드러납니다. "
                            + "취소, 중복, 재처리를 행으로 나누지 말고 한 열의 합계로 두세요");
                    break;
                }
            }
        }
        return bad;
    }

    /** 근거·판단·사례로 쓰이는 사실 문장(norm). 여기 없는 문서 사실이 배경 사실이다 */
    static Set<String> usedFactTexts(BlueprintDto b) {
        Set<String> used = new LinkedHashSet<>();
        nz(b.flaws()).forEach(f -> used.add(GenTextService.norm(f.evidence())));
        nz(b.cases()).forEach(c -> used.add(GenTextService.norm(c.basis())));
        for (var j : nz(b.judgments())) {
            used.add(GenTextService.norm(j.basis()));
            nz(j.options()).forEach(o -> used.add(GenTextService.norm(o.fact())));
        }
        return used;
    }

    /** CSV 의 글 칸(항목 이름: 사업·주방·모임 이름). 이 이름이 든 배경 사실은 기록 대상이 있는 사실로 본다(기준 문서 5장 "숫자나 항목 이름이 없는 배경 문장") */
    static Set<String> itemNames(BlueprintDto b) {
        Set<String> out = new LinkedHashSet<>();
        for (var t : nz(b.tables())) for (var row : nz(t.rows())) for (String c : row) {
            if (c != null && c.strip().length() >= 2 && !c.matches(".*\\d.*")) out.add(c.strip());
        }
        return out;
    }

    /**
     * 함정과 상관없는 문항의 근거 문장에 문서에만 있는 값(기준값·한도·단가·지난 합계)이 없으면 CSV 칸만 읽거나 더해서 풀린다.
     * 그런 문항은 AI가 CSV 하나로 바로 맞히고 문서를 읽을 이유를 만들지 못한다(기준 문서 5장 "한 문서로 풀리지 않는다", 2026-12-02 백업 6개 중 5개)
     */
    static List<String> csvOnlyProblems(BlueprintDto b) {
        Set<String> trap = new LinkedHashSet<>();
        nz(b.flaws()).forEach(f -> trap.addAll(trapQuestionNames(b, f)));
        Set<String> cells = BizNumbersService.tableNumbers(b);
        Set<String> criterionCells = criterionColumnNumbers(b);
        List<String> bad = new ArrayList<>();
        for (var c : nz(b.cases())) {
            if (c.judgment() || c.name() == null || trap.contains(c.name())) continue;
            Set<String> docValues = new LinkedHashSet<>(valueNumbers(c.basis()));
            Set<String> criteria = criterionValues(c.basis());
            // 기준 말(기준·한도·단가·예산·이상·미만 …) 옆 값은 우연히 CSV 다른 칸과 같아도 문서 값이다(2026-12-02 paid-course: 기준액 4000000원이 한 강좌 매출 칸과 같아 오탐).
            // 다만 CSV 에 기준·한도 열이 있고 그 열에 같은 값이 있으면 CSV 로 풀리므로 문서 값이 아니다
            docValues.removeIf(n -> cells.contains(n) && (!criteria.contains(n) || criterionCells.contains(n)));
            if (docValues.isEmpty()) {
                bad.add("사례 " + c.name() + " 의 근거 문장에 문서에만 있는 값(기준값·한도·단가·지난 합계)이 없습니다. CSV 칸만 읽거나 더하는 문항은 CSV 하나로 풀리니, 문서의 기준값과 CSV 값을 함께 써야 답이 나오게 바꾸세요: " + shorten(c.basis()));
            }
        }
        return bad;
    }

    /** 기준값을 말하는 낱말: 값 앞(12자 안)에 오거나 값 바로 뒤에 온다 */
    private static final Pattern CRITERION_BEFORE = Pattern.compile("(기준|한도|상한|하한|단가|예산|목표|심사선|배정액|기준액|요건)[^.]{0,12}$");
    private static final Pattern CRITERION_AFTER = Pattern.compile("^\\s*(원|%|퍼센트|개|건|명|시간|회|대|곳)?\\s*(이상|이하|미만|초과|까지|이내)");
    private static final Pattern CRITERION_COLUMN = Pattern.compile("기준|한도|상한|하한|목표|단가|예산");

    /** 기준 말과 붙어 있는 값 숫자("기준액은 4000000원", "80% 미만") */
    static Set<String> criterionValues(String text) {
        Set<String> out = new LinkedHashSet<>();
        if (text == null) return out;
        String t = BizNumbersService.maskDates(text);
        Matcher m = VALUE_NUM.matcher(t);
        while (m.find()) {
            if (NOT_VALUE.matcher(t.substring(m.end())).find()) continue;
            if (CRITERION_BEFORE.matcher(t.substring(0, m.start())).find() || CRITERION_AFTER.matcher(t.substring(m.end())).find()) {
                out.add(new BigDecimal(m.group().replace(",", "")).stripTrailingZeros().toPlainString());
            }
        }
        return out;
    }

    /** 이름에 기준·한도·목표 같은 말이 든 CSV 열의 숫자(이 열에 있는 기준값은 CSV 하나로 풀린다) */
    private static Set<String> criterionColumnNumbers(BlueprintDto b) {
        Set<String> out = new LinkedHashSet<>();
        for (var t : nz(b.tables())) {
            List<String> cols = nz(t.columns());
            for (int i = 0; i < cols.size(); i++) {
                if (cols.get(i) == null || !CRITERION_COLUMN.matcher(cols.get(i)).find()) continue;
                for (var row : nz(t.rows())) if (i < row.size()) out.addAll(BizNumbersService.numbers(row.get(i)));
            }
        }
        return out;
    }

    private static final Pattern EXCLUDE_VERB =Pattern.compile("제외|뺀|빼고|차감|제하|미포함|포함하지");
    /** 열 이름에서 항목을 가리키지 않는 낱말 */
    private static final Set<String> GENERIC_HEADER_WORDS = Set.of("건수", "금액", "합계", "수량", "비율", "평균", "전체", "합산", "누계", "총액");
    /** 근거 문장이 제외하는 항목을 CSV 열 이름으로 직접 말하는 낱말 수(이 수 이상이면 규칙 문장) */
    static final int EVIDENCE_COLUMN_WORDS = 3;

    /**
     * 함정 근거 문장이 제외·차감 동사와 함께 CSV 열 이름의 낱말을 여러 개 그대로 말하면 계산 규칙이 드러난다.
     * 근거는 출처·시스템·기준 이름만 말하고 무엇을 뺐는지는 다른 자료와 대조해야 알 수 있어야 한다
     */
    static List<String> evidenceNamesRuleProblems(BlueprintDto b) {
        List<String> bad = new ArrayList<>();
        Set<String> words = new LinkedHashSet<>();
        for (var t : nz(b.tables())) for (String col : nz(t.columns())) for (String w : col.split("[\\s_()\\-]+")) if (w.length() >= 2 && !GENERIC_HEADER_WORDS.contains(w)) words.add(w);
        for (var f : nz(b.flaws())) {
            String ev = f.evidence() == null ? "" : f.evidence().replaceAll("\\s+", "");
            if (!EXCLUDE_VERB.matcher(ev).find()) continue;
            List<String> named = words.stream().filter(w -> ev.contains(w)).toList();
            if (named.size() >= EVIDENCE_COLUMN_WORDS) {
                bad.add("함정 근거 문장이 제외할 항목을 열 이름 그대로 말합니다(" + named + "). 계산 규칙이 드러나니, 근거는 어떤 기준·시스템·목록을 썼다는 출처만 적고 무엇을 뺐는지는 다른 자료와 대조해야 알게 바꾸세요: " + shorten(f.evidence()));
            }
        }
        return bad;
    }

    private static final Pattern RULE_VERB = Pattern.compile("옮겼|옮겨|가져왔|가져와|사용했|사용한다|사용함|쓴다|쓴다고|쓰는|기준으로|읽었|집계했|따른다|따라|에서\\s*뽑");
    private static final Pattern SOURCE_WORD = Pattern.compile("([가-힣A-Za-z]{1,10})\\s*자료원");

    /**
     * 13차 443(B10): 지난 값 대조형 함정의 근거 문장이 CSV 에 있는 값 이름(자료원, 월, 시스템 이름)을 "~에서 옮겼다고 설명함"처럼 규칙으로 말하면
     * 근거 문서 하나로 풀려 함정이 안 통한다. 또 비함정 문항 문장이 함정 문항에 없는 "X 자료원" 이름을 쓰면 두 문항을 나란히 읽는 것만으로 자료원이 다르다는 힌트가 된다.
     * 모두 값 이름을 문장에서 빼고 지난 값(결과)과 CSV 열 값을 이어야 보이게 바꾸게 한다
     */
    static List<String> b10NameProblems(BlueprintDto b) {
        List<String> bad = new ArrayList<>();
        Set<String> values = new LinkedHashSet<>();
        for (var t : nz(b.tables())) {
            for (var row : nz(t.rows())) {
                for (String cell : row) {
                    if (cell != null && cell.strip().length() >= 2 && !cell.strip().matches(".*\\d.*")) values.add(cell.strip().replaceAll("\\s+", ""));
                }
            }
        }
        for (var f : nz(b.flaws())) {
            if (!"B10".equals(tag(f.what()))) continue;
            String ev = f.evidence() == null ? "" : f.evidence().replaceAll("\\s+", "");
            if (RULE_VERB.matcher(f.evidence() == null ? "" : f.evidence()).find()) {
                List<String> named = values.stream().filter(ev::contains).limit(3).toList();
                if (!named.isEmpty()) {
                    bad.add("B10 함정 근거 문장이 값 이름(" + named + ")을 규칙처럼 말합니다. 어느 자료원·월·시스템을 썼는지는 쓰지 말고 지난 값(결과)만 적어 CSV 열 값과 이어야 보이게 바꾸세요: " + shorten(f.evidence()));
                }
            }
            Set<String> trapNames = new LinkedHashSet<>(trapQuestionNames(b, f));
            Set<String> trapSources = new LinkedHashSet<>();
            for (var c : nz(b.cases())) {
                if (c.judgment() || c.name() == null || !trapNames.contains(c.name())) continue;
                Matcher m = SOURCE_WORD.matcher(c.ask() == null ? "" : c.ask());
                while (m.find()) trapSources.add(m.group(1));
            }
            for (var c : nz(b.cases())) {
                if (c.judgment() || c.name() == null || trapNames.contains(c.name())) continue;
                Matcher m = SOURCE_WORD.matcher(c.ask() == null ? "" : c.ask());
                while (m.find()) {
                    if (!trapSources.contains(m.group(1))) {
                        bad.add("비함정 문항 " + c.name() + " 이 함정 문항에 없는 자료원 이름('" + m.group(1) + " 자료원')을 씁니다. 두 문항을 나란히 읽으면 자료원이 다르다는 힌트가 되니 자료원 이름 없는 말(표 이름, 기록 이름)로 바꾸세요");
                        break;
                    }
                }
            }
        }
        return bad;
    }

    /** 함정 근거 사실(결함 근거 문장 + 문항 사례의 근거 문장) 2개 이상이 문서 한 곳에만 있으면 그 문서 하나만 붙여도 풀린다(기준 M6: 근거는 2개 이상 문서에 나뉨) */
    static final int TRAP_FACTS_SPLIT_MIN = 2;

    /** 함정 근거 문장(정규화): 결함 근거와 판단 아닌 문항 사례의 근거 */
    private static Set<String> trapSentences(BlueprintDto b) {
        Set<String> trap = new LinkedHashSet<>();
        nz(b.flaws()).forEach(f -> trap.add(GenTextService.norm(f.evidence())));
        nz(b.cases()).stream().filter(c -> !c.judgment()).forEach(c -> trap.add(GenTextService.norm(c.basis())));
        return trap;
    }

    /**
     * 부분 수정이 못 고친 설계도 문제 중 코드가 고칠 수 있는 것을 고친다(내용을 새로 쓰지 않고 자리만 옮긴다).
     * 함정 사실이 한 문서에 몰림 → 결함 근거 사실 하나를 다른 필요한 문서로 옮김, 필요한 묶음 초과 → 사실 근거가 없는 문서를 관련 적은 자료로 내림.
     * 고칠 게 없으면 같은 설계도를 돌려준다
     */
    static BlueprintDto codeFixed(BlueprintDto b, int minutes) {
        return trimNeeded(spreadTrapFacts(b), minutes);
    }

    private static BlueprintDto spreadTrapFacts(BlueprintDto b) {
        if (trapFactProblems(b).isEmpty()) return b;
        Set<String> trap = trapSentences(b);
        String crowded = nz(b.facts()).stream().filter(f -> f.place() != null && trap.contains(GenTextService.norm(f.text()))).map(BlueprintDto.Fact::place).findFirst().orElse(null);
        List<String> docs = nz(b.docs()).stream().map(BlueprintDto.Doc::path).filter(p -> !p.equals(crowded)).toList();
        String target = docs.stream().filter(p -> nz(b.neededFiles()).contains(p)).findFirst().orElse(docs.isEmpty() ? null : docs.getFirst());
        if (crowded == null || target == null) return b;
        Set<String> evidence = new LinkedHashSet<>();
        nz(b.flaws()).forEach(f -> evidence.add(GenTextService.norm(f.evidence())));
        List<BlueprintDto.Fact> facts = new ArrayList<>(b.facts());
        for (int i = 0; i < facts.size(); i++) {
            BlueprintDto.Fact f = facts.get(i);
            if (crowded.equals(f.place()) && evidence.contains(GenTextService.norm(f.text()))) {
                facts.set(i, new BlueprintDto.Fact(f.text(), target));
                return b.withPlan(facts, b.docs(), b.neededFiles(), b.fillers());
            }
        }
        return b;
    }

    /** 필요한 묶음이 상한보다 많으면, 사례 근거·결함 근거·판단 근거 사실이 하나도 없는 문서(표는 항상 쓰임)를 관련 적은 자료로 내린다. 그 문서의 사실은 남는 필요한 문서로 옮긴다 */
    private static BlueprintDto trimNeeded(BlueprintDto b, int minutes) {
        int max = BlueprintService.materialRange(true, minutes)[1];
        List<String> needed = new ArrayList<>(nz(b.neededFiles()));
        if (needed.size() <= max) return b;
        Set<String> used = new LinkedHashSet<>(trapSentences(b));
        nz(b.judgments()).forEach(j -> {
            used.add(GenTextService.norm(j.basis()));
            nz(j.options()).forEach(o -> used.add(GenTextService.norm(o.fact())));
        });
        List<BlueprintDto.Doc> docs = new ArrayList<>(nz(b.docs()));
        List<BlueprintDto.Fact> facts = new ArrayList<>(nz(b.facts()));
        List<BlueprintDto.Filler> fillers = new ArrayList<>(nz(b.fillers()));
        for (BlueprintDto.Doc d : List.copyOf(docs)) {
            if (needed.size() <= max) break;
            if (!needed.contains(d.path()) || docs.size() <= 2) continue;
            if (facts.stream().anyMatch(f -> d.path().equals(f.place()) && used.contains(GenTextService.norm(f.text())))) continue;
            String keep = docs.stream().map(BlueprintDto.Doc::path).filter(p -> !p.equals(d.path()) && needed.contains(p)).findFirst().orElse(null);
            if (keep == null) continue;
            docs.remove(d);
            needed.remove(d.path());
            facts.replaceAll(f -> d.path().equals(f.place()) ? new BlueprintDto.Fact(f.text(), keep) : f);
            fillers.add(new BlueprintDto.Filler(d.path(), blank(d.role()) ? "일반 업무 문서" : d.role(), false));
        }
        return needed.size() > max ? b : b.withPlan(facts, docs, needed, fillers);
    }

    static List<String> trapFactProblems(BlueprintDto b) {
        Set<String> trap = trapSentences(b);
        Set<String> places = new LinkedHashSet<>();
        int n = 0;
        for (var f : nz(b.facts())) {
            if (f.place() == null || "description".equals(f.place()) || !trap.contains(GenTextService.norm(f.text()))) continue;
            n++;
            places.add(f.place());
        }
        return n >= TRAP_FACTS_SPLIT_MIN && places.size() == 1
                ? List.of("함정을 세우는 사실(결함 근거와 문항 근거) " + n + "개가 모두 " + places.iterator().next() + " 한 문서에 있습니다. 그 문서 하나만 붙여도 풀리니 서로 다른 문서에 나눠 두세요(열·용어 설명은 계산 방향을 암시하지 않게)")
                : List.of();
    }

    /** 같은 함정에서 나온 문항(단답과 객관식을 합쳐)은 2개까지, 다른 단답들의 합·차인 합산 문항 금지 */
    static final int MAX_SAME_TRAP_SHORTS = 2;

    /** 함정이 답을 바꾸는 문항: 함정의 caughtBy 가 그 문항이거나, 근거 문장이 같거나, 객관식 보기에 함정에 빠진 답(wrongAnswer)이 있다 */
    static List<String> trapQuestionNames(BlueprintDto b, BlueprintDto.Flaw f) {
        String ev = GenTextService.norm(f.evidence());
        String wrong = GenTextService.norm(f.wrongAnswer());
        List<String> names = new ArrayList<>();
        for (var c : nz(b.cases())) {
            if (c.judgment() || c.name() == null) continue;
            boolean caught = f.caughtBy() != null && f.caughtBy().replace(" ", "").contains(c.name().replace(" ", ""));
            boolean sameBasis = !ev.isEmpty() && ev.equals(GenTextService.norm(c.basis()));
            boolean wrongChoice = !wrong.isEmpty() && nz(c.choices()).stream().anyMatch(ch -> GenTextService.norm(ch).equals(wrong));
            if (caught || sameBasis || wrongChoice) names.add(c.name());
        }
        return names;
    }

    static List<String> repeatedTrapProblems(BlueprintDto b) {
        List<String> bad = new ArrayList<>();
        List<BlueprintDto.Case> shorts = nz(b.cases()).stream().filter(c -> !c.judgment() && nz(c.choices()).isEmpty()).toList();
        Set<String> all = new LinkedHashSet<>();
        for (var f : nz(b.flaws())) {
            List<String> names = trapQuestionNames(b, f);
            all.addAll(names);
            if (names.size() > MAX_SAME_TRAP_SHORTS) {
                bad.add("같은 함정에서 나온 문항(단답·객관식)이 " + names.size() + "개입니다(" + names + "). " + MAX_SAME_TRAP_SHORTS + "개까지만 두고 나머지는 다른 계산이나 판단 문항으로 바꾸세요");
            }
        }
        int limit = MAX_SAME_TRAP_SHORTS + Math.max(0, nz(b.flaws()).size() - 1);
        if (all.size() > limit && bad.isEmpty()) {
            bad.add("함정에서 나온 문항(단답·객관식)이 " + all.size() + "개입니다(" + all + "). 함정 문항은 " + limit + "개까지, 나머지는 다른 계산이나 판단을 묻게 바꾸세요");
        }
        List<Double> values = shorts.stream().map(c -> BizTableService.num(c.expected())).toList();
        for (int i = 0; i < shorts.size(); i++) {
            if (BizCheckService.isSumOfOthers(values, i)) bad.add("단답 " + shorts.get(i).name() + " 의 답이 다른 단답들의 합·차입니다(합산 문항 금지)");
        }
        return bad;
    }

    private static String tag(String s) {
        if (s == null) return "";
        Matcher m = TYPE_TAG.matcher(s);
        return m.find() ? m.group(1) : "";
    }

    private static boolean sameValue(String a, String b) {
        if (blank(a) || blank(b)) return false;
        if (GenTextService.norm(a).equals(GenTextService.norm(b))) return true;
        Set<String> x = valueNumbers(a);
        Set<String> y = valueNumbers(b);
        return !x.isEmpty() && x.equals(y);
    }

}
