package com.pair.domain.taskgen.service;

import static com.pair.domain.taskgen.service.GenTextService.nz;

import com.pair.domain.taskgen.dto.DevDraftDto.FileDraft;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * M3: 출력 비교형 DEV 에서 정답이 시작 코드에 새로 쓴(바꾼) 줄의 경계 비교를 코드로 살짝 바꾼 변형을 만든다(모델 호출 없음).
 * 비교 연산자 한 칸(>= 와 >, <= 와 <), isAfter 와 isBefore 의 경계 쪽 뒤집기, 경계 상수와 시각의 1 단위 이동.
 * 이 변형이 숨은 필수(required) 사례를 모두 통과하면 경계 정각 값을 확인하는 사례가 없다는 뜻이다(사례 단계가 그 사례를 다시 쓴다).
 * 오탐을 줄이려고 (1) 정답이 바꾼 줄만, (2) 반복문·크기 비교·0 과의 비교는 빼고, (3) 설명·자료에 이상·초과·정각 같은 경계 말이 있을 때만 연산자를 바꾸고,
 * (4) 상수는 설명·자료에 그 값이 나올 때만(자료가 그 값을 말해야 사례에 정각 값을 쓸 수 있다, 기준 문서 8장) 옮긴다
 */
final class BoundaryMutantService {

    /** 변형 하나: 어느 파일 몇 줄을 어떻게 바꿨는지(재생성 피드백에 쓴다)와 바꾼 파일 내용 */
    record Mutant(String path, String before, String after, String content, String method) {
        String describe() {
            return "`" + before.strip() + "` 를 `" + after.strip() + "` 로";
        }
    }

    static final String CHECK = "숨은 필수 사례가 경계 변형을 가름";

    /** 한 번에 피드백에 싣는 생존 변형 수 */
    static final int MAX_FEEDBACK = 3;

    /** 사례 다시 쓰기 피드백(살아남은 변형 전부, 앞의 MAX_FEEDBACK 개) */
    static String feedback(List<Mutant> survivors) {
        StringBuilder sb = new StringBuilder();
        for (Mutant m : survivors.stream().limit(MAX_FEEDBACK).toList()) {
            if (!sb.isEmpty()) sb.append("; ");
            sb.append("정답의 ").append(m.path()).append(" 에서 ").append(m.describe());
        }
        StringBuilder hints = new StringBuilder();
        for (Mutant m : survivors.stream().limit(MAX_FEEDBACK).toList()) {
            String hint = rangeHint(m);
            if (hint != null) hints.append(' ').append(hint);
        }
        return sb + " 바꾼 오답이 숨은 필수 사례를 모두 통과합니다(경계 정각 값을 확인하는 필수 사례가 없음)." + hints + " "
                + "이 사례를 같은 규칙을 시험하되, 그 줄이 비교하는 값과 정확히 같은 입력(마감 시각 정각, 기준 금액과 같은 금액)을 쓰도록 다시 쓰세요. "
                + "그 값은 required 입력에 정확히 그 값으로 넣습니다. 경계 정각 값과, 변형이 갈리는 쪽의 값(바로 앞 값) 둘 다 그 값 그대로 쓰세요. "
                + "그 값의 어느 쪽인지 자료가 정하는 값만 쓰고, 설명이나 자료의 시연과 같은 입력 전체를 되풀이하지는 마세요. "
                + "이 사례가 결함을 겨누는 사례라면 결함도 계속 겨눠야 합니다(시작 코드와 출력이 달라야 하므로, 경계 값을 쓰더라도 결함이 드러나는 값은 그대로 두세요)";
    }

    /** 살아남은 변형: proven 은 다른 사례(optional, sample)가 가르는 진짜 경계 누락, unproven 은 어느 사례도 못 가르는 변형(동치일 가능성이 높아 경고로만 둔다) */
    record Survivors(List<Mutant> proven, List<Mutant> unproven) {}

