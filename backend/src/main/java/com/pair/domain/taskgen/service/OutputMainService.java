package com.pair.domain.taskgen.service;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.IntFunction;
import java.util.regex.Pattern;

import org.springframework.stereotype.Service;

import com.pair.domain.taskgen.dto.CommandListDto;
import com.pair.domain.taskgen.dto.CommandListDto.ArgType;
import com.pair.domain.taskgen.dto.CommandListDto.Command;
import com.pair.domain.taskgen.dto.CommandListDto.Kind;
import com.pair.domain.taskgen.dto.CommandListDto.Literal;
import com.pair.domain.taskgen.dto.CommandListDto.Output;

/**
 * 출력 비교형 개발 과제의 진입 파일(Main)을 명령 목록에서 코드로 만든다. 모델이 쓰지 않으므로 세 언어가 같은 규칙으로 동작한다.
 * 입력 규칙: pAIr-docs 설계/출력_비교형_개발_과제.md 2절. 세 언어의 공통 동작은 같은 순서로 쓴 아래 템플릿 세 벌이다.
 */
@Service
public class OutputMainService {

    private static final Pattern CLASS_NAME = Pattern.compile("[A-Z][A-Za-z0-9]*");
    private static final Pattern METHOD_NAME = Pattern.compile("[a-z][A-Za-z0-9]*");
    /** Java 에서는 메서드 이름이 되지만 C++·Python 에서는 예약어인 이름(Main 이 그 이름으로 부르므로 번역에서 바꿀 수 없다) */
    private static final Set<String> RESERVED_METHODS = Set.of("template", "delete", "register", "operator", "union", "friend", "namespace", "typename", "auto", "inline", "signed",
            "unsigned", "virtual", "using", "explicit", "export", "typedef", "mutable", "sizeof", "typeid", "decltype", "and", "or", "not", "xor", "bitand", "bitor", "compl",
            "from", "pass", "global", "lambda", "def", "del", "in", "is", "as", "with", "yield", "raise", "except", "nonlocal", "async", "await", "elif");
    private static final Pattern COMMAND_NAME = Pattern.compile("[A-Z][A-Z0-9_]*");
    private static final Pattern PATH = Pattern.compile("[A-Za-z0-9_./]+");
    private static final Pattern TYPE_NAME = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");

    public String javaMain(CommandListDto list) {
        validate(list);
        String imports = list.javaImport() == null ? "" : "import " + list.javaImport() + ";\n";
        String ctor = String.join(", ", list.constructorArgs().stream().map(l -> javaConvert(l.type(), quote(l.value()))).toList());
        StringBuilder cases = new StringBuilder();
        for (Command c : list.commands()) {
            String call = "obj." + c.method() + "(" + joinArgs(c, i -> javaConvert(c.args().get(i), "t.get(" + (i + 1) + ")")) + ")";
            cases.append("            case ").append(quote(c.name())).append(" -> {\n                need(t, ").append(c.args().size()).append(");\n");
            cases.append(switch (c.kind()) {
                case ACTION -> "                " + call + ";\n                return null;\n";
                case QUERY -> c.output() == Output.NONE
                        ? "                " + call + ";\n                return \"-\";\n"
                        : "                return fmt(" + call + ");\n";
            });
            cases.append("            }\n");
        }
        return JAVA.replace("@@IMPORT@@", imports).replace("@@CLASS@@", list.className()).replace("@@CTOR@@", ctor)
                .replace("@@CASES@@", cases.toString());
    }

