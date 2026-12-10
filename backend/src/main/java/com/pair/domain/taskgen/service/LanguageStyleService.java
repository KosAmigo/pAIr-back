package com.pair.domain.taskgen.service;

import static com.pair.domain.taskgen.service.GenTextService.nz;

import com.pair.domain.taskgen.dto.DevDraftDto;
import com.pair.domain.taskgen.dto.GenCheckResultDto;
import com.pair.infra.sandbox.SourceLanguage;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 번역본이 그 언어답게 쓰였는지 보는 경고 검사(설계 pAIr-docs 설계/같은_과제_여러_언어.md, 번역 프롬프트의 언어별 규칙과 같은 내용).
 * Python: snake_case, Java식 getter(get_x()·getX()) 금지, 레코드는 dataclass, List&lt;…&gt;·ArrayList 같은 Java 타입 금지.
 */
final class LanguageStyleService {

    static final String CHECK = "그 언어다운 번역";

    private static final Pattern BLOCK_COMMENT = Pattern.compile("/\\*[\\s\\S]*?\\*/");
    private static final Pattern LINE_COMMENT = Pattern.compile("//[^\\n]*");
    private static final Pattern HASH_COMMENT = Pattern.compile("(?m)#[^\\n]*");
    private static final Pattern TRIPLE_STRING = Pattern.compile("\"\"\"[\\s\\S]*?\"\"\"|'''[\\s\\S]*?'''");
    private static final Pattern STRING = Pattern.compile("\"[^\"\\\\\\n]*+(?:\\\\.[^\"\\\\\\n]*+)*+\"|'[^'\\\\\\n]*+(?:\\\\.[^'\\\\\\n]*+)*+'");

    private static final Pattern PY_CAMEL_DEF = Pattern.compile("(?m)^\\s*(?:async\\s+)?def\\s+([a-z]+[A-Z]\\w*)\\s*\\(");
    private static final Pattern PY_CAMEL_VAR = Pattern.compile("(?m)^\\s*([a-z]+[A-Z]\\w*)\\s*(?::[^=\\n]+)?=[^=]");
    private static final Pattern PY_GETTER = Pattern.compile("(?m)^\\s*def\\s+(get_\\w+)\\s*\\(\\s*self\\s*\\)");
    private static final Pattern PY_JAVA_TYPE = Pattern.compile("\\b(?:List|Map|Set)\\s*<|\\b(?:ArrayList|HashMap|HashSet|LinkedHashMap|LinkedList|StringBuilder|Optional)\\b|\\bnew\\s+[A-Z]");
    private static final Pattern PY_DATACLASS = Pattern.compile("@dataclass\\b");
    private static final Pattern JAVA_RECORD = Pattern.compile("\\brecord\\s+\\w+\\s*\\(");

    private static final Pattern CPP_NEW = Pattern.compile("\\bnew\\s+[A-Za-z_:]");
    private static final Pattern CPP_DELETE = Pattern.compile("\\bdelete\\s*(?:\\[\\s*\\]\\s*)?[A-Za-z_(*]");
    private static final Pattern CPP_GETTER = Pattern.compile("\\bget(?:[A-Z]|_)\\w*\\s*\\(\\s*\\)");
    private static final Pattern USING_NAMESPACE = Pattern.compile("\\busing\\s+namespace\\b");
    private static final Pattern USING_NAMESPACE_STD = Pattern.compile("\\busing\\s+namespace\\s+std\\s*;");
    /** 클래스 멤버와 이름이 겹치기 쉬운 std 알고리즘·함수. 멤버가 있는 클래스 안에서는 std:: 를 붙여야 표준 함수가 불린다 */
    static final Set<String> STD_SHADOWABLE = Set.of("remove", "remove_if", "find", "find_if", "count", "count_if", "sort", "min", "max", "swap", "distance", "size", "begin", "end",
            "erase", "insert", "copy", "fill", "reverse", "unique", "accumulate", "transform", "any_of", "all_of", "none_of", "lower_bound", "upper_bound", "binary_search",
            "move", "forward", "get", "empty", "data", "clamp", "abs", "swap_ranges", "equal", "replace", "search", "merge", "rotate", "for_each", "max_element", "min_element");
    private static final Pattern CPP_STD_CALL = Pattern.compile("\\bstd::(\\w+)");
    private static final Pattern PARAMS = Pattern.compile("\\(([^()]*)\\)");
    private static final Pattern BIG_BY_VALUE = Pattern.compile("^(?:std::)?(?:vector|map|unordered_map|set|unordered_set|string|list|deque)\\b.*\\s\\w+$");

    private LanguageStyleService() {}

