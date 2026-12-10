package com.pair.domain.taskgen.service;

import com.pair.domain.taskgen.dto.DevDraftDto;
import com.pair.infra.sandbox.SourceLanguage;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 개발 과제의 언어별 규칙 모음(경로 규칙, 테스트 이름 뽑기, 힌트 주석 기호, 번역 프롬프트의 언어별 규칙 표).
 * 설계: pAIr-docs 설계/같은_과제_여러_언어.md 3~4절. 언어를 정하는 방법은 응시·채점과 같다(SourceLanguage, 파일 확장자).
 */
final class LanguageRuleService {

    private static final Pattern JAVA_PATH = Pattern.compile("(src|test)/[\\w/]+\\.java");
    private static final Pattern PYTHON_PATH = Pattern.compile("(src|test)/[\\w/]+\\.py");
    private static final Pattern CPP_PATH = Pattern.compile("(src|test)/[\\w/]+\\.(cpp|h|hpp)");

    private static final Pattern JAVA_TEST = Pattern.compile("@(?:Test|ParameterizedTest|RepeatedTest)\\b[\\s\\S]*?void\\s+(\\w+)\\s*\\(");
    private static final Pattern PYTHON_TEST = Pattern.compile("(?m)^\\s*(?:async\\s+)?def\\s+(test_\\w+)");
    private static final Pattern CPP_TEST = Pattern.compile("(?m)^\\s*TEST(?:_F|_P)?\\s*\\(\\s*\\w+\\s*,\\s*(\\w+)\\s*\\)");