    public String pythonMain(CommandListDto list) {
        validate(list);
        String module = list.pythonModule() != null ? list.pythonModule() : snake(list.className());
        String ctor = String.join(", ", list.constructorArgs().stream().map(l -> pythonConvert(l.type(), quote(l.value()))).toList());
        StringBuilder cases = new StringBuilder();
        for (Command c : list.commands()) {
            String call = "obj." + snake(c.method()) + "(" + joinArgs(c, i -> pythonConvert(c.args().get(i), "t[" + (i + 1) + "]")) + ")";
            cases.append("    if c == ").append(quote(c.name())).append(":\n        need(t, ").append(c.args().size()).append(")\n");
            cases.append(switch (c.kind()) {
                case ACTION -> "        " + call + "\n        return None\n";
                case QUERY -> c.output() == Output.NONE
                        ? "        " + call + "\n        return '-'\n"
                        : "        return fmt(" + call + ")\n";
            });
        }
        return PYTHON.replace("@@MODULE@@", module).replace("@@CLASS@@", list.className()).replace("@@CTOR@@", ctor)
                .replace("@@CASES@@", cases.toString());
    }

    public String cppMain(CommandListDto list) {
        validate(list);
        String header = list.cppHeader() != null ? list.cppHeader() : snake(list.className()) + ".h";
        String dateInclude = list.cppDateHeader() == null ? "" : "#include \"" + list.cppDateHeader() + "\"\n";
        String dateType = list.cppDateType() != null ? list.cppDateType() : "Date";
        String dateTimeType = list.cppDateTimeType() != null ? list.cppDateTimeType() : "DateTime";
        String ctor = String.join(", ", list.constructorArgs().stream().map(l -> cppConvert(l.type(), quote(l.value()))).toList());
        StringBuilder cases = new StringBuilder();
        for (Command c : list.commands()) {
            String call = "obj." + c.method() + "(" + joinArgs(c, i -> cppConvert(c.args().get(i), "t[" + (i + 1) + "]")) + ")";
            cases.append("    if (c == ").append(quote(c.name())).append(") {\n        need(t, ").append(c.args().size()).append(");\n");
            cases.append(switch (c.kind()) {
                case ACTION -> "        " + call + ";\n        return false;\n";
                case QUERY -> c.output() == Output.NONE
                        ? "        " + call + ";\n        out = \"-\";\n        return true;\n"
                        : "        out = fmt(" + call + ");\n        return true;\n";
            });
            cases.append("    }\n");
        }
        String helpers = usesDate(list) ? CPP_DATE.replace("@@DATE@@", dateType).replace("@@DATETIME@@", dateTimeType) : "";
        return CPP.replace("@@DATEHELPERS@@", helpers).replace("@@HEADER@@", header).replace("@@DATEINCLUDE@@", dateInclude).replace("@@CLASS@@", list.className()).replace("@@CTOR@@", ctor)
                .replace("@@CASES@@", cases.toString());
    }

    private static boolean usesDate(CommandListDto list) {
        return list.commands().stream().anyMatch(c -> c.args().contains(ArgType.DATE) || c.args().contains(ArgType.DATETIME))
                || list.constructorArgs().stream().anyMatch(l -> l.type() == ArgType.DATE || l.type() == ArgType.DATETIME);
    }

    private static String joinArgs(Command c, IntFunction<String> arg) {
        List<String> parts = new ArrayList<>();
        for (int i = 0; i < c.args().size(); i++) parts.add(arg.apply(i));
        return String.join(", ", parts);
    }

    private static String javaConvert(ArgType type, String text) {
        return switch (type) {
            case INT -> "toLong(" + text + ")";
            case STRING -> text;
            case DATE -> "toDate(" + text + ")";
            case DATETIME -> "toDateTime(" + text + ")";
            case BOOL -> "toBool(" + text + ")";
        };
    }

    private static String pythonConvert(ArgType type, String text) {
        return switch (type) {
            case INT -> "to_int(" + text + ")";
            case STRING -> text;
            case DATE -> "to_date(" + text + ")";
            case DATETIME -> "to_datetime(" + text + ")";
            case BOOL -> "to_bool(" + text + ")";
        };
    }

    private static String cppConvert(ArgType type, String text) {
        return switch (type) {
            case INT -> "toLong(" + text + ")";
            case STRING -> "string(" + text + ")";
            case DATE -> "toDate(" + text + ")";
            case DATETIME -> "toDateTime(" + text + ")";
            case BOOL -> "toBool(" + text + ")";
        };
    }