    /** 같은 변형이 사례를 다시 쓴 뒤에도 이만큼 연속 살아남으면(처음 + 두 번 다시 쓴 뒤) 동치로 본다 */
    static final int PERSISTENT_SIGHTINGS = 3;

    /**
     * 연속 생존 횟수를 세어, 다시 써도 계속 살아남는 proven 변형을 unproven 으로 내린다(사례만 다시 쓰는 비용을 더 쓰지 않는다).
     * seen: 변형 → 지금까지 살아남은 라운드 수(호출마다 이번 라운드를 더한다)
     */
    static Survivors demotePersistent(Survivors s, java.util.Map<String, Integer> seen) {
        List<Mutant> proven = new ArrayList<>(), unproven = new ArrayList<>(s.unproven());
        for (Mutant m : s.proven()) {
            int n = seen.merge(m.path() + "\n" + m.after(), 1, Integer::sum);
            (n >= PERSISTENT_SIGHTINGS ? unproven : proven).add(m);
        }
        return new Survivors(proven, unproven);
    }

    /** 어느 사례도 못 가르는 변형의 경고 문장(실패가 아니다) */
    static String unprovenWarning(List<Mutant> unproven) {
        return "경계 변형 " + unproven.size() + "개가 어느 사례(required, optional, sample)로도 갈리지 않아 동치 변형일 가능성이 높아 실패로 세지 않았습니다: "
                + String.join("; ", unproven.stream().limit(MAX_FEEDBACK).map(m -> m.path() + " 의 " + m.describe()).toList());
    }

    /** 두 번째 재작성부터: 앞서 다시 쓴 입력도 변형을 못 죽였다고 알린다(같은 피드백으로 같은 답이 되풀이되지 않게) */
    static String retryNote(List<Mutant> survivors, String triedInput) {
        String tried = triedInput == null ? "" : triedInput.strip().replace("\n", " / ");
        return "[이미 한 번 다시 썼지만 같은 변형이 남았습니다] 앞서 쓴 입력 `" + tried + "` 도 변형을 죽이지 못했습니다. 남은 변형 전부: "
                + String.join("; ", survivors.stream().map(m -> m.path() + " 의 " + m.describe()).toList())
                + ". 앞서 쓴 입력과 다른 값을 쓰세요. 특히 변형이 바꾼 상수가 있으면 그 상수와 원래 상수 사이 구간의 값을 입력에 쓰세요";
    }

    /**
     * 상수를 바꾼 변형이면 변형을 죽이는 입력의 구간 안내(예: `getHour() >= 17` 을 `>= 16` 으로 바꾼 변형은 16 이상 17 미만 입력이 있어야 죽는다). 상수 변형이 아니면 null.
     * 시각 호출(LocalTime.of)은 분 단위로 본다
     */
    static String rangeHint(Mutant m) {
        if (isWeekendSkip(m)) {
            return "이 변형은 날짜를 하루 옮기는 줄을 주말은 건너뛰는(다음 영업일) 규칙으로 바꿨습니다. 금요일이나 토요일에 걸리는 입력(예: 금요일 저녁 접수)을 쓰는 필수 사례가 있어야 죽습니다. "
                    + "월요일부터 목요일 입력만 있으면 원래 코드와 변형이 같은 결과를 냅니다. 자료가 그 요일의 결과를 말하는 값을 쓰세요.";
        }
        Matcher bt = TIME_CALL.matcher(m.before()), at = TIME_CALL.matcher(m.after());
        if (bt.find() && at.find()) {
            String b = bt.group(1) + ":" + String.format("%02d", Integer.parseInt(bt.group(2))), a = at.group(1) + ":" + String.format("%02d", Integer.parseInt(at.group(2)));
            if (b.equals(a)) return null;
            boolean up = Integer.parseInt(at.group(1)) * 60 + Integer.parseInt(at.group(2)) > Integer.parseInt(bt.group(1)) * 60 + Integer.parseInt(bt.group(2));
            return rangeSentence(up ? b : a, up ? a : b);
        }
        List<Long> before = longs(m.before()), after = longs(m.after());
        if (before.size() != after.size()) return null;
        for (int i = 0; i < before.size(); i++) {
            if (!before.get(i).equals(after.get(i))) {
                long lo = Math.min(before.get(i), after.get(i)), hi = Math.max(before.get(i), after.get(i));
                return rangeSentence(String.valueOf(lo), String.valueOf(hi));
            }
        }
        return null;
    }