    /** 번역본(target) 하나의 src 코드를 본다. java 는 원본(레코드 수 비교용). 문제가 없으면 통과(ok), 있으면 경고(warn) */
    static GenCheckResultDto check(DevDraftDto java, DevDraftDto target) {
        SourceLanguage lang = LanguageRuleService.of(target);
        Set<String> problems = new LinkedHashSet<>();
        boolean sawDataclass = false;
        for (var f : nz(target.files())) {
            if (f == null || f.path() == null || f.content() == null || !f.path().startsWith("src/") || LanguageRuleService.languageOfPath(f.path()) != lang) continue;
            if (lang == SourceLanguage.PYTHON) {
                String code = strip(f.content(), true);
                python(f.path(), code, problems);
                sawDataclass |= PY_DATACLASS.matcher(code).find();
            } else if (lang == SourceLanguage.CPP) {
                cpp(f.path(), strip(f.content(), false), problems);
            }
        }
        if (lang == SourceLanguage.PYTHON && !sawDataclass && hasRecord(java)) problems.add("Java 의 record 를 @dataclass(frozen=True) 로 옮기지 않았습니다");
        List<String> shown = new ArrayList<>(problems);
        if (shown.isEmpty()) return new GenCheckResultDto(CHECK, true, LanguageRuleService.label(lang) + " 코드가 그 언어의 관례를 따릅니다.", GenCheckResultDto.WARN);
        return new GenCheckResultDto(CHECK, false, String.join(" / ", shown.size() > 6 ? shown.subList(0, 6) : shown), GenCheckResultDto.WARN);
    }

    private static boolean hasRecord(DevDraftDto java) {
        return nz(java.files()).stream().anyMatch(f -> f != null && f.content() != null && JAVA_RECORD.matcher(f.content()).find());
    }

    private static void python(String path, String code, Set<String> out) {
        add(out, path, "함수 이름은 snake_case 로", PY_CAMEL_DEF, code);
        add(out, path, "변수 이름은 snake_case 로", PY_CAMEL_VAR, code);
        add(out, path, "Java식 getter 대신 속성·dataclass 필드로", PY_GETTER, code);
        Matcher m = PY_JAVA_TYPE.matcher(code);
        if (m.find()) out.add(path + ": Java 타입 이름 '" + m.group().strip() + "' 은 쓰지 않습니다(list·dict·set 을 쓰세요)");
    }

    private static void cpp(String path, String code, Set<String> out) {
        boolean header = path.endsWith(".h") || path.endsWith(".hpp");
        if (header && USING_NAMESPACE.matcher(code).find()) out.add(path + ": 헤더에는 using namespace 를 쓰지 않습니다(std:: 를 그대로 씁니다)");
        if (!header && !USING_NAMESPACE_STD.matcher(code).find()) out.add(path + ": .cpp 는 include 아래에 using namespace std; 한 줄을 둡니다");
        if (!header && unneededStd(code)) out.add(path + ": .cpp 는 include 아래에 using namespace std; 를 두고 std:: 를 붙이지 않습니다(멤버와 이름이 겹치는 remove·find 같은 표준 함수 호출만 std:: 허용)");
        if (CPP_NEW.matcher(code).find()) out.add(path + ": new 를 직접 쓰지 않습니다(값 타입·std::vector·std::make_unique)");
        if (CPP_DELETE.matcher(code).find()) out.add(path + ": delete 를 직접 쓰지 않습니다");
        Matcher g = CPP_GETTER.matcher(code);
        if (g.find()) out.add(path + ": Java식 getter '" + g.group().strip() + "' 대신 멤버 이름을 그대로 씁니다");
        Matcher p = PARAMS.matcher(code);
        while (p.find()) {
            for (String param : topLevelSplit(p.group(1))) {
                String t = param.strip().replaceAll("\s+", " ");
                if (t.startsWith("const ") || t.contains("&") || t.contains("*") || t.contains(" : ") || t.contains("=") || t.contains(";")) continue;
                if (BIG_BY_VALUE.matcher(t).matches()) {
                    out.add(path + ": 큰 인자 '" + (t.length() > 50 ? t.substring(0, 50) + "…" : t) + "' 는 const& 로 받습니다");
                }
            }
        }
    }

    /** std:: 를 붙인 이름 중 멤버와 겹칠 수 있는 표준 함수(STD_SHADOWABLE)가 아닌 것이 있는가 */
    private static boolean unneededStd(String code) {
        Matcher m = CPP_STD_CALL.matcher(code);
        while (m.find()) if (!STD_SHADOWABLE.contains(m.group(1))) return true;
        return false;
    }

    private static void add(Set<String> out, String path, String message, Pattern p, String code) {
        Matcher m = p.matcher(code);
        if (m.find()) out.add(path + ": " + message + " (" + m.group(1) + ")");
    }

    /** 꺾쇠 안의 쉼표(map&lt;K, V&gt;)에서는 나누지 않는다 */
    private static List<String> topLevelSplit(String params) {
        List<String> out = new ArrayList<>();
        int depth = 0, from = 0;
        for (int i = 0; i < params.length(); i++) {
            char c = params.charAt(i);
            if (c == '<' || c == '[' || c == '{') depth++;
            else if (c == '>' || c == ']' || c == '}') depth--;
            else if (c == ',' && depth == 0) {
                out.add(params.substring(from, i));
                from = i + 1;
            }
        }
        out.add(params.substring(from));
        return out;
    }

    /** 주석과 문자열 안의 글은 지운다(오탐 방지) */
    private static String strip(String code, boolean python) {
        String s = python ? TRIPLE_STRING.matcher(code).replaceAll(" ") : BLOCK_COMMENT.matcher(code).replaceAll(" ");
        s = STRING.matcher(s).replaceAll("\"\"");
        return (python ? HASH_COMMENT : LINE_COMMENT).matcher(s).replaceAll(" ");
    }
}