    /** 세 언어 문자열 리터럴이 모두 읽는 모양으로 만든다 */
    private static String quote(String s) {
        StringBuilder b = new StringBuilder("\"");
        for (char ch : s.toCharArray()) {
            switch (ch) {
                case '\\' -> b.append("\\\\");
                case '"' -> b.append("\\\"");
                case '\n' -> b.append("\\n");
                case '\r' -> b.append("\\r");
                case '\t' -> b.append("\\t");
                default -> b.append(ch);
            }
        }
        return b.append('"').toString();
    }

    static String snake(String name) {
        return name.replaceAll("([a-z0-9])([A-Z])", "$1_$2").toLowerCase(java.util.Locale.ROOT);
    }

    private static void validate(CommandListDto list) {
        require(list.className() != null && CLASS_NAME.matcher(list.className()).matches(), "클래스 이름이 올바르지 않습니다: " + list.className());
        require(list.javaImport() == null || PATH.matcher(list.javaImport()).matches(), "javaImport 가 올바르지 않습니다");
        require(list.pythonModule() == null || PATH.matcher(list.pythonModule()).matches(), "pythonModule 이 올바르지 않습니다");
        require(list.cppHeader() == null || PATH.matcher(list.cppHeader()).matches(), "cppHeader 가 올바르지 않습니다");
        require(list.cppDateHeader() == null || PATH.matcher(list.cppDateHeader()).matches(), "cppDateHeader 가 올바르지 않습니다");
        require(list.cppDateType() == null || TYPE_NAME.matcher(list.cppDateType()).matches(), "cppDateType 이 올바르지 않습니다");
        require(list.cppDateTimeType() == null || TYPE_NAME.matcher(list.cppDateTimeType()).matches(), "cppDateTimeType 이 올바르지 않습니다");
        require(list.constructorArgs() != null && list.commands() != null && !list.commands().isEmpty(), "생성자 인자 목록과 명령이 필요합니다");
        for (Literal l : list.constructorArgs()) {
            require(l.type() != null && l.value() != null, "생성자 인자에는 종류와 값이 필요합니다");
        }
        Set<String> names = new HashSet<>();
        for (Command c : list.commands()) {
            require(c.name() != null && COMMAND_NAME.matcher(c.name()).matches(), "명령 이름은 대문자 영어여야 합니다: " + c.name());
            require(names.add(c.name()), "명령 이름이 겹칩니다: " + c.name());
            require(c.kind() != null && c.args() != null && c.args().stream().noneMatch(java.util.Objects::isNull), c.name() + ": 종류와 인자 종류 목록이 필요합니다");
            require(c.method() != null && METHOD_NAME.matcher(c.method()).matches(), c.name() + ": 메서드 이름이 올바르지 않습니다");
            require(!RESERVED_METHODS.contains(c.method()) && !RESERVED_METHODS.contains(snake(c.method())),
                    c.name() + ": 메서드 이름 " + c.method() + " 은 C++ 이나 Python 의 예약어라 Main 이 부를 수 없습니다. 다른 이름을 쓰세요");
            require(c.kind() == Kind.ACTION || c.output() != null, c.name() + ": 조회 명령은 출력 변환이 필요합니다");
        }
        require(!usesDate(list) || list.cppDateHeader() != null, "날짜 인자가 있으면 cppDateHeader 가 필요합니다");
    }

    private static void require(boolean ok, String message) {
        if (!ok) throw new IllegalArgumentException(message);
    }