    private static final String WEEKEND_MARK = "getDayOfWeek().getValue()";
    private static final Pattern WEEKDAY_WORDS = Pattern.compile("금요일|토요일|일요일|주말|영업일");
    private static final Pattern PLUS_ONE_DAY = Pattern.compile("([A-Za-z_]\\w*(?:\\([^()]*\\))?(?:\\.[A-Za-z_]\\w*(?:\\([^()]*\\))?)*)\\.plusDays\\(1\\)");

    static boolean isWeekendSkip(Mutant m) {
        return m.after().contains(WEEKEND_MARK) && !m.before().contains(WEEKEND_MARK);
    }

    /**
     * 13차 검토 souvenir: 날짜를 하루 옮기는 새 줄(`x.plusDays(1)`)을 금요일에는 3일, 토요일에는 2일 옮기는 줄(다음 영업일)로 바꾼 변형.
     * 자료에 요일 말(금요일, 주말, 영업일)이 있을 때만 만든다(자료가 말하지 않은 요일은 사례에 쓸 수 없다)
     */
    private static void weekendSkips(FileDraft f, String[] lines, int i, String text, List<Mutant> out) {
        if (!WEEKDAY_WORDS.matcher(text == null ? "" : text).find()) return;
        String line = lines[i];
        Matcher p = PLUS_ONE_DAY.matcher(line);
        while (p.find()) {
            String x = p.group(1);
            String dow = x + "." + WEEKEND_MARK;
            String replaced = x + ".plusDays(" + dow + " == 5 ? 3 : " + dow + " == 6 ? 2 : 1)";
            out.add(replaced(f, lines, i, line.substring(0, p.start()) + replaced + line.substring(p.end())));
        }
    }

    private static String rangeSentence(String lo, String hi) {
        return "이 변형은 " + lo + " 이상 " + hi + " 미만인 값(" + lo + " 정각 값 포함)을 입력에 정확히 쓰는 사례가 있어야 죽습니다. " + hi + " 정각 값만 쓰면 원래 코드와 변형이 같은 결과를 냅니다.";
    }

    private static List<Long> longs(String line) {
        List<Long> out = new ArrayList<>();
        Matcher n = NUMBER.matcher(line);
        while (n.find()) {
            String digits = n.group(1).replace("_", "");
            if (digits.length() <= 15) out.add(Long.parseLong(digits));
        }
        return out;
    }

    /** 한 번에 돌리는 변형 수(실행기 부담) */
    static final int MAX_MUTANTS = 10;

    private static final Pattern BOUNDARY_WORDS = Pattern.compile("이상|초과|이하|미만|이후|이전|이내|정각|부터|까지|넘는|넘으면|못 미치");
    private static final Pattern OPERATOR = Pattern.compile("(?<=[\\w)\\]])\\s(>=|<=|>|<)\\s(?=[\\w(\\-+!])");
    private static final Pattern ZERO_RHS = Pattern.compile("^0(?:\\.0+)?[lLfFdD]?(?![\\w.])");
    private static final Pattern TIME_CALL = Pattern.compile("LocalTime\\.of\\((\\d{1,2}),\\s*(\\d{1,2})\\)");
    private static final Pattern NUMBER = Pattern.compile("(?<![\\w.])(\\d[\\d_]{1,})(?![\\w.])");
    private static final Pattern COMPARE_CALL = Pattern.compile("([A-Za-z_]\\w*(?:\\([^()]*\\))?(?:\\.[A-Za-z_]\\w*(?:\\([^()]*\\))?)*)\\.(isAfter|isBefore)\\(");

    private BoundaryMutantService() {}

