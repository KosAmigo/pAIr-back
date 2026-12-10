package com.pair.domain.taskgen.service;

import static com.pair.domain.taskgen.service.GenTextService.blank;
import static com.pair.domain.taskgen.service.GenTextService.nz;

import com.pair.domain.taskgen.dto.BlueprintDto;
import com.pair.domain.taskgen.dto.CommandListDto;
import com.pair.domain.taskgen.dto.CommandListDto.ArgType;
import com.pair.domain.taskgen.dto.CommandListDto.Command;
import com.pair.domain.taskgen.dto.CommandListDto.Kind;
import com.pair.domain.taskgen.dto.CommandListDto.Order;
import com.pair.domain.taskgen.dto.CommandListDto.OrderBy;
import com.pair.domain.taskgen.dto.CommandListDto.Output;
import com.pair.domain.taskgen.dto.DevDraftDto.FileDraft;
import com.pair.domain.taskgen.dto.DevOutputBlueprintDto;
import com.pair.domain.taskgen.dto.OutputCaseDto;
import com.pair.infra.sandbox.CodeRunner;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 출력 비교형 개발 과제의 명령 목록·사례 규칙(pAIr-docs 설계/출력_비교형_개발_과제.md 2~4절)을 코드로 확인하고,
 * 사례 파일·입출력 형식 글을 만든다. 기대 출력은 Java 정답 + 생성한 Main 을 실행기로 돌려 만든다. 모델을 부르지 않는다
 */
final class OutputCaseService {

    private OutputCaseService() {}

    static final String CASES_DIR = "cases/";
    static final String MY_INPUT = CASES_DIR + "my_1.in";
    static final String JAVA_MAIN = "src/Main.java";
    /** 생성 Main 이 예외로 끝난 명령 대신 내는 줄 */
    static final String ERROR = "ERROR";
    /** 사례 하나의 입력 줄 상한(읽기 쉽게, 실행 시간 안에) */
    static final int MAX_INPUT_LINES = 30;

    /** 검사 이름 */
    static final String CASE_INPUT_CHECK = "사례 입력이 Main 에서 읽힘";
    static final String ANSWER_RUN_CHECK = "정답으로 기대 출력을 만듦";
    static final String REPRO_CHECK = "기대 출력이 실행마다 같음";
    static final String START_COMPILE_CHECK = "시작 코드가 Main 과 함께 컴파일됨";
    static final String ORDER_CHECK = "목록 출력이 정한 순서임";
    static final String PLAN_CHECK ="계획한 기대 결과와 실제 출력";

    private static final Pattern SAMPLE_NAME = Pattern.compile("sample_\\d+");
    private static final Pattern HIDDEN_NAME = Pattern.compile("(required|optional)_\\d+");
    private static final Pattern API = Pattern.compile("^\\s*(기존|추가)\\s*:\\s*([A-Za-z_]\\w*)\\.([a-z]\\w*)\\s*\\((.*)\\)\\s*(?::\\s*(.+?))?\\s*$");
    private static final Pattern INT = Pattern.compile("-?\\d{1,18}");
    private static final Pattern DATE = Pattern.compile("\\d{4}-\\d{2}-\\d{2}");
    private static final Pattern DATETIME = Pattern.compile("(\\d{4}-\\d{2}-\\d{2})T(\\d{2}):(\\d{2})");

    /** 제한 시간별 사례 개수 {sample, required, optional} (규칙 문서 4절) */
    static int[] counts(int minutes) {
        if (minutes <= 30) return new int[] {2, 4, 2};
        if (minutes <= 50) return new int[] {2, 6, 3};
        return new int[] {3, 8, 4};
    }

    /** 공개 API 한 줄: 기존/추가, 클래스, 메서드, 매개변수 타입 목록, 반환형(없으면 "") */
    record Signature(boolean added, String cls, String method, List<String> paramTypes, String returnType) {}

    static Signature signature(String api) {
        if (api == null) return null;
        Matcher m = API.matcher(api);
        if (!m.matches()) return null;
        List<String> types = new ArrayList<>();
        for (String p : splitTop(m.group(4))) {
            String t = p.strip();
            if (t.isEmpty()) continue;
            int cut = t.lastIndexOf(' ');
            types.add((cut < 0 ? t : t.substring(0, cut)).strip());
        }
        return new Signature(m.group(1).equals("추가"), m.group(2), m.group(3), types, m.group(5) == null ? "" : m.group(5).strip());
    }

    /** api 한 항목의 매개변수 이름들(시그니처 순서). 모양이 틀리면 빈 목록 */
    static List<String> paramNames(String api) {
        if (api == null) return List.of();
        Matcher m = API.matcher(api);
        if (!m.matches()) return List.of();
        List<String> names = new ArrayList<>();
        for (String p : splitTop(m.group(4))) {
            String t = p.strip();
            if (t.isEmpty()) continue;
            names.add(t.substring(t.lastIndexOf(' ') + 1));
        }
        return names;
    }