    private static final String JAVA = """
            import java.io.BufferedReader;
            import java.io.FileDescriptor;
            import java.io.FileOutputStream;
            import java.io.IOException;
            import java.io.InputStreamReader;
            import java.io.PrintStream;
            import java.nio.charset.StandardCharsets;
            import java.time.LocalDate;
            import java.time.LocalDateTime;
            import java.util.ArrayList;
            import java.util.List;
            import java.util.StringJoiner;
            @@IMPORT@@
            public class Main {

                public static void main(String[] args) throws IOException {
                    PrintStream out = new PrintStream(new FileOutputStream(FileDescriptor.out), false, StandardCharsets.UTF_8);
                    BufferedReader in = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
                    @@CLASS@@ obj = new @@CLASS@@(@@CTOR@@);
                    String line;
                    while ((line = in.readLine()) != null) {
                        String s = trim(line);
                        if (s.isEmpty() || s.charAt(0) == '#') continue;
                        String result;
                        try {
                            result = run(obj, tokens(s));
                        } catch (Exception e) {
                            result = "ERROR";
                        }
                        if (result != null) out.print(result + "\\n");
                    }
                    out.flush();
                }

                private static String run(@@CLASS@@ obj, List<String> t) {
                    switch (t.get(0)) {
            @@CASES@@            default -> throw new IllegalArgumentException("unknown command");
                    }
                }

                private static boolean space(char c) {
                    return c == ' ' || c == '\\t';
                }

                private static String trim(String s) {
                    int a = 0;
                    int b = s.length();
                    while (a < b && space(s.charAt(a))) a++;
                    while (b > a && space(s.charAt(b - 1))) b--;
                    return s.substring(a, b);
                }

                private static List<String> tokens(String s) {
                    List<String> r = new ArrayList<>();
                    int i = 0;
                    int n = s.length();
                    while (i < n) {
                        if (space(s.charAt(i))) {
                            i++;
                        } else if (s.charAt(i) == '"') {
                            int end = s.indexOf('"', i + 1);
                            if (end < 0) throw new IllegalArgumentException("quote");
                            r.add(s.substring(i + 1, end));
                            i = end + 1;
                        } else {
                            int j = i;
                            while (j < n && !space(s.charAt(j))) j++;
                            r.add(s.substring(i, j));
                            i = j;
                        }
                    }
                    return r;
                }

                private static void need(List<String> t, int count) {
                    if (t.size() != count + 1) throw new IllegalArgumentException("arg count");
                }

                private static long toLong(String s) {
                    int from = s.startsWith("-") ? 1 : 0;
                    if (s.length() == from) throw new IllegalArgumentException("int");
                    for (int k = from; k < s.length(); k++) {
                        if (s.charAt(k) < '0' || s.charAt(k) > '9') throw new IllegalArgumentException("int");
                    }
                    return Long.parseLong(s);
                }

                private static boolean toBool(String s) {
                    if (s.equals("true")) return true;
                    if (s.equals("false")) return false;
                    throw new IllegalArgumentException("bool");
                }

                private static int digits(String s, int from, int to) {
                    int v = 0;
                    for (int k = from; k < to; k++) {
                        char c = s.charAt(k);
                        if (c < '0' || c > '9') throw new IllegalArgumentException("digit");
                        v = v * 10 + (c - '0');
                    }
                    return v;
                }

                private static LocalDate toDate(String s) {
                    if (s.length() != 10 || s.charAt(4) != '-' || s.charAt(7) != '-') throw new IllegalArgumentException("date");
                    int year = digits(s, 0, 4);
                    if (year < 1) throw new IllegalArgumentException("date");
                    return LocalDate.of(year, digits(s, 5, 7), digits(s, 8, 10));
                }

                private static LocalDateTime toDateTime(String s) {
                    if (s.length() != 16 || s.charAt(10) != 'T' || s.charAt(13) != ':') throw new IllegalArgumentException("datetime");
                    return toDate(s.substring(0, 10)).atTime(digits(s, 11, 13), digits(s, 14, 16));
                }

                private static String fmt(Object v) {
                    if (v == null) return "-";
                    if (v instanceof List<?> list) {
                        if (list.isEmpty()) return "-";
                        StringJoiner j = new StringJoiner(",");
                        for (Object o : list) j.add(fmt(o));
                        return j.toString();
                    }
                    return String.valueOf(v);
                }
            }
            """;