    /**
     * start: 시작 코드 파일, solution: 정답 파일, text: 설명과 업무 자료 전체(경계 말과 상수의 근거). 바꿀 줄이 없으면 빈 목록
     */
    static List<Mutant> mutants(List<FileDraft> start, List<FileDraft> solution, String text) {
        boolean boundaryWords = BOUNDARY_WORDS.matcher(text == null ? "" : text).find();
        Set<String> mentioned = OutputQualityService.numbers(text);
        Set<String> mentionedTimes = times(text);
        List<Mutant> operators = new ArrayList<>(), constants = new ArrayList<>(), weekends = new ArrayList<>();
        for (FileDraft f : nz(solution)) {
            if (f == null || f.path() == null || f.content() == null || !f.path().endsWith(".java")) continue;
            Set<String> before = startLines(start, f.path());
            String[] lines = f.content().split("\n", -1);
            for (int i = 0; i < lines.length; i++) {
                String line = lines[i];
                if (!candidate(line) || before.contains(line.strip())) continue;
                boolean hasCompare = hasComparison(line);
                if (boundaryWords) operators(f, lines, i, operators);
                if (hasCompare) constants(f, lines, i, mentioned, mentionedTimes, constants);
                weekendSkips(f, lines, i, text, weekends);
            }
        }
        List<Mutant> out = new ArrayList<>(operators);
        out.addAll(constants);
        out.addAll(weekends);
        return out.size() > MAX_MUTANTS ? out.subList(0, MAX_MUTANTS) : out;
    }

    private static Set<String> startLines(List<FileDraft> start, String path) {
        Set<String> out = new HashSet<>();
        for (FileDraft f : nz(start)) if (f != null && path.equals(f.path()) && f.content() != null) for (String l : f.content().split("\n")) out.add(l.strip());
        return out;
    }

    /** 반복문, 주석, 크기 비교는 경계 함정이 아니라 변형하지 않는다 */
    private static boolean candidate(String line) {
        String s = line.strip();
        if (s.isEmpty() || s.startsWith("//") || s.startsWith("*") || s.startsWith("/*")) return false;
        if (s.startsWith("for ") || s.startsWith("for(") || s.startsWith("while ") || s.startsWith("while(")) return false;
        return !s.contains(".size()") && !s.contains(".length") && !s.contains(".isEmpty()");
    }

    private static boolean hasComparison(String line) {
        return OPERATOR.matcher(line).find() || COMPARE_CALL.matcher(line).find();
    }

    private static final Pattern MIN_MAX = Pattern.compile("(\\w+(?:\\(\\))?)\\s*(?:>=|<=|>|<)\\s*(\\w+(?:\\(\\))?)\\s*\\?\\s*(\\w+(?:\\(\\))?)\\s*:\\s*(\\w+(?:\\(\\))?)");
    /**
     * 메서드 호출 꼴 큰 쪽, 작은 쪽 고르기: `a.isAfter(b) ? a : b`, `!a.isBefore(b) ? a : b`, `a.compareTo(b) > 0 ? a : b`.
     * 두 값이 같으면 어느 쪽을 골라도 같은 값이라 경계 변형이 동치다(Math.max, Math.min 은 비교 연산자가 없어 변형이 생기지 않는다)
     */
    private static final Pattern MIN_MAX_CALL = Pattern.compile("([\\w.]+(?:\\(\\))?)\\.(?:isAfter|isBefore|compareTo)\\(\\s*([\\w.]+(?:\\(\\))?)\\s*\\)\\s*(?:(?:>=|<=|>|<)\\s*0\\s*)?\\?\\s*([\\w.]+(?:\\(\\))?)\\s*:\\s*([\\w.]+(?:\\(\\))?)");
    private static final Pattern METHOD_DECL = Pattern.compile("^\\s*(?:(?:public|private|protected|static|final|synchronized)\\s+)*[\\w<>\\[\\],.? ]+\\s+(\\w+)\\s*\\([^;]*\\{\\s*$");