    /** 제네릭 안의 쉼표는 나누지 않는다 */
    private static List<String> splitTop(String s) {
        List<String> out = new ArrayList<>();
        int depth = 0, from = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '<') depth++;
            else if (c == '>') depth--;
            else if (c == ',' && depth == 0) {
                out.add(s.substring(from, i));
                from = i + 1;
            }
        }
        out.add(s.substring(from));
        return out;
    }

    /** 명령 인자 종류에 맞는 Java 매개변수 타입(Main 이 이 타입으로 바꿔 넘긴다) */
    private static boolean argFits(ArgType a, String javaType) {
        return switch (a) {
            case INT -> javaType.equals("long");
            case STRING -> javaType.equals("String");
            case DATE -> javaType.equals("LocalDate");
            case DATETIME -> javaType.equals("LocalDateTime");
            case BOOL -> javaType.equals("boolean");
        };
    }

    /** 조회 명령 출력 변환에 맞는 반환형(Main 이 그대로 글로 바꾼다. List 가 아닌 모음·Optional 은 모양이 언어마다 달라진다) */
    private static boolean outputFits(Output o, String ret) {
        return switch (o) {
            case INT -> ret.equals("long") || ret.equals("int");
            case BOOL -> ret.equals("boolean");
            case STRING -> ret.equals("String");
            case LIST -> ret.startsWith("List<");
            case NONE -> true;
        };
    }

    /** 명령 목록의 빈 문자열 칸을 null 로(모델은 구조화 출력에서 null 대신 "" 를 낸다). 날짜 인자가 있는데 C++ 날짜 헤더가 없으면 패키지 폴더의 date.h */
    static CommandListDto normalized(CommandListDto l) {
        if (l == null) return null;
        String javaImport = orNull(l.javaImport());
        boolean dates = nz(l.commands()).stream().anyMatch(c -> c != null && nz(c.args()).stream().anyMatch(a -> a == ArgType.DATE || a == ArgType.DATETIME))
                || nz(l.constructorArgs()).stream().anyMatch(a -> a != null && (a.type() == ArgType.DATE || a.type() == ArgType.DATETIME));
        String dateHeader = orNull(l.cppDateHeader());
        if (dates && dateHeader == null && javaImport != null && javaImport.contains(".")) {
            dateHeader = javaImport.substring(0, javaImport.lastIndexOf('.')).replace('.', '/') + "/date.h";
        }
        List<Command> commands = nz(l.commands()).stream().filter(java.util.Objects::nonNull)
                .map(c -> new Command(c.name() == null ? null : c.name().strip(), c.kind(), c.args(), c.method() == null ? null : c.method().strip(),
                        c.kind() == Kind.ACTION ? null : c.output(), c.output() == Output.LIST || c.output() == Output.STRING ? c.order() : null)).toList();
        return new CommandListDto(orNull(l.className()), javaImport, orNull(l.pythonModule()), orNull(l.cppHeader()), dateHeader,
                orNull(l.cppDateType()), orNull(l.cppDateTimeType()), nz(l.constructorArgs()), commands);
    }

    private static String orNull(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }

    /**
     * 출력 비교형 설계도 형식 검사(프롬프트 체크리스트와 1:1): 공통 + 명령 목록 모양·API 와 맞음 + 사례 이름·개수 + sample 은 결함을 겨누지 않음 +
     * required 에 결함 겨냥 1개 이상 + 결함 사례는 추가 명령을 부르지 않음 + 추가 명령마다 sample·required 사례. 테스트형의 예(examples) 검사는 하지 않는다
     */
    static List<String> blueprintProblems(DevOutputBlueprintDto o, BlueprintDto b, int minutes) {
        return blueprintProblems(o, b, minutes, "");
    }

    static List<String> blueprintProblems(DevOutputBlueprintDto o, BlueprintDto b, int minutes, String trap) {
        List<String> bad = new ArrayList<>(BlueprintService.commonProblems(b));
        bad.addAll(LanguageRuleService.languageNameProblems(b));
        bad.addAll(DevBlueprintService.pinnedJudgments(b));
        bad.addAll(DevBlueprintService.flawHidden(b));
        if (TaskWritingService.comparesExisting(b.scenario())) bad.add("상황(scenario)이 기존 동작을 기록과 대조·검토하는 작업을 말합니다: " + b.scenario() + ". 상황은 추가할 기능과 업무 배경만 쓰세요");
        for (var f : nz(b.facts())) {
            if (BlueprintService.DESCRIPTION.equals(f.place()) && TaskWritingService.comparesExisting(f.text())) {
                bad.add("설명 자리 사실이 기존 동작을 기록과 대조·검토하는 작업을 말합니다: " + f.text() + ". 이런 문장은 결함을 가리키니 빼세요");
            }
        }
        if (nz(b.api()).isEmpty()) bad.add("공개 API(api)가 있어야 합니다");
        bad.addAll(commandProblems(o.commandList(), b.api()));
        bad.addAll(stringOrderProblems(o));
        bad.addAll(otherRuleProblems(b));
        bad.addAll(thresholdFactProblems(b, trap));
        bad.addAll(roundingFactProblems(b));
        bad.addAll(casePlanProblems(o, b, minutes));
        return bad.stream().distinct().toList();
    }

    /** 명령 목록: Main 을 만들 수 있는 모양, javaImport = 패키지.클래스, api 는 모두 그 클래스의 메서드, 명령마다 api 메서드와 타입이 맞음, 추가 메서드마다 명령 */
    static List<String> commandProblems(CommandListDto raw, List<String> api) {
        List<String> bad = new ArrayList<>();
        if (raw == null) return List.of("명령 목록(commandList)이 있어야 합니다");
        CommandListDto list = normalized(raw);
        try {
            new OutputMainService().javaMain(list);
        } catch (IllegalArgumentException e) {
            bad.add("명령 목록을 Main 으로 만들 수 없습니다: " + e.getMessage());
            return bad;
        }
        if (list.javaImport() == null || !list.javaImport().matches("[a-z][a-z0-9]*\\.[A-Z][A-Za-z0-9]*") || !list.javaImport().endsWith("." + list.className())) {
            bad.add("commandList.javaImport 는 \"패키지.클래스\"(예: order.OrderCheckout)이고 클래스 이름이 className(" + list.className() + ")과 같아야 합니다");
        }
        Map<String, Signature> methods = new LinkedHashMap<>();
        for (String a : nz(api)) {
            Signature s = signature(a);
            if (s == null) {
                bad.add("api 항목 모양이 \"기존: Class.method(Type name, …): ReturnType\" 이 아닙니다: " + a);
                continue;
            }
            if (!s.cls().equals(list.className())) {
                bad.add("api 의 메서드는 모두 명령이 부르는 클래스 " + list.className() + " 의 것이어야 합니다(Main 은 객체 하나만 만든다): " + a);
            }
            methods.put(s.method(), s);
        }
        Set<String> commanded = new HashSet<>();
        for (Command c : list.commands()) {
            commanded.add(c.method());
            if (c.kind() == Kind.QUERY && ordered(c)) bad.addAll(orderProblems(c));
            Signature s = methods.get(c.method());
            if (s == null) {
                bad.add("명령 " + c.name() + " 이 부르는 메서드 " + c.method() + " 가 api 에 없습니다");
                continue;
            }
            if (s.paramTypes().size() != c.args().size()) {
                bad.add("명령 " + c.name() + " 의 인자 수(" + c.args().size() + ")가 api " + s.method() + " 의 매개변수 수(" + s.paramTypes().size() + ")와 다릅니다");
                continue;
            }
            for (int i = 0; i < c.args().size(); i++) {
                if (!argFits(c.args().get(i), s.paramTypes().get(i))) {
                    bad.add("명령 " + c.name() + " 의 " + (i + 1) + "번째 인자 " + c.args().get(i) + " 와 api " + s.method() + " 의 매개변수 타입 " + s.paramTypes().get(i)
                            + " 이 맞지 않습니다(INT=long, STRING=String, DATE=LocalDate, DATETIME=LocalDateTime, BOOL=boolean)");
                }
            }
            if (c.kind() == Kind.QUERY && !outputFits(c.output(), s.returnType())) {
                bad.add("조회 명령 " + c.name() + " 의 출력 변환 " + c.output() + " 와 api " + s.method() + " 의 반환형 \"" + s.returnType()
                        + "\" 이 맞지 않습니다(INT=long·int, BOOL=boolean, STRING=String, LIST=List<…>, NONE=무엇이든)");
            }
        }
        methods.values().stream().filter(Signature::added).filter(s -> !commanded.contains(s.method()))
                .forEach(s -> bad.add("추가 메서드 " + s.method() + " 를 부르는 명령이 명령 목록에 없습니다(응시자가 만든 기능을 사례가 확인할 수 없음)"));
        return bad;
    }

    /**
     * M1(정답 규칙을 그럴듯한 다른 규칙과 가를 수 있다): 숨은 결함마다 다른 규칙(wrongAnswer: 반올림 대 버림, 합계 올림 대 항목별 올림 …)을 적고,
     * 그 규칙과 정답의 출력이 갈리는 숨은 사례(separatedBy, required_·optional_)를 가리켜야 한다. 공개 예시는 응시자가 보니 가르는 사례가 될 수 없다
     */
    static List<String> otherRuleProblems(BlueprintDto b) {
        List<String> bad = new ArrayList<>();
        Set<String> hidden = new HashSet<>();
        for (var c : nz(b.cases())) if (c.name() != null && !c.name().startsWith(OutputCaseDto.SAMPLE)) hidden.add(c.name().strip());
        for (var f : nz(b.flaws())) {
            if (f.wrongAnswer() == null || f.wrongAnswer().isBlank()) {
                bad.add("결함 '" + f.what() + "' 에 그럴듯한 다른 규칙(wrongAnswer)이 없습니다. 정답 규칙과 다른 규칙(반올림 대 버림, 합계 올림 대 항목별 올림, 상한 먼저 대 나중, 이상 대 초과 등)을 적으세요");
            } else if (f.separatedBy() == null || !hidden.contains(f.separatedBy().strip())) {
                bad.add("결함 '" + f.what() + "' 의 다른 규칙(" + f.wrongAnswer() + ")과 정답의 출력이 갈리는 숨은 사례가 필요합니다: separatedBy 는 required_ 나 optional_ 사례의 name 이어야 합니다");
            }
        }
        return bad;
    }

    private static final Pattern THRESHOLD_FLAW = Pattern.compile("정각|이상 대 초과|초과 대 이상|이하 대 미만|미만 대 이하|이상과 초과|초과와 이상");
    /** 12차 검토: 결함 문장이 "정각"이라는 말을 안 쓰는 임계값(72시간 이상, 17시 20분부터)도 잡는다. 반올림 결함의 "십원 미만 버림"은 따로 뺀다 */
    /**
     * 13차 검토 welfare: "배송료까지 더한", "0 이상으로 제한" 같은 문장 속 용법을 임계값으로 보지 않는다. 0이 아닌 숫자가 붙은 이상·초과·이하·미만(뒤에 "으로"가 안 옴)이나 정각·정확히만 본다
     */
    private static final Pattern THRESHOLD_WORDS = Pattern.compile("(?<![\\d,.])[1-9][\\d,.]*\\s*[가-힣]{0,3}\\s*(이상|초과|이하|미만)(?!으로)|정각|정확히");
    private static final Pattern THRESHOLD_TAG = Pattern.compile("\\[R[12][\\s\\]]");
    private static final Pattern ANY_TAG = Pattern.compile("\\[R\\d+[\\s\\]]");
    private static final Pattern JUST_BEFORE = Pattern.compile("직전|바로 앞|바로 전|전까지|미만");
    private static final Pattern HOUR_ONLY = Pattern.compile("(\\d{1,2})시(?!간)(?:\\s*(\\d{1,2})분)?");

    /** 사실 속 숫자 하나: clock 이면 하루 중 분(17:20 → 1040), 아니면 그대로 읽은 수 */
    private record Num(boolean clock, double value) {}

    /**
     * 문장 속 숫자들. 시각(17:20, 17시 20분, 17시)은 분으로, 그 밖의 수(콤마 허용)는 그대로 읽는다. "72시간" 의 시는 시각이 아니다.
     * 직전·바로 앞·미만이 든 문장의 값은 그 값보다 조금 작은 쪽으로 본다("17시 직전" 은 17시 바로 앞)
     */
    private static List<Num> numbers(String text) {
        String s = nzs(text);
        double eps = JUST_BEFORE.matcher(s).find() ? 0.001 : 0;
        List<Num> out = new ArrayList<>();
        Matcher c = CLOCK.matcher(s);
        while (c.find()) out.add(new Num(true, Integer.parseInt(c.group(1)) * 60 + Integer.parseInt(c.group(2)) - eps));
        s = CLOCK.matcher(s).replaceAll(" ");
        Matcher h = HOUR_ONLY.matcher(s);
        while (h.find()) out.add(new Num(true, Integer.parseInt(h.group(1)) * 60 + (h.group(2) == null ? 0 : Integer.parseInt(h.group(2))) - eps));
        s = HOUR_ONLY.matcher(s).replaceAll(" ");
        Matcher n = AMOUNT.matcher(s);
        while (n.find()) out.add(new Num(false, Double.parseDouble(n.group(1).replace(",", "")) - eps));
        return out;
    }

    /** 숫자를 # 로 바꾼 문장(두 사실의 결과 말이 같은지 보려고) */
    private static String masked(String text) {
        String s = CLOCK.matcher(nzs(text)).replaceAll("#");
        s = HOUR_ONLY.matcher(s).replaceAll("#");
        return AMOUNT.matcher(s).replaceAll("#").replaceAll("\\s+", " ").strip();
    }

    /**
     * M2: 임계값(정각, 이상 대 초과) 결함은 근거 사실 중에 경계 양쪽 값의 결과가 서로 다른 두 사실이 있어야 한다. 한쪽만 있으면 `>=` 와 `>` 를 근거 문서가 못 가른다.
     * 낱말(정각, 직전)을 찾지 않고 숫자로 본다: 결함 문장에서 경계 값(17시 → 17:00)을 읽고, 사실 하나는 경계 값 이상이고 다른 하나는 그보다 작으며(직전·미만 문장은 작은 쪽)
     * 두 사실의 결과 말(숫자를 뺀 문장)이 다르면 통과. 경계 값을 못 읽으면 숫자가 다르고 결과 말이 다른 두 사실이면 통과.
     * 그래서 "17시 정각부터 다음 날이다" 같은 규칙 문장(M5 위반) 말고 "17:00 접수 건은 다음 날 처리되었다 / 16:59 접수 건은 당일 처리되었다" 같은 다른 건의 기록으로 통과한다
     */
    static List<String> thresholdFactProblems(BlueprintDto b) {
        return thresholdFactProblems(b, "");
    }

    /** trap: 생성 요청의 함정 태그("[R1 경계 포함 여부] ..." 꼴). R1, R2 면 임계값 결함이다 */
    static List<String> thresholdFactProblems(BlueprintDto b, String trap) {
        String tagged = nzs(trap).stripLeading();
        boolean threshold = ANY_TAG.matcher(tagged).find() ? THRESHOLD_TAG.matcher(tagged).find() : nz(b.flaws()).stream().anyMatch(f -> {
            String text = nzs(f.what()) + " " + nzs(f.wrongAnswer());
            return THRESHOLD_FLAW.matcher(text).find() || (!ROUNDING_FLAW.matcher(text).find() && THRESHOLD_WORDS.matcher(text).find());
        });
        if (!threshold) return List.of();
        List<String> texts = new ArrayList<>(nz(b.facts()).stream().map(f -> nzs(f.text())).distinct().toList());
        nz(b.cases()).stream().map(c -> nzs(c.basis())).filter(t -> !t.isBlank() && !texts.contains(t)).forEach(texts::add);
        List<Num> cuts = new ArrayList<>();
        nz(b.flaws()).forEach(f -> cuts.addAll(numbers(nzs(f.what()) + " " + nzs(f.wrongAnswer())).stream().map(n -> new Num(n.clock(), Math.rint(n.value()))).toList()));
        if (straddles(texts, cuts)) return List.of();
        return List.of("임계값(정각) 결함의 근거 사실이 부족합니다: facts 에 경계 값 이상인 값의 결과와 경계 값보다 작은 값(바로 앞 값)의 결과를 각각 한 건의 기록으로 넣으세요(예: \"17:00 접수 건은 다음 날 처리되었다\"와 \"16:59 접수 건은 당일 처리되었다\"). "
                + "한쪽만 있거나 두 값이 경계의 같은 쪽이거나 두 기록의 결과가 같으면 이상과 초과를 근거로 가를 수 없습니다. 이 검사는 낱말이 아니라 숫자를 봅니다: 사실 하나의 값은 결함 문장의 경계 값 이상, 다른 사실의 값은 그보다 작고 두 사실의 결과 말은 달라야 합니다. "
                + "정각 값의 결과를 \"17시 정각부터는 다음 날이다\" 같은 규칙으로 쓰지 말고 다른 건의 기록으로 쓰세요(규칙 문장은 답을 알려 줍니다, M5)");
    }

    /** 결과 말이 다른 두 사실이 있고, 한 사실의 값이 경계 값(cuts) 이상, 다른 사실의 값이 그보다 작은가. cuts 가 비면 숫자가 다른 두 사실이면 된다 */
    private static boolean straddles(List<String> texts, List<Num> cuts) {
        for (int i = 0; i < texts.size(); i++) {
            for (int j = 0; j < texts.size(); j++) {
                if (i == j || masked(texts.get(i)).equals(masked(texts.get(j)))) continue;
                for (Num hi : numbers(texts.get(i))) {
                    for (Num lo : numbers(texts.get(j))) {
                        if (hi.clock() != lo.clock() || hi.value() <= lo.value()) continue;
                        boolean cut = cuts.isEmpty() || cuts.stream().anyMatch(c -> c.clock() == hi.clock() && hi.value() >= c.value() && lo.value() < c.value());
                        if (cut) return true;
                    }
                }
            }
        }
        return false;
    }

    private static final Pattern CLOCK = Pattern.compile("(?<!\\d)(\\d{1,2}):(\\d{2})(?!\\d)");
    private static final Pattern HOUR_MIN = Pattern.compile("(\\d{1,2})시(?:\\s*(\\d{1,2})분)?");

    /** 글 속 시각을 "17:20" 꼴로(콜론 꼴과 "17시 20분", "17시"(= 17:00) 꼴) */
    static Set<String> clockTimes(String text) {
        Set<String> out = new HashSet<>();
        Matcher c = CLOCK.matcher(nzs(text));
        while (c.find()) out.add(Integer.parseInt(c.group(1)) + ":" + c.group(2));
        Matcher h = HOUR_MIN.matcher(nzs(text));
        while (h.find()) out.add(Integer.parseInt(h.group(1)) + ":" + String.format("%02d", h.group(2) == null ? 0 : Integer.parseInt(h.group(2))));
        return out;
    }

    /**
     * M2(12차 검토 repair 1차): 임계값(시각) 결함을 겨누는 숨은 사례의 입력에 임계 시각과 바로 앞뒤 분이 쓰였으면, 그 값이 그 사례의 근거 문장에도 모두 있어야 한다.
     * 없으면 근거 문장이 입력의 경계 값 한쪽을 못 다뤄 근거 점검이 사례 직후에 걸리고 설계도부터 다시 하게 된다. 사례 이름 → 이유(그 사례만 다시 쓰게)
     */
    static Map<String, String> basisBoundaryProblems(List<OutputCaseDto> cases, Set<String> thresholdTimes) {
        Map<String, String> bad = new LinkedHashMap<>();
        if (thresholdTimes.isEmpty()) return bad;
        for (var c : nz(cases)) {
            if (c.sample() || !c.targetsFlaw() || c.input() == null) continue;
            Set<String> inBasis = clockTimes(c.basis());
            List<String> missing = new ArrayList<>();
            Matcher m = CLOCK.matcher(c.input());
            while (m.find()) {
                String key = Integer.parseInt(m.group(1)) + ":" + m.group(2);
                if (thresholdTimes.contains(key) && !inBasis.contains(key) && !missing.contains(key)) missing.add(key);
            }
            if (!missing.isEmpty()) {
                bad.put(c.name(), "입력에 쓴 경계 시각 " + missing + " 이 이 사례의 근거 문장에 없습니다(근거: " + clip(nzs(c.basis())) + "). 근거 문장이 말한 경계 값만 입력에 쓰세요. 근거 문장에 있는 임계 시각(정각)과 바로 앞 시각을 그대로 쓰고, 근거에 없는 경계 시각은 넣지 마세요");
            }
        }
        return bad;
    }

    /**
     * M3(13차 검토 souvenir): 자료가 임계 시각의 바로 앞 분(17:00 의 16:59)을 말하는데 필수 사례가 그 값을 쓰지 않으면, 앞 값부터 새 규칙으로 바꾼 오답을 required 가 못 가른다.
     * 필수 사례 입력 어디에도 그 시각이 없으면 결함을 겨누는 필수 사례 하나(없으면 첫 필수 사례)에 다시 쓰게 한다. 사례 이름 → 이유
     */
    static Map<String, String> priorValueProblems(List<OutputCaseDto> cases, Set<String> thresholdTimes, String text) {
        Map<String, String> bad = new LinkedHashMap<>();
        Set<String> inText = clockTimes(text);
        List<OutputCaseDto> required = nz(cases).stream().filter(c -> c.name() != null && c.name().startsWith("required_") && c.input() != null).toList();
        if (required.isEmpty()) return bad;
        for (String t : thresholdTimes) {
            Matcher m = Pattern.compile("^(\\d{1,2}):(\\d{2})$").matcher(t);
            if (!m.find()) continue;
            int minutes = Integer.parseInt(m.group(1)) * 60 + Integer.parseInt(m.group(2)) - 1;
            if (minutes < 0) continue;
            String prior = minutes / 60 + ":" + String.format("%02d", minutes % 60);
            if (!inText.contains(prior)) continue;
            boolean used = required.stream().anyMatch(c -> clockTimes(c.input()).contains(prior));
            if (used) continue;
            OutputCaseDto target = required.stream().filter(OutputCaseDto::targetsFlaw).findFirst().orElse(required.getFirst());
            bad.putIfAbsent(target.name(), "자료가 임계 시각 " + t + " 의 바로 앞 값 " + prior + " 의 결과를 말하는데 필수 사례 입력에 " + prior + " 가 없습니다. 이 사례 입력에 " + prior
                    + " 를 쓰세요(" + t + " 정각 사례와 함께 있어야 앞 값부터 바뀐 오답을 가릅니다). 근거 문장도 그 값을 말해야 합니다");
        }
        return bad;
    }

    private static final Pattern ROUNDING_FLAW =Pattern.compile("반올림|버림|올림");
    private static final Pattern AMOUNT = Pattern.compile("(?<![\\d,.])(\\d{1,3}(?:,\\d{3})+|\\d+)(?![\\d,]|\\.\\d)");

    /**
     * M2(11차 검토 night 1차): 반올림, 버림 결함의 근거 문장(evidence 와 가르는 사례의 근거)의 숫자가 딱 떨어지면 두 규칙이 같은 값이 된다.
     * 금액(1,000 이상 수)과 비율(2 이상 1000 이하 수, 퍼밀 기준)의 곱 / 1000 에서 십원 미만 버림과 원 단위 반올림이 다른 값이 되는 쌍이 하나도 없으면 막는다
     */
    static List<String> roundingFactProblems(BlueprintDto b) {
        List<String> bad = new ArrayList<>();
        for (var f : nz(b.flaws())) {
            if (!ROUNDING_FLAW.matcher(nzs(f.what()) + " " + nzs(f.wrongAnswer())).find()) continue;
            String text = nzs(f.evidence()) + " " + nz(b.cases()).stream().filter(c -> c.name() != null && c.name().strip().equals(nzs(f.separatedBy()).strip())).map(c -> nzs(c.basis())).findFirst().orElse("");
            if (!remainderExists(text)) {
                bad.add("반올림, 버림 결함 '" + f.what() + "' 의 근거 숫자가 딱 떨어져 두 규칙이 같은 값이 됩니다. 근거 문장의 금액과 비율을 곱해 나눈 값에 나머지가 생기게(예: 20,001 x 803/1000 = 16,060.8) 숫자를 바꾸세요");
            }
        }
        return bad;
    }

    /** 글에 (금액, 비율) 쌍이 하나도 없으면 확인할 수 없어 true. 있으면 십원 버림과 원 단위 반올림이 다른 쌍이 있는가 */
    static boolean remainderExists(String text) {
        List<Long> amounts = new ArrayList<>(), rates = new ArrayList<>();
        Matcher m = AMOUNT.matcher(text == null ? "" : text);
        while (m.find()) {
            String digits = m.group(1).replace(",", "");
            if (digits.length() > 12) continue;
            long v = Long.parseLong(digits);
            if (v >= 1000) amounts.add(v);
            else if (v >= 2) rates.add(v);
        }
        if (amounts.isEmpty() || rates.isEmpty()) return true;
        for (long a : amounts) {
            for (long r : rates) {
                long exact = a * r;
                long roundedWon = (exact + 500) / 1000, flooredTen = exact / 1000 / 10 * 10;
                if (roundedWon != flooredTen) return true;
            }
        }
        return false;
    }

    private static String nzs(String s) {
        return s == null ? "" : s;
    }

    /**
     * 순서 문장과 순서 확인 대상인 명령: 목록(LIST)이거나, 여러 항목을 이은 문자열(STRING)이라 설계도가 순서를 적은 것.
     * LIST 는 순서가 필수이고, STRING 은 order 가 있을 때만 대상이다(없으면 stringOrderProblems 가 사례 계획에서 걸러 낸다)
     */
    static boolean ordered(Command c) {
        return c.kind() == Kind.QUERY && (c.output() == Output.LIST || (c.output() == Output.STRING && c.order() != null));
    }

    /**
     * 여러 항목을 ";" 로 이은 문자열을 출력하는데 order 가 없는 STRING 명령(사례 계획의 기대 출력에 ";" 로 이은 줄이 있을 때). 순서를 안 적으면 응시자가 순서를 알 수 없다(M1)
     */
    static List<String> stringOrderProblems(DevOutputBlueprintDto o) {
        CommandListDto list = normalized(o.commandList());
        if (list == null) return List.of();
        boolean joined = nz(o.plans()).stream().anyMatch(p -> p.expected() != null && p.expected().contains(";"));
        if (!joined) return List.of();
        List<String> strings = nz(list.commands()).stream().filter(c -> c.kind() == Kind.QUERY && c.output() == Output.STRING && c.order() == null).map(Command::name).toList();
        if (strings.isEmpty()) return List.of();
        return List.of("사례 계획의 기대 출력에 \";\" 로 이은 여러 항목이 있는데 STRING 명령 " + strings + " 에 order 가 없습니다. 여러 항목을 한 줄로 잇는 출력은 order(by, VALUE_* 이면 tie)를 적어야 합니다. 순서는 코드가 요구사항에 한 문장으로 적습니다");
    }

    /** 목록을 출력하는 명령은 순서 칸(order)이 있어야 하고, 값 순이면 같을 때의 기준(tie)도 있어야 한다. 요구사항 문장과 정답 출력 확인을 코드가 하므로 AI 가 글로 적지 않는다 */
    static List<String> orderProblems(Command c) {
        Order o = c.order();
        if (o == null || o.by() == null) {
            return List.of("목록을 출력하는 명령 " + c.name() + " 에 order(by: INPUT, NAME, VALUE_DESC, VALUE_ASC)가 있어야 합니다. 목록 순서는 코드가 요구사항에 한 문장으로 적습니다");
        }
        boolean value = o.by() == OrderBy.VALUE_DESC || o.by() == OrderBy.VALUE_ASC;
        if (value && blank(o.tie())) {
            return List.of("명령 " + c.name() + " 의 order 가 값 순서(" + o.by() + ")이면 값이 같을 때의 기준(tie, 예: \"이름순\")도 적어야 합니다");
        }
        return List.of();
    }

    /** 요구사항 끝에 코드가 넣는 목록 순서 문장 */
    static String orderSentence(Command c) {
        Order o = c.order();
        String how = switch (o.by()) {
            case INPUT -> "입력된 순서대로";
            case NAME -> "이름순(문자 순서 오름차순)으로";
            case VALUE_DESC -> "값이 큰 순서로, 값이 같으면 " + o.tie().strip() + " 으로";
            case VALUE_ASC -> "값이 작은 순서로, 값이 같으면 " + o.tie().strip() + " 으로";
        };
        return "`" + c.name() + "` 결과 목록은 " + how + " 출력합니다.";
    }

    /**
     * 정답 실행 출력이 명령 목록의 order 를 지키는지: 사례마다 입력의 조회 명령을 차례로 출력 줄과 맞춰, 이름순은 항목 문자열이 오름차순인지,
     * 값 순은 항목마다 처음 나오는 수가 내림·오름차순인지 본다(수가 없는 항목이 있으면 확인하지 않는다). 입력순은 확인할 수 없다
     */
    static List<String> orderRunProblems(CommandListDto list, List<OutputCaseDto> cases, Map<String, String> outputs) {
        List<String> bad = new ArrayList<>();
        Map<String, Command> byName = new LinkedHashMap<>();
        list.commands().forEach(c -> byName.put(c.name(), c));
        for (var oc : cases) {
            String out = outputs.get(oc.name());
            if (out == null || oc.input() == null) continue;
            List<Command> queries = new ArrayList<>();
            for (String raw : oc.input().replace("\r\n", "\n").split("\n")) {
                String s = raw.strip();
                if (s.isEmpty() || s.startsWith("#")) continue;
                List<String> t = tokens(s);
                Command c = t == null || t.isEmpty() ? null : byName.get(t.getFirst());
                if (c != null && c.kind() == Kind.QUERY) queries.add(c);
            }
            List<String> lines = out.replace("\r\n", "\n").lines().map(String::strip).filter(l -> !l.isEmpty()).toList();
            if (lines.size() != queries.size()) continue;
            for (int i = 0; i < lines.size(); i++) {
                Command c = queries.get(i);
                if (!ordered(c) || c.order() == null || c.order().by() == null || c.order().by() == OrderBy.INPUT) continue;
                String problem = orderBroken(c, lines.get(i));
                if (problem != null) bad.add("사례 " + oc.name() + " 의 " + c.name() + " 출력 `" + clip(lines.get(i)) + "` " + problem);
            }
        }
        return bad;
    }

    private static final Pattern FIRST_NUMBER = Pattern.compile("-?\\d[\\d]*(?:\\.\\d+)?");

    private static String orderBroken(Command c, String line) {
        if (line.equals("-") || line.equals("ERROR")) return null;
        List<String> items = java.util.Arrays.stream(line.split("[,;]")).map(String::strip).filter(x -> !x.isEmpty()).toList();
        if (items.size() < 2) return null;
        OrderBy by = c.order().by();
        if (by == OrderBy.NAME) {
            for (int i = 1; i < items.size(); i++) {
                if (items.get(i - 1).compareTo(items.get(i)) > 0) return "이(가) 이름순(오름차순)이 아닙니다: " + items.get(i - 1) + " 다음에 " + items.get(i);
            }
            return null;
        }
        List<Double> values = new ArrayList<>();
        for (String it : items) {
            Matcher m = FIRST_NUMBER.matcher(it);
            if (!m.find()) return null;
            values.add(Double.parseDouble(m.group()));
        }
        for (int i = 1; i < values.size(); i++) {
            boolean wrong = by == OrderBy.VALUE_DESC ? values.get(i - 1) < values.get(i) : values.get(i - 1) > values.get(i);
            if (wrong) return "이(가) 값 순서(" + by + ")가 아닙니다: " + items.get(i - 1) + " 다음에 " + items.get(i);
        }
        return null;
    }

    private static List<String> casePlanProblems(DevOutputBlueprintDto o, BlueprintDto b, int minutes) {
        List<String> bad = new ArrayList<>();
        List<DevOutputBlueprintDto.CasePlan> plans = o.plans();
        int[] want = counts(minutes);
        long samples = plans.stream().filter(c -> c.name() != null && c.name().startsWith(OutputCaseDto.SAMPLE)).count();
        long required = plans.stream().filter(c -> c.name() != null && c.name().startsWith(OutputCaseDto.REQUIRED)).count();
        long optional = plans.stream().filter(c -> c.name() != null && c.name().startsWith(OutputCaseDto.OPTIONAL)).count();
        if (samples != want[0] || required != want[1] || optional != want[2]) {
            bad.add(minutes + "분 과제의 사례는 sample " + want[0] + "개, required " + want[1] + "개, optional " + want[2] + "개여야 합니다(지금 "
                    + samples + ", " + required + ", " + optional + ")");
        }
        Set<String> names = new HashSet<>();
        for (var c : plans) {
            String n = c.name() == null ? "" : c.name();
            if (!SAMPLE_NAME.matcher(n).matches() && !HIDDEN_NAME.matcher(n).matches()) {
                bad.add("사례 이름 " + n + " 은 sample_, required_, optional_ 로 시작해야 합니다(번호는 코드가 붙인다)");
            }
            if (!names.add(n)) bad.add("사례 이름이 겹칩니다: " + n);
            if (blank(c.situation()) || blank(c.expected())) bad.add("사례 " + n + " 에 situation 과 expected 가 있어야 합니다");
            if (n.startsWith(OutputCaseDto.SAMPLE) && c.targetsFlaw()) bad.add("공개 예시 " + n + " 가 결함을 겨눕니다. sample 은 결함이 결과를 바꾸지 않는 입력만 씁니다");
            if (!n.startsWith(OutputCaseDto.SAMPLE) && !blank(c.basis())) {
                String key = GenTextService.norm(c.basis());
                boolean fromDescription = nz(b.facts()).stream().anyMatch(f -> BlueprintService.DESCRIPTION.equals(f.place()) && !blank(f.text()) && GenTextService.norm(f.text()).equals(key));
                if (fromDescription) bad.add("숨은 사례 " + n + " 의 근거(basis)가 설명에 보이는 문장입니다. 숨은 사례의 근거는 업무 자료(artifacts) 안의 기록 문장만 쓰세요");
            }
        }
        if (plans.stream().noneMatch(c -> c.name() != null && c.name().startsWith(OutputCaseDto.REQUIRED) && c.targetsFlaw())) {
            bad.add("결함을 겨누는 required 사례(targetsFlaw=true)가 1개 이상 있어야 합니다");
        }
        Map<String, DevOutputBlueprintDto.CasePlan> byName = new LinkedHashMap<>();
        plans.forEach(c -> byName.put(c.name(), c));
        for (var f : nz(b.flaws())) {
            var caught = f.caughtBy() == null ? null : byName.get(f.caughtBy().strip());
            if (caught == null || !caught.name().startsWith(OutputCaseDto.REQUIRED) || !caught.targetsFlaw()) {
                bad.add("결함 '" + f.what() + "' 의 caughtBy 는 결함을 겨누는(targetsFlaw=true) required 사례 이름이어야 합니다");
            }
            if (!blank(f.wrongAnswer())) {
                var sep = f.separatedBy() == null ? null : byName.get(f.separatedBy().strip());
                if (sep == null || sep.name().startsWith(OutputCaseDto.SAMPLE) || sep.name().equals(f.caughtBy() == null ? "" : f.caughtBy().strip())) {
                    bad.add("결함 '" + f.what() + "' 의 오답(" + f.wrongAnswer() + ")을 가르는 separatedBy 는 caughtBy 와 다른 숨은 사례(required·optional) 이름이어야 합니다");
                }
            }
        }
        CommandListDto list = o.commandList();
        if (list != null && list.commands() != null) {
            Map<String, Signature> methods = new LinkedHashMap<>();
            nz(b.api()).stream().map(OutputCaseService::signature).filter(java.util.Objects::nonNull).forEach(s -> methods.put(s.method(), s));
            for (Command c : list.commands()) {
                Signature s = c == null ? null : methods.get(c.method());
                if (s == null || !s.added()) continue;
                Pattern word = Pattern.compile("(?<![A-Z0-9_])" + Pattern.quote(c.name()) + "(?![A-Z0-9_])");
                if (plans.stream().noneMatch(p -> p.name() != null && p.name().startsWith(OutputCaseDto.SAMPLE) && p.situation() != null && word.matcher(p.situation()).find())) {
                    bad.add("추가 기능 명령 " + c.name() + " 을 쓰는 sample 사례가 없습니다. 공개 예시가 새 기능의 입력과 출력을 보여 줘야 합니다(situation 에 명령 이름을 그대로)");
                }
                if (plans.stream().noneMatch(p -> p.name() != null && p.name().startsWith(OutputCaseDto.REQUIRED) && p.situation() != null && word.matcher(p.situation()).find())) {
                    bad.add("추가 기능 명령 " + c.name() + " 을 쓰는 required 사례가 없습니다(새 기능을 채점하지 못함)");
                }
                for (var p : plans) {
                    if (p.targetsFlaw() && p.situation() != null && word.matcher(p.situation()).find()) {
                        bad.add("결함을 겨누는 사례 " + p.name() + " 가 추가 기능 명령 " + c.name() + " 을 씁니다. 시작 코드의 추가 기능은 항상 ERROR 라 결함과 상관없이 달라지니, 결함 사례는 기존 기능 명령만 씁니다");
                    }
                }
            }
        }
        return bad;
    }

    /** 입력 파일 한 개가 생성 Main 의 규칙(2절)으로 읽히는지: 명령 이름, 인자 수, 인자 모양, 따옴표, 조회 명령 1개 이상, 줄 수 */
    static List<String> inputProblems(CommandListDto list, String input) {
        List<String> bad = new ArrayList<>();
        if (input == null || input.isBlank()) return List.of("입력이 비었습니다");
        Map<String, Command> byName = new LinkedHashMap<>();
        list.commands().forEach(c -> byName.put(c.name(), c));
        int lines = 0;
        boolean query = false;
        for (String raw : input.replace("\r\n", "\n").split("\n")) {
            String s = raw.strip();
            if (s.isEmpty() || s.startsWith("#")) continue;
            lines++;
            List<String> t = tokens(s);
            if (t == null) {
                bad.add("따옴표가 닫히지 않았습니다: " + s);
                continue;
            }
            Command c = byName.get(t.getFirst());
            if (c == null) {
                bad.add("명령 목록에 없는 명령입니다: " + s);
                continue;
            }
            if (c.kind() == Kind.QUERY) query = true;
            if (t.size() - 1 != c.args().size()) {
                bad.add(c.name() + " 는 값 " + c.args().size() + "개를 받습니다: " + s);
                continue;
            }
            for (int i = 0; i < c.args().size(); i++) {
                if (!valueOk(c.args().get(i), t.get(i + 1))) bad.add(c.name() + " 의 " + (i + 1) + "번째 값 '" + t.get(i + 1) + "' 이 " + c.args().get(i) + " 모양이 아닙니다: " + s);
            }
        }
        if (lines > MAX_INPUT_LINES) bad.add("명령이 " + lines + "줄입니다. 사례 하나는 " + MAX_INPUT_LINES + "줄 이하로 씁니다");
        if (!query) bad.add("조회 명령이 없어 출력이 없습니다");
        return bad;
    }

    /** 생성 Main 과 같은 규칙으로 나눈다(공백·탭, 큰따옴표 문자열). 따옴표가 안 닫히면 null */
    static List<String> tokens(String s) {
        List<String> r = new ArrayList<>();
        int i = 0, n = s.length();
        while (i < n) {
            char ch = s.charAt(i);
            if (ch == ' ' || ch == '\t') {
                i++;
            } else if (ch == '"') {
                int end = s.indexOf('"', i + 1);
                if (end < 0) return null;
                r.add(s.substring(i + 1, end));
                i = end + 1;
            } else {
                int j = i;
                while (j < n && s.charAt(j) != ' ' && s.charAt(j) != '\t') j++;
                r.add(s.substring(i, j));
                i = j;
            }
        }
        return r;
    }

    private static boolean valueOk(ArgType type, String v) {
        return switch (type) {
            case INT -> INT.matcher(v).matches();
            case STRING -> true;
            case BOOL -> v.equals("true") || v.equals("false");
            case DATE -> DATE.matcher(v).matches() && date(v);
            case DATETIME -> {
                Matcher m = DATETIME.matcher(v);
                yield m.matches() && date(m.group(1)) && Integer.parseInt(m.group(2)) < 24 && Integer.parseInt(m.group(3)) < 60;
            }
        };
    }

    private static boolean date(String v) {
        try {
            LocalDate.parse(v);
            return true;
        } catch (DateTimeException e) {
            return false;
        }
    }

    /** 실행 결과 하나: 사례 이름 → 표준 출력(정상 종료한 사례만), 컴파일 여부, 끝나지 못한 사례 이름 → 이유 */
    record Outputs(boolean compiled, String compileProblem, Map<String, String> outputs, Map<String, String> failed) {}

    /**
     * 클래스 파일(code) 위에 정답(solution)을 덮고 생성 Main 과 사례 입력을 붙여 한 번 돌린다. 기대 출력(.out)은 보내지 않는다.
     * 실행기는 입력마다 TestCase(이름, 정상 종료, 표준 출력)를 준다(OutputCases)
     */
    static Outputs run(CodeRunner runner, List<FileDraft> classes, List<FileDraft> overlay, String main, List<OutputCaseDto> cases) {
        Map<String, String> program = new LinkedHashMap<>();
        for (var f : classes) program.put(f.path(), f.content());
        for (var f : overlay) program.put(f.path(), f.content());
        program.put(JAVA_MAIN, main);
        return run(runner, program, cases);
    }

    /** 프로그램(클래스와 그 언어의 Main, 어느 언어든)에 사례 입력을 붙여 한 번 돌린다. 기대 출력(.out)은 보내지 않는다 */
    static Outputs run(CodeRunner runner, Map<String, String> program, List<OutputCaseDto> cases) {
        Map<String, String> sources = new LinkedHashMap<>(program);
        for (var c : cases) sources.put(CASES_DIR + c.name() + ".in", c.input());
        CodeRunner.RunResult r = runner.run(sources);
        if (!r.compiled()) return new Outputs(false, DevRunService.problem(r), Map.of(), Map.of());
        Map<String, String> out = new LinkedHashMap<>();
        Map<String, String> failed = new LinkedHashMap<>();
        Map<String, CodeRunner.TestCase> byName = new LinkedHashMap<>();
        r.tests().forEach(t -> byName.put(t.name(), t));
        for (var c : cases) {
            CodeRunner.TestCase t = byName.get(c.name());
            if (t != null && t.passed()) out.put(c.name(), normalize(t.message() == null ? "" : t.message()));
            else failed.put(c.name(), t == null ? "실행 결과가 없습니다" : t.exitCode() != null && t.exitCode() == 124 ? "시간 초과" : "실행 오류" + (t.stderr() == null || t.stderr().isBlank() ? "" : ": " + clip(t.stderr())));
        }
        return new Outputs(true, null, out, failed);
    }

    /**
     * 설계도가 계획한 기대 결과(" / " 로 이은 줄)를 출력 규칙의 모양으로 바꾼다: 목록은 쉼표로 잇고 대괄호가 없다.
     * 대괄호로 싼 줄은 대괄호를 벗기고 쉼표 뒤 공백을 지운다. 값 자체는 건드리지 않는다
     */
    static String plannedLines(String want) {
        return String.join("\n", java.util.Arrays.stream(want.split("\\s*/\\s*")).map(String::strip).map(line -> {
            if (line.length() >= 2 && line.startsWith("[") && line.endsWith("]")) return line.substring(1, line.length() - 1).strip().replaceAll(",\\s+", ",");
            return line;
        }).toList());
    }

    /**
     * M1(12차 검토 rental): 계획한 기대 출력과 정답 실행 결과가 이은 기호(";" 와 ",")만 다른 사례의 줄 바꾸기: 계획 줄 → 실제 줄.
     * 업무 자료 문장과 사례 근거가 계획의 기호를 인용하면 응시자에게 모순으로 보여서, 코드가 그 인용을 실제 기호로 맞춘다.
     * 줄 수가 다르거나 기호 말고도 다르면 바꾸지 않는다(계획이 틀린 것이라 경고로 남는다)
     */
    static Map<String, String> separatorFixes(Map<String, String> planned, List<OutputCaseDto> list) {
        Map<String, String> out = new LinkedHashMap<>();
        for (var c : nz(list)) {
            String want = planned.get(c.name());
            if (c.expected() == null || want == null || want.isBlank()) continue;
            List<String> w = normalize(plannedLines(want)).lines().toList(), a = normalize(c.expected()).lines().toList();
            if (w.size() != a.size()) continue;
            Map<String, String> found = new LinkedHashMap<>();
            boolean onlySeparators = true;
            for (int i = 0; i < w.size() && onlySeparators; i++) {
                if (w.get(i).equals(a.get(i))) continue;
                if (w.get(i).replace(';', ',').equals(a.get(i).replace(';', ','))) found.put(w.get(i), a.get(i));
                else onlySeparators = false;
            }
            if (onlySeparators) out.putAll(found);
        }
        return out;
    }

    private static final Pattern PLAN_HEADING = Pattern.compile("^#{1,6}\\s.*계획.*$");
    private static final Pattern ANY_HEADING = Pattern.compile("^#{1,6}\\s.*$");

    /**
     * answer.md 에서 사례 계획을 말하는 절(제목에 "계획"이 든 절)을 지운다(12차 검토 cleaning: 생성기 내부의 계획 불일치 설명이 채점자 글에 샜다).
     * 절은 그 제목부터 다음 제목 앞까지다
     */
    static String withoutPlanSections(String md) {
        if (md == null || !md.contains("계획")) return md;
        StringBuilder sb = new StringBuilder();
        boolean skipping = false;
        for (String line : md.split("\n", -1)) {
            if (PLAN_HEADING.matcher(line).matches()) skipping = true;
            else if (ANY_HEADING.matcher(line).matches()) skipping = false;
            if (!skipping) sb.append(line).append('\n');
        }
        return sb.toString().stripTrailing();
    }

    /** 가운데점(·)을 쉼표로(12차 검토: 설명과 자료에 남음). 앞뒤 공백은 정리한다 */
    static String withoutMiddleDot(String text) {
        return text == null ? null : text.replaceAll("\\s*·\\s*", ", ");
    }

    private static final Pattern FOREVER_ZERO = Pattern.compile("((?:지급액|금액|결제액|요금|청구액|합계)(?:이|가|은|는|도)\\s*)영원(?!히|한|하|토록)");

    /** 금액이 0인 것을 "영원"이라 쓴 말을 "0원"으로(13차 recycling: "지급액이 영원인 품목") */
    static String withoutForeverZero(String text) {
        return text == null ? null : FOREVER_ZERO.matcher(text).replaceAll("$10원");
    }

    /** text 속 계획 줄(키)을 실제 줄(값)로 바꾼다 */
    static String applyFixes(String text, Map<String, String> fixes) {
        if (text == null) return null;
        String t = text;
        for (var e : fixes.entrySet()) t = t.replace(e.getKey(), e.getValue());
        return t;
    }

    /** OutputCases 비교 규칙과 같게: 줄 끝 공백, 마지막 빈 줄, CRLF 는 무시. 저장하는 .out 은 끝에 줄바꿈 하나 */
    static String normalize(String s) {
        return String.join("\n", s.replace("\r\n", "\n").lines().map(String::stripTrailing).toList()).stripTrailing();
    }

    /** 실행 결과로 다시 써야 하는 사례와 이유: 끝나지 못함, 출력이 ERROR 뿐, sample 에 ERROR 줄. (정답이 그 명령에서 예외를 던졌거나 입력이 규칙을 어김) */
    static Map<String, String> runProblems(List<OutputCaseDto> cases, Outputs o) {
        Map<String, String> bad = new LinkedHashMap<>(o.failed());
        for (var c : cases) {
            String out = o.outputs().get(c.name());
            if (out == null) continue;
            List<String> lines = out.lines().toList();
            if (lines.isEmpty()) bad.put(c.name(), "출력이 없습니다(조회 명령이 없음)");
            else if (lines.stream().allMatch(ERROR::equals)) bad.put(c.name(), "정답 코드에서도 모든 줄이 ERROR 입니다(값이 규칙에 안 맞거나 준비 명령이 빠짐)");
            else if (c.sample() && lines.contains(ERROR)) bad.put(c.name(), "공개 예시인데 정답 코드에서 ERROR 줄이 나옵니다. 공개 예시는 정상 입력만 씁니다");
        }
        return bad;
    }

    /** 보이는 사례 파일: sample 의 .in·.out(읽기 전용) + 응시자 확인용 빈 my_1.in */
    static List<FileDraft> visibleFiles(List<OutputCaseDto> cases) {
        List<FileDraft> out = new ArrayList<>();
        for (var c : cases) {
            if (!c.sample()) continue;
            out.add(new FileDraft(CASES_DIR + c.name() + ".in", text(fileText(c.input()))));
            out.add(new FileDraft(CASES_DIR + c.name() + ".out", text(fileText(c.expected()))));
        }
        out.add(new FileDraft(MY_INPUT, ""));
        return out;
    }

    /** 숨은 사례 파일: required·optional 의 .in·.out (저장 때 HIDDEN) */
    static List<FileDraft> hiddenFiles(List<OutputCaseDto> cases) {
        List<FileDraft> out = new ArrayList<>();
        for (var c : cases) {
            if (c.sample()) continue;
            out.add(new FileDraft(CASES_DIR + c.name() + ".in", text(fileText(c.input()))));
            out.add(new FileDraft(CASES_DIR + c.name() + ".out", text(fileText(c.expected()))));
        }
        return out;
    }

    /** 사례 파일에 저장하는 글: 비교 규칙대로 다듬고 끝에 줄바꿈 하나. 비었으면 빈 글, null 이면 null */
    static String fileText(String s) {
        if (s == null) return null;
        String t = normalize(s);
        return t.isEmpty() ? "" : t + "\n";
    }

    /** 응시자에게 읽기 전용으로 보이는 파일: 생성 Main(세 언어)과 공개 예시 사례. 응시자 확인용 입력(my_)은 고칠 수 있다 */
    static boolean readOnly(String path) {
        return com.pair.infra.sandbox.OutputCases.isFixed(path);
    }

    /**
     * 요구사항 끝에 코드가 붙이는 입출력 형식 절과 공개 예시(모델이 쓰지 않는다). 명령마다 인자 이름은 api 시그니처에서 가져온다.
     * 숨은 사례의 내용은 넣지 않는다
     */
    static List<String> ioLines(CommandListDto list, List<String> api, List<OutputCaseDto> cases) {
        Map<String, String[]> params = new LinkedHashMap<>();
        for (String a : nz(api)) {
            Signature s = signature(a);
            if (s == null) continue;
            Matcher m = API.matcher(a);
            if (!m.matches()) continue;
            params.put(s.method(), splitTop(m.group(4)).stream().map(String::strip).filter(x -> !x.isEmpty())
                    .map(x -> x.contains(" ") ? x.substring(x.lastIndexOf(' ') + 1) : x).toArray(String[]::new));
        }
        List<String> out = new ArrayList<>();
        String ctor = String.join(", ", list.constructorArgs().stream().map(l -> l.type() == ArgType.STRING ? "\"" + l.value() + "\"" : l.value()).toList());
        out.add("입력 형식: 프로그램은 처음에 `" + list.className() + "(" + ctor + ")` 객체를 하나 만들고, 표준 입력의 각 줄을 명령 하나로 읽어 차례로 실행합니다. "
                + "명령 이름 뒤에 값을 공백으로 나눠 적고, 공백이 든 문자열은 큰따옴표로 감쌉니다. 빈 줄과 #으로 시작하는 줄은 건너뜁니다.");
        for (Command c : list.commands()) {
            String[] names = params.getOrDefault(c.method(), new String[0]);
            StringBuilder usage = new StringBuilder(c.name());
            for (int i = 0; i < c.args().size(); i++) usage.append(' ').append(i < names.length ? names[i] : "값" + (i + 1));
            String call = c.method() + "(" + String.join(", ", java.util.Arrays.asList(names)) + ")";
            String effect = c.kind() == Kind.ACTION ? "출력 없음"
                    : c.output() == Output.NONE ? "부른 뒤 `-` 한 줄" : "결과를 " + outputWord(c.output()) + " 한 줄로 출력";
            out.add("- `" + usage + "`: `" + call + "` 을 부릅니다. " + effect + (argWords(c).isEmpty() ? "" : " (값: " + argWords(c) + ")"));
        }
        Map<String, Character> joinSeparators = joinSeparators(list, cases);
        StringBuilder joinedWords = new StringBuilder();
        joinSeparators.forEach((name, sep) -> joinedWords.append("`").append(name).append("` 는 항목을 이은 문자열 한 줄을 그대로 출력하며, 항목은 ")
                .append(sep == ';' ? "세미콜론(;)으로" : "쉼표(,)로").append(" 잇습니다. "));
        out.add("출력 형식: 조회 명령마다 한 줄을 출력합니다. 정수는 그대로, 참거짓은 true 또는 false, 여러 값은 쉼표로 잇고(A,B,C), 값이 없으면 - 입니다. "
                + joinedWords
                + "날짜는 YYYY-MM-DD, 날짜와 시각은 YYYY-MM-DDTHH:MM 입니다. 명령이 오류로 끝나거나 모르는 명령이면 그 줄에 ERROR 를 출력하고 다음 명령을 계속합니다.");
        list.commands().stream().filter(c -> ordered(c) && c.order() != null && c.order().by() != null && (c.output() != Output.STRING || joinSeparators.containsKey(c.name())))
                .forEach(c -> out.add(orderSentence(c)));
        int n = 0;
        for (var c : cases) {
            if (!c.sample()) continue;
            n++;
            out.add("공개 예시 " + n + " (cases/" + c.name() + ".in, cases/" + c.name() + ".out)");
            out.add("- 입력: " + joined(c.input()));
            out.add("- 출력: " + joined(c.expected()));
        }
        return out;
    }

    /**
     * M1(12차 검토 repair, event): 여러 항목을 이은 문자열(STRING + order)을 실제로 출력하는 명령과 그 기호.
     * 사례 입력의 명령 줄을 기대 출력의 줄과 차례로 맞춰(ACTION 은 출력 줄이 없다) 항목이 둘 이상 이어진 줄을 찾는다.
     * 어느 사례에도 이은 줄이 없는 명령은 빠진다(요구사항에 이은 문자열 문장과 순서 문장을 쓰지 않는다)
     */
    static Map<String, Character> joinSeparators(CommandListDto list, List<OutputCaseDto> cases) {
        Map<String, Command> byName = new LinkedHashMap<>();
        for (Command c : nz(list.commands())) byName.put(c.name(), c);
        Map<String, Character> out = new LinkedHashMap<>();
        for (var oc : nz(cases)) {
            List<String> expected = text(oc.expected()).lines().map(String::strip).filter(l -> !l.isEmpty()).toList();
            int k = 0;
            for (String raw : text(oc.input()).lines().toList()) {
                String line = raw.strip();
                if (line.isEmpty() || line.startsWith("#")) continue;
                Command c = byName.get(line.split("\\s+", 2)[0]);
                if (c == null || c.kind() != Kind.QUERY) continue;
                if (k >= expected.size()) break;
                String result = expected.get(k++);
                if (c.output() != Output.STRING || c.order() == null || out.containsKey(c.name())) continue;
                if (result.contains(";")) out.put(c.name(), ';');
                else if (result.contains(",")) out.put(c.name(), ',');
            }
        }
        return out;
    }

    private static String outputWord(Output o) {
        return switch (o) {
            case INT -> "정수";
            case BOOL -> "참거짓";
            case STRING -> "문자열";
            case LIST -> "쉼표로 이은 목록";
            case NONE -> "-";
        };
    }

    private static String argWords(Command c) {
        return String.join(", ", c.args().stream().map(a -> switch (a) {
            case INT -> "정수";
            case STRING -> "문자열";
            case DATE -> "날짜 YYYY-MM-DD";
            case DATETIME -> "날짜와 시각 YYYY-MM-DDTHH:MM";
            case BOOL -> "true/false";
        }).toList());
    }

    /** 여러 줄을 `줄` / `줄` 로 한 줄에 */
    private static String joined(String text) {
        List<String> lines = (text == null ? "" : text).lines().map(String::strip).filter(l -> !l.isEmpty()).toList();
        return String.join(" / ", lines.stream().map(l -> "`" + l + "`").toList());
    }

    /** 품질 게이트(테스트 근거 점검)에 줄 사례별 본문: 사례 이름 → 입력과 기대 출력 */
    static Map<String, String> caseBodies(List<OutputCaseDto> cases) {
        Map<String, String> out = new LinkedHashMap<>();
        for (var c : nz(cases)) out.put(c.name(), "[입력]\n" + text(c.input()) + "\n[기대 출력]\n" + text(c.expected()));
        return out;
    }

    private static String text(String s) {
        return s == null ? "" : s;
    }

    private static String clip(String s) {
        String t = s.strip();
        return t.length() > 200 ? t.substring(0, 200) + "…" : t;
    }
}