    private static final String PYTHON = """
            import datetime
            import sys

            from @@MODULE@@ import @@CLASS@@


            def space(c):
                return c == ' ' or c == '\\t'


            def tokens(s):
                r = []
                i = 0
                n = len(s)
                while i < n:
                    if space(s[i]):
                        i += 1
                    elif s[i] == '"':
                        end = s.find('"', i + 1)
                        if end < 0:
                            raise ValueError('quote')
                        r.append(s[i + 1:end])
                        i = end + 1
                    else:
                        j = i
                        while j < n and not space(s[j]):
                            j += 1
                        r.append(s[i:j])
                        i = j
                return r


            def need(t, count):
                if len(t) != count + 1:
                    raise ValueError('arg count')


            def digits(s, start, end):
                part = s[start:end]
                if not all('0' <= c <= '9' for c in part):
                    raise ValueError('digit')
                return int(part)


            def to_int(s):
                body = s[1:] if s.startswith('-') else s
                if not body or not all('0' <= c <= '9' for c in body):
                    raise ValueError('int')
                v = int(s)
                if v < -(2 ** 63) or v > 2 ** 63 - 1:
                    raise ValueError('int')
                return v


            def to_bool(s):
                if s == 'true':
                    return True
                if s == 'false':
                    return False
                raise ValueError('bool')


            def to_date(s):
                if len(s) != 10 or s[4] != '-' or s[7] != '-':
                    raise ValueError('date')
                return datetime.date(digits(s, 0, 4), digits(s, 5, 7), digits(s, 8, 10))


            def to_datetime(s):
                if len(s) != 16 or s[10] != 'T' or s[13] != ':':
                    raise ValueError('datetime')
                d = to_date(s[:10])
                return datetime.datetime(d.year, d.month, d.day, digits(s, 11, 13), digits(s, 14, 16))


            def fmt(v):
                if v is None:
                    return '-'
                if isinstance(v, bool):
                    return 'true' if v else 'false'
                if isinstance(v, (list, tuple)):
                    return ','.join(fmt(x) for x in v) if v else '-'
                return str(v)


            def run(obj, t):
                c = t[0]
            @@CASES@@    raise ValueError('unknown command')


            def main():
                sys.stdin.reconfigure(encoding='utf-8')
                sys.stdout.reconfigure(encoding='utf-8', newline='\\n')
                obj = @@CLASS@@(@@CTOR@@)
                for raw in sys.stdin:
                    s = raw.strip(' \\t\\r\\n')
                    if not s or s[0] == '#':
                        continue
                    try:
                        result = run(obj, tokens(s))
                    except Exception:
                        result = 'ERROR'
                    if result is not None:
                        sys.stdout.write(result + '\\n')
                sys.stdout.flush()


            main()
            """;