    /**
     * 같을 때 결과가 같은 줄(동치 변형만 나오는 줄): 두 값을 맞바꾸는 방어 코드(`if (a.isAfter(b)) { tmp = a; a = b; b = tmp; }`)와
     * 큰 쪽이나 작은 쪽을 고르는 삼항식(`a > b ? a : b`). 경계 연산자를 바꿔도 어떤 입력도 못 가른다(10차 검토 pickup)
     */
    static boolean equivalentWhenEqual(String[] lines, int i) {
        String line = lines[i];
        Matcher mm = MIN_MAX.matcher(line);
        while (mm.find()) {
            Set<String> pair = Set.of(mm.group(1), mm.group(2));
            if (pair.size() == 2 && Set.of(mm.group(3), mm.group(4)).equals(pair)) return true;
        }
        Matcher tc = MIN_MAX_CALL.matcher(line);
        while (tc.find()) {
            Set<String> pair = Set.of(tc.group(1), tc.group(2));
            if (pair.size() == 2 && Set.of(tc.group(3), tc.group(4)).equals(pair)) return true;
        }
        Matcher c = COMPARE_CALL.matcher(line);
        if (!c.find()) return false;
        int close = closing(line, c.end() - 1);
        if (close < 0) return false;
        String left = c.group(1), right = line.substring(c.end(), close).strip();
        if (!left.matches("\\w+") || !right.matches("\\w+")) return false;
        Pattern assignLeft = Pattern.compile("\\b" + Pattern.quote(left) + "\\s*=[^=]"), assignRight = Pattern.compile("\\b" + Pattern.quote(right) + "\\s*=[^=]");
        boolean l = false, r = false;
        for (int k = i + 1; k < Math.min(lines.length, i + 6); k++) {
            l |= assignLeft.matcher(lines[k]).find();
            r |= assignRight.matcher(lines[k]).find();
            if (lines[k].contains("}")) break;
        }
        return l && r;
    }

    /** i 줄을 품은 메서드 이름(못 찾으면 빈 문자열) */
    static String methodOf(String[] lines, int i) {
        for (int k = i; k >= 0; k--) {
            Matcher d = METHOD_DECL.matcher(lines[k]);
            if (d.find() && !Set.of("if", "for", "while", "switch", "catch", "return", "new").contains(d.group(1))) return d.group(1);
        }
        return "";
    }

    /** 정답 파일들에서 method 를 (한 단계씩 거슬러) 부르는 메서드 이름 집합: method 자신도 든다 */
    static Set<String> callers(List<FileDraft> solution, String method) {
        Set<String> out = new HashSet<>();
        if (method == null || method.isEmpty()) return out;
        out.add(method);
        for (int round = 0; round < 4; round++) {
            Set<String> add = new HashSet<>();
            for (FileDraft f : nz(solution)) {
                if (f == null || f.content() == null) continue;
                String[] lines = f.content().split("\n", -1);
                for (int k = 0; k < lines.length; k++) {
                    for (String name : out) {
                        if (lines[k].contains(name + "(") && !METHOD_DECL.matcher(lines[k]).find()) {
                            String owner = methodOf(lines, k);
                            if (!owner.isEmpty()) add.add(owner);
                        }
                    }
                }
            }
            if (!out.addAll(add)) break;
        }
        return out;
    }