    private static final String HINT_WORDS = "(버그|bug|TODO|FIXME|함정|일부러|잘못된|문제가 있)";
    private static final Pattern SLASH_HINT = Pattern.compile("(//|/\\*|\\*).*" + HINT_WORDS, Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern HASH_HINT = Pattern.compile("#.*" + HINT_WORDS, Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    /** 번역 프롬프트에 그대로 들어가는 언어별 규칙 표(설계 4절) */
    static final String RULES_TABLE = """
            | 항목 | Java | Python | C++ |
            |---|---|---|---|
            | 시작 코드 | src/<pkg>/X.java | src/<pkg>/x.py | src/<pkg>/x.h + x.cpp |
            | 테스트 | test/<pkg>/XTest.java | test/<pkg>/test_x.py | test/<pkg>/x_test.cpp |
            | 금액 | long (원 단위 정수) | int | long long |
            | 소수 | 쓰지 않음 (금액은 원 정수, 비율은 정수 퍼밀) | 쓰지 않음 | 쓰지 않음 |
            | 날짜 | LocalDate | datetime.date | 직접 만든 struct (y,m,d) + 일수 변환 함수 (chrono 달력 연산 금지) |
            | 시각 | LocalDateTime (시간대 없음) | datetime.datetime (naive) | 직접 만든 struct (y,m,d,h,min) |
            | 목록·맵 | List, Map | list, dict | vector, map (.cpp 는 using namespace std;) |
            | 레코드 | record | @dataclass(frozen=True) | struct + operator== |
            | 없는 값 | 쓰지 않음 (null 금지) | None 금지 | 쓰지 않음 |
            | 예외 | 쓰지 않음 | 쓰지 않음 | 쓰지 않음 |""";

    /** 공개 api 메서드 이름으로 쓰지 않는 C++ 표준 함수 이름(C++ 번역에서 멤버가 std 함수를 가린다. api 는 세 언어 이름이 같아야 해서 설계도에서 막는다) */
    static final java.util.Set<String> STD_API_NAMES = java.util.Set.of("remove", "find", "count", "sort", "min", "max", "swap", "distance", "size", "begin", "end", "erase",
            "insert", "clear", "empty", "fill", "copy", "move", "reverse", "merge", "accumulate", "unique", "replace", "search", "transform", "rotate", "equal", "data");
    private static final Pattern API_METHOD = Pattern.compile("\\.(\\w+)\\s*\\(");

    /** api 항목의 메서드 이름이 C++ 표준 함수 이름이면 고칠 방향과 함께 문제로 돌려준다(설계도 부분 수정으로 바로 고쳐진다) */
    static List<String> apiNameProblems(List<String> api) {
        List<String> bad = new java.util.ArrayList<>();
        for (String a : api == null ? List.<String>of() : api) {
            if (a == null) continue;
            var m = API_METHOD.matcher(a);
            if (m.find() && STD_API_NAMES.contains(m.group(1))) {
                bad.add("api 메서드 이름 " + m.group(1) + " 은 C++ 표준 함수 이름과 같아 C++ 번역에서 겹칩니다. 대상 단어를 붙인 이름(" + m.group(1) + " → " + m.group(1) + "Item, "
                        + "count → countMatching, find → findByName 꼴)으로 바꾸고 commandList.method·사례도 맞추세요: " + a);
            }
        }
        return bad;
    }

    private static final String BLUEPRINT_LINE = "[세 언어 출제] 이 과제는 같은 문제를 Java·Python·C++ 세 언어로 냅니다. 결함(flaws)은 업무 규칙(경계 포함, 적용 순서, 포함·제외, 파일 형식)에서만 나오게 하고 언어 차이에서 나오게 하지 않습니다. "
            + "시간 결함(R2)은 시간대·서머타임 계산 없이 시간대 없는 날짜·시각(예: 17시 이후 = 다음 영업일)으로만, 반올림·절사 결함(R3)은 정수 연산(원 단위 정수, 비율은 정수 퍼밀)으로만 만듭니다"
            + "(round()·Math.round 금지: 언어마다 결과가 다릅니다). 소수, 음수의 나눗셈·나머지, 정수 넘침, 문자열 ==, null 이 결과를 가르는 결함은 만들지 않습니다. "
            + "제목(title)·요약(summary)·상황(scenario)에는 프로그래밍 언어 이름(Java·Python·C++)을 쓰지 않습니다(예: '…배정하는 기능을 구현한다').";
    private static final String CODE_LINE = "[세 언어 출제] 코드는 Java 로 쓰되 Python·C++ 로 그대로 옮길 수 있게 씁니다: long·int·String·boolean·LocalDate·LocalDateTime(시간대 없음)·List·Map·record 만 쓰고, "
            + "소수(float·double), null, 예외, Optional, 리플렉션, 외부 라이브러리는 쓰지 않습니다. "
            + "날짜는 시간대 없는 날짜를 정수 일수(예: 1970-01-01부터 며칠)나 연·월·일 정수로 다루고, 날짜 계산(더하기·빼기·요일·월말·영업일)은 이 정수로 직접 만든 작은 함수로 합니다. "
            + "C++ 로 옮길 때 std::chrono 달력 연산(year_month, operator/, sys_days 산술)을 쓰지 않아도 되도록 java.time 의 복잡한 API(Period, TemporalAdjusters, YearMonth 등)도 쓰지 않습니다.";
    private static final String WRITING_LINE = "[세 언어 출제] 제목·요약에 프로그래밍 언어 이름(Java·Python·C++)을 쓰지 않습니다(같은 과제를 세 언어로 냅니다). 설명·요구사항·NOTES.md 에 파일 확장자(.java 등)와 특정 언어의 말(LocalDate, long, record, JUnit 등)을 쓰지 않습니다. "
            + "파일·클래스는 확장자 없이 이름만 말하고, 날짜 표시는 2026-03-01 처럼 언어 중립으로 씁니다.";

    private static final Pattern LANGUAGE_NAME = Pattern.compile("(?<![A-Za-z])(?:java|python|c\\+\\+)(?![A-Za-z+])(?:으로|로)?\\s*|(?:자바(?!스크립트)|파이썬)(?:으로|로)?\\s*",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    private LanguageRuleService() {}

    /** 주제 문장에서 프로그래밍 언어 이름을 뺀다("배정하는 Java 기능을 구현한다" → "배정하는 기능을 구현한다"). 세 언어로 내므로 주제는 언어 중립이어야 한다 */
    static String withoutLanguageName(String s) {
        if (s == null || s.isEmpty()) return s;
        return LANGUAGE_NAME.matcher(s).replaceAll("").replaceAll(" {2,}", " ").strip();
    }

    /** 설계도의 제목·요약·상황에 언어 이름이 있으면 문제로 돌려준다(설계도를 다시 쓰게 하는 피드백이 된다) */
    static List<String> languageNameProblems(com.pair.domain.taskgen.dto.BlueprintDto b) {
        List<String> bad = new ArrayList<>();
        for (String[] field : new String[][] {{"제목(title)", b.title()}, {"요약(summary)", b.summary()}, {"상황(scenario)", b.scenario()}}) {
            if (field[1] != null && LANGUAGE_NAME.matcher(field[1]).find()) {
                bad.add(field[0] + " 에 프로그래밍 언어 이름이 있습니다. 같은 과제를 Java·Python·C++ 세 언어로 내므로 언어 이름을 빼고 다시 쓰세요: " + field[1]);
            }
        }
        return bad;
    }

    /** 개발 과제는 항상 세 언어로 만들므로, 설계도 호출 입력 끝에 결함 제약(설계 5절)을 붙인다 */
    static String blueprintLine() {
        return "\n\n" + BLUEPRINT_LINE;
    }

    /** 시작 코드 호출 입력 끝에 붙는 글(다른 언어로 그대로 옮길 수 있게) */
    static String codeLine() {
        return "\n\n" + CODE_LINE;
    }

    /** 작성 호출 입력 끝에 붙는 글(설명에 .java 금지) */
    static String writingLine() {
        return "\n\n" + WRITING_LINE;
    }

    /** 초안의 언어: 시작 코드·테스트·정답 파일의 확장자로 정한다. 소스 파일이 없으면 JAVA */
    static SourceLanguage of(DevDraftDto d) {
        List<String> paths = new ArrayList<>();
        for (var list : java.util.Arrays.asList(d == null ? null : d.files(), d == null ? null : d.hiddenTests(), d == null ? null : d.solution())) {
            if (list != null) list.stream().filter(f -> f != null && f.path() != null).forEach(f -> paths.add(f.path()));
        }
        return SourceLanguage.of(paths);
    }

    /** 이 언어에서 허용하는 소스 파일 경로 모양: (src|test)/…확장자 */
    static Pattern path(SourceLanguage l) {
        return switch (l) {
            case JAVA -> JAVA_PATH;
            case PYTHON -> PYTHON_PATH;
            case CPP -> CPP_PATH;
        };
    }

    private static String extensions(SourceLanguage l) {
        return switch (l) {
            case JAVA -> "java";
            case PYTHON -> "py";
            case CPP -> "cpp 또는 h";
        };
    }

    /** 경로 형식 오류 메시지에 쓰는 예시 */
    static String pathExample(SourceLanguage l) {
        return "src/…" + extensions(l) + " 또는 test/…" + extensions(l);
    }

    /** src/ 파일만 가능한 곳(오답·다른 풀이)의 경로 예시 */
    static String srcExample(SourceLanguage l) {
        return "src/…" + extensions(l);
    }

    /** 시작 코드에 힌트 주석이 있는지 보는 규칙(주석 기호가 언어마다 다르다) */
    static Pattern hint(SourceLanguage l) {
        return l == SourceLanguage.PYTHON ? HASH_HINT : SLASH_HINT;
    }

    static String label(SourceLanguage l) {
        return switch (l) {
            case JAVA -> "Java";
            case PYTHON -> "Python";
            case CPP -> "C++";
        };
    }

    /** 파일 경로 → 그 파일의 언어. 소스 파일이 아니면 null */
    static SourceLanguage languageOfPath(String path) {
        for (SourceLanguage l : SourceLanguage.values()) if (l.isSource(path)) return l;
        return null;
    }

    /** 테스트 파일 한 개에서 테스트 이름(메서드·함수·케이스 이름)을 나온 순서대로. 파일 확장자로 언어를 고른다(그 밖이면 Java) */
    static List<String> testNames(String path, String content) {
        List<String> out = new ArrayList<>();
        if (content == null) return out;
        SourceLanguage l = path == null ? null : languageOfPath(path);
        Pattern p = l == SourceLanguage.PYTHON ? PYTHON_TEST : l == SourceLanguage.CPP ? CPP_TEST : JAVA_TEST;
        Matcher m = p.matcher(content);
        while (m.find()) out.add(m.group(1));
        return out;
    }

    /**
     * 테스트 파일 한 개에서 테스트 이름(비교 이름) → 본문. Java·C++ 는 선언 뒤 중괄호 블록, Python 은 다음 테스트 선언 앞까지.
     * 같은 이름이 둘이면 본문을 이어 붙인다
     */
    static java.util.Map<String, String> testBodies(String path, String content) {
        java.util.Map<String, String> out = new java.util.LinkedHashMap<>();
        if (content == null) return out;
        SourceLanguage l = path == null ? null : languageOfPath(path);
        Pattern p = l == SourceLanguage.PYTHON ? PYTHON_TEST : l == SourceLanguage.CPP ? CPP_TEST : JAVA_TEST;
        Matcher m = p.matcher(content);
        List<int[]> spans = new ArrayList<>();
        List<String> names = new ArrayList<>();
        while (m.find()) {
            spans.add(new int[] {m.start(), m.end()});
            names.add(m.group(1));
        }
        for (int i = 0; i < spans.size(); i++) {
            String body;
            if (l == SourceLanguage.PYTHON) {
                body = content.substring(spans.get(i)[1], i + 1 < spans.size() ? spans.get(i + 1)[0] : content.length());
            } else {
                int open = content.indexOf('{', spans.get(i)[1]);
                if (open < 0) continue;
                int depth = 1, j = open + 1;
                for (; j < content.length() && depth > 0; j++) {
                    char c = content.charAt(j);
                    if (c == '{') depth++;
                    else if (c == '}') depth--;
                }
                body = content.substring(open + 1, j);
            }
            out.merge(canonical(names.get(i)), body, (a, b) -> a + "\n" + b);
        }
        return out;
    }

    /**
     * 언어가 달라도 같은 테스트인지 비교하는 이름: 소문자로 바꾸고 밑줄·괄호·매개변수를 떼고 앞의 test 를 뗀다.
     * pointsPerItem · test_points_per_item · TEST(S, PointsPerItem) 가 모두 "pointsperitem" 이 된다
     */
    static String canonical(String name) {
        if (name == null) return "";
        String n = name.substring(name.lastIndexOf('.') + 1);
        int bracket = n.indexOf('[');
        if (bracket >= 0) n = n.substring(0, bracket);
        n = n.replace("()", "").replace("_", "").toLowerCase(Locale.ROOT);
        return n.startsWith("test") && n.length() > 4 ? n.substring(4) : n;
    }

    /** 실행 결과의 테스트 이름("패키지.클래스.메서드" 등)을 비교 이름으로 */
    static Set<String> canonical(Iterable<String> names) {
        Set<String> out = new LinkedHashSet<>();
        for (String n : names) out.add(canonical(n));
        return out;
    }

    /** 경로의 마지막 조각에서 확장자를 뗀 이름(클래스 이름·파일 이름) */
    static String stem(String path) {
        String base = path.substring(path.lastIndexOf('/') + 1);
        int dot = base.lastIndexOf('.');
        return dot > 0 ? base.substring(0, dot) : base;
    }

    /**
     * 실행 결과의 테스트 이름이 숨은 테스트의 것인가. Java 는 숨은 테스트 파일의 클래스 이름이 이름에 들어 있는지(옛 규칙 그대로),
     * Python·C++ 는 테스트 이름이 숨은 테스트 파일의 이름 집합에 있는지(C++ 는 결과의 클래스 이름이 파일 이름과 다르다)로 가른다
     */
    static Predicate<String> isHiddenTest(DevDraftDto d) {
        if (of(d) == SourceLanguage.JAVA) {
            List<String> classes = new ArrayList<>();
            for (var f : d.hiddenTests()) classes.add(stem(f.path()));
            return name -> classes.stream().anyMatch(name::contains);
        }
        Set<String> hidden = canonical(GenTextService.testNames(d.hiddenTests()));
        return name -> hidden.contains(canonical(name));
    }
}