    private static final String CPP = """
            #include <iostream>
            #include <stdexcept>
            #include <string>
            #include <type_traits>
            #include <vector>
            #include "@@HEADER@@"
            @@DATEINCLUDE@@
            using namespace std;

            static bool space(char c) { return c == ' ' || c == '\\t'; }

            static string trim(const string& s) {
                size_t a = 0;
                size_t b = s.size();
                while (a < b && space(s[a])) a++;
                while (b > a && space(s[b - 1])) b--;
                return s.substr(a, b - a);
            }

            static vector<string> tokens(const string& s) {
                vector<string> r;
                size_t i = 0;
                size_t n = s.size();
                while (i < n) {
                    if (space(s[i])) {
                        i++;
                    } else if (s[i] == '"') {
                        size_t end = s.find('"', i + 1);
                        if (end == string::npos) throw invalid_argument("quote");
                        r.push_back(s.substr(i + 1, end - i - 1));
                        i = end + 1;
                    } else {
                        size_t j = i;
                        while (j < n && !space(s[j])) j++;
                        r.push_back(s.substr(i, j - i));
                        i = j;
                    }
                }
                return r;
            }

            [[maybe_unused]] static void need(const vector<string>& t, size_t count) {
                if (t.size() != count + 1) throw invalid_argument("arg count");
            }

            [[maybe_unused]] static long long toLong(const string& s) {
                size_t from = (!s.empty() && s[0] == '-') ? 1 : 0;
                if (s.size() == from) throw invalid_argument("int");
                for (size_t k = from; k < s.size(); k++) {
                    if (s[k] < '0' || s[k] > '9') throw invalid_argument("int");
                }
                return stoll(s);
            }

            [[maybe_unused]] static bool toBool(const string& s) {
                if (s == "true") return true;
                if (s == "false") return false;
                throw invalid_argument("bool");
            }

            @@DATEHELPERS@@
            [[maybe_unused]] static string fmt(const string& v) { return v; }
            [[maybe_unused]] static string fmt(const char* v) { return v; }
            [[maybe_unused]] static string fmt(bool v) { return v ? "true" : "false"; }
            template <typename T, typename = enable_if_t<is_integral_v<T> && !is_same_v<T, bool>>>
            [[maybe_unused]] static string fmt(T v) { return to_string(v); }
            template <typename T>
            [[maybe_unused]] static string fmt(const vector<T>& v) {
                if (v.empty()) return "-";
                string r;
                for (size_t i = 0; i < v.size(); i++) {
                    if (i > 0) r += ",";
                    r += fmt(v[i]);
                }
                return r;
            }

            static bool run(@@CLASS@@& obj, const vector<string>& t, string& out) {
                const string& c = t[0];
            @@CASES@@    throw invalid_argument("unknown command");
            }

            int main() {
                ios::sync_with_stdio(false);
                @@CLASS@@ obj = @@CLASS@@(@@CTOR@@);
                string line;
                while (getline(cin, line)) {
                    if (!line.empty() && line.back() == '\\r') line.pop_back();
                    string s = trim(line);
                    if (s.empty() || s[0] == '#') continue;
                    string result;
                    bool has;
                    try {
                        has = run(obj, tokens(s), result);
                    } catch (...) {
                        result = "ERROR";
                        has = true;
                    }
                    if (has) cout << result << "\\n";
                }
                return 0;
            }
            """;

    private static final String CPP_DATE = """
            static int digits(const string& s, size_t from, size_t to) {
                int v = 0;
                for (size_t k = from; k < to; k++) {
                    if (s[k] < '0' || s[k] > '9') throw invalid_argument("digit");
                    v = v * 10 + (s[k] - '0');
                }
                return v;
            }

            [[maybe_unused]] static @@DATE@@ toDate(const string& s) {
                if (s.size() != 10 || s[4] != '-' || s[7] != '-') throw invalid_argument("date");
                int y = digits(s, 0, 4);
                int m = digits(s, 5, 7);
                int d = digits(s, 8, 10);
                static const int days[] = {31, 28, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31};
                bool leap = (y % 4 == 0 && y % 100 != 0) || y % 400 == 0;
                if (y < 1 || m < 1 || m > 12) throw invalid_argument("date");
                int last = days[m - 1] + ((m == 2 && leap) ? 1 : 0);
                if (d < 1 || d > last) throw invalid_argument("date");
                return @@DATE@@{y, m, d};
            }

            [[maybe_unused]] static @@DATETIME@@ toDateTime(const string& s) {
                if (s.size() != 16 || s[10] != 'T' || s[13] != ':') throw invalid_argument("datetime");
                @@DATE@@ d = toDate(s.substr(0, 10));
                int h = digits(s, 11, 13);
                int mi = digits(s, 14, 16);
                if (h > 23 || mi > 59) throw invalid_argument("datetime");
                return @@DATETIME@@{d.y, d.m, d.d, h, mi};
            }
            """;
}