    /**
     * 정답이 바꾼 줄의 비교 상수(설명·자료에 나온 값): 사례 단계 프롬프트의 금지 값 목록에서 빼야 하는 경계 값.
     * 숫자와 "17:20" 꼴 시각을 낸다
     */
    static Set<String> thresholds(List<FileDraft> start, List<FileDraft> solution, String text) {
        Set<String> mentioned = OutputQualityService.numbers(text);
        Set<String> mentionedTimes = times(text);
        Set<String> out = new HashSet<>();
        for (FileDraft f : nz(solution)) {
            if (f == null || f.path() == null || f.content() == null || !f.path().endsWith(".java")) continue;
            Set<String> before = startLines(start, f.path());
            String[] all = f.content().split("\n", -1);
            for (int i = 0; i < all.length; i++) {
                String line = all[i];
                if (!candidate(line) || before.contains(line.strip()) || !hasComparison(line)) continue;
                for (NamedConstant c : namedConstants(all, i)) { // 이름 붙은 상수와 비교하면 그 상수 값과 이웃 값이 경계 값이다
                    if (!mentioned.contains(String.valueOf(c.value()))) continue;
                    out.add(String.valueOf(c.value()));
                    for (long d : new long[] {-1, 1}) if (mentioned.contains(String.valueOf(c.value() + d))) out.add(String.valueOf(c.value() + d));
                }
                Matcher t = TIME_CALL.matcher(line);
                while (t.find()) {
                    String key = Integer.parseInt(t.group(1)) + ":" + String.format("%02d", Integer.parseInt(t.group(2)));
                    if (mentionedTimes.contains(key)) out.add(key);
                    int h = Integer.parseInt(t.group(1)), min = Integer.parseInt(t.group(2));
                    for (int d : new int[] {-1, 1}) { // 변형이 쓰는 이웃 분
                        String near = h + ":" + String.format("%02d", min + d);
                        if (min + d >= 0 && min + d <= 59 && mentionedTimes.contains(near)) out.add(near);
                    }
                }
                if (TIME_CALL.matcher(line).find()) continue;
                Matcher n = NUMBER.matcher(line);
                while (n.find()) {
                    String digits = n.group(1).replace("_", "").replaceFirst("^0+(?=\\d)", "");
                    if (!mentioned.contains(digits) || digits.length() > 15) continue;
                    out.add(digits);
                    long v = Long.parseLong(digits);
                    for (long d : new long[] {-1, 1}) { // 변형이 쓰는 이웃 상수(자료가 그 값을 말할 때만)
                        if (mentioned.contains(String.valueOf(v + d))) out.add(String.valueOf(v + d));
                    }
                }
            }
        }
        return out;
    }

    private static void operators(FileDraft f, String[] lines, int i, List<Mutant> out) {
        if (equivalentWhenEqual(lines, i)) return;
        String line = lines[i];
        Matcher m = OPERATOR.matcher(line);
        while (m.find()) {
            String rest = line.substring(m.end()).strip();
            if (ZERO_RHS.matcher(rest).find() && !line.contains("compareTo")) continue;
            String op = m.group(1);
            String flipped = switch (op) {
                case ">=" -> ">";
                case ">" -> ">=";
                case "<=" -> "<";
                default -> "<=";
            };
            out.add(replaced(f, lines, i, line.substring(0, m.start(1)) + flipped + line.substring(m.end(1))));
        }
        Matcher c = COMPARE_CALL.matcher(line);
        while (c.find()) {
            int close = closing(line, c.end() - 1);
            if (close < 0) continue;
            String args = line.substring(c.end(), close);
            String other = "isAfter".equals(c.group(2)) ? "isBefore" : "isAfter";
            String mutated = line.substring(0, c.start()) + "!" + c.group(1) + "." + other + "(" + args + ")" + line.substring(close + 1);
            out.add(replaced(f, lines, i, mutated));
        }
    }

    private static void constants(FileDraft f, String[] lines, int i, Set<String> mentioned, Set<String> mentionedTimes, List<Mutant> out) {
        String line = lines[i];
        namedConstantMutants(f, lines, i, mentioned, out);
        Matcher t = TIME_CALL.matcher(line);
        while (t.find()) {
            int h = Integer.parseInt(t.group(1)), min = Integer.parseInt(t.group(2));
            if (!mentionedTimes.contains(String.format("%d:%02d", h, min))) continue;
            for (int d : new int[] {-1, 1}) {
                int nm = min + d;
                if (nm < 0 || nm > 59) continue;
                out.add(replaced(f, lines, i, line.substring(0, t.start()) + "LocalTime.of(" + h + ", " + nm + ")" + line.substring(t.end())));
            }
        }
        if (TIME_CALL.matcher(line).find()) return; // 시각 호출 속 숫자는 위에서 분 단위로만 옮긴다
        Matcher n = NUMBER.matcher(line);
        while (n.find()) {
            String digits = n.group(1).replace("_", "");
            if (!mentioned.contains(digits.replaceFirst("^0+(?=\\d)", "")) || digits.length() > 15) continue;
            long v = Long.parseLong(digits);
            for (long d : new long[] {-1, 1}) {
                out.add(replaced(f, lines, i, line.substring(0, n.start(1)) + (v + d) + line.substring(n.end(1))));
            }
        }
    }

    private static final Pattern IDENT = Pattern.compile("(?<![\\w.\"])([A-Za-z_]\\w*)(?![\\w(\"])");

    /** 이름 붙은 상수 선언의 숫자: 줄 번호와 숫자 위치(12차 검토 booth: `usageHours > LONG_USE_HOURS`) */
    private record NamedConstant(int line, int start, int end, long value) {}

    /**
     * 비교 줄 i 가 쓰는 식별자 중 같은 파일에 `static final 타입 이름 = 숫자;` 선언이 있는 것의 선언 줄 정보.
     * 반복문, 크기 비교 줄은 부르는 쪽(candidate)이 이미 뺐다
     */
    private static List<NamedConstant> namedConstants(String[] lines, int i) {
        List<NamedConstant> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        Matcher id = IDENT.matcher(lines[i]);
        while (id.find()) {
            String name = id.group(1);
            if (!seen.add(name)) continue;
            Pattern decl = Pattern.compile("\\bstatic\\s+final\\s+[\\w<>]+\\s+" + Pattern.quote(name) + "\\s*=\\s*(\\d[\\d_]*)[lL]?\\s*;");
            for (int k = 0; k < lines.length; k++) {
                Matcher d = decl.matcher(lines[k]);
                if (!d.find()) continue;
                String digits = d.group(1).replace("_", "");
                if (digits.length() <= 15) out.add(new NamedConstant(k, d.start(1), d.end(1), Long.parseLong(digits)));
                break;
            }
        }
        return out;
    }

    private static void namedConstantMutants(FileDraft f, String[] lines, int i, Set<String> mentioned, List<Mutant> out) {
        for (NamedConstant c : namedConstants(lines, i)) {
            if (!mentioned.contains(String.valueOf(c.value()))) continue;
            for (long d : new long[] {-1, 1}) {
                String decl = lines[c.line()];
                Mutant m = replaced(f, lines, c.line(), decl.substring(0, c.start()) + (c.value() + d) + decl.substring(c.end()));
                if (out.stream().noneMatch(x -> x.path().equals(m.path()) && x.after().equals(m.after()))) out.add(m);
            }
        }
    }

    private static Mutant replaced(FileDraft f, String[] lines, int i, String newLine) {
        String[] copy = lines.clone();
        copy[i] = newLine;
        return new Mutant(f.path(), lines[i], newLine, String.join("\n", copy), methodOf(lines, i));
    }

    /** open 위치의 여는 괄호에 맞는 닫는 괄호 위치(없으면 -1) */
    private static int closing(String s, int open) {
        int depth = 0;
        for (int k = open; k < s.length(); k++) {
            if (s.charAt(k) == '(') depth++;
            else if (s.charAt(k) == ')' && --depth == 0) return k;
        }
        return -1;
    }

    /** 글 속 시각 "17:20" 꼴(앞의 0을 뗀 시 + 두 자리 분) */
    private static Set<String> times(String text) {
        Set<String> out = new HashSet<>();
        Matcher m = Pattern.compile("(?<!\\d)(\\d{1,2}):(\\d{2})(?!\\d)").matcher(text == null ? "" : text);
        while (m.find()) out.add(Integer.parseInt(m.group(1)) + ":" + m.group(2));
        Matcher k = Pattern.compile("(?<!\\d)(\\d{1,2})시\\s*(\\d{1,2})분").matcher(text == null ? "" : text); // "18시 00분" 꼴
        while (k.find()) out.add(Integer.parseInt(k.group(1)) + ":" + String.format("%02d", Integer.parseInt(k.group(2))));
        return out;
    }
}
