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
    record Mutant(String path, String before, String after, String content) {
        String describe() {
            return "`" + before.strip() + "` 를 `" + after.strip() + "` 로";
        }
    }

    static final String CHECK = "숨은 필수 사례가 경계 변형을 가름";

    /** 사례 다시 쓰기 피드백. change 는 Mutant.describe() */
    static String feedback(Mutant m) {
        return "정답의 " + m.path() + " 에서 " + m.describe() + " 바꾼 오답이 숨은 필수 사례를 모두 통과합니다(경계 정각 값을 확인하는 필수 사례가 없음). "
                + "이 사례를 같은 규칙을 시험하되, 그 줄이 비교하는 값과 정확히 같은 입력(마감 시각 정각, 기준 금액과 같은 금액)을 쓰도록 다시 쓰세요. "
                + "그 값의 어느 쪽인지 자료가 정하는 값만 쓰고, 설명이나 자료의 시연과 같은 값은 피하세요";
    }

    /** 한 번에 돌리는 변형 수(실행기 부담) */
    static final int MAX_MUTANTS = 10;

    private static final Pattern BOUNDARY_WORDS = Pattern.compile("이상|초과|이하|미만|이후|이전|이내|정각|부터|까지|넘는|넘으면|못 미치");
    private static final Pattern OPERATOR = Pattern.compile("(?<=[\\w)\\]])\\s(>=|<=|>|<)\\s(?=[\\w(\\-+!])");
    private static final Pattern ZERO_RHS = Pattern.compile("^0(?![\\w.])");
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
        List<Mutant> operators = new ArrayList<>(), constants = new ArrayList<>();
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
            }
        }
        List<Mutant> out = new ArrayList<>(operators);
        out.addAll(constants);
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

    private static void operators(FileDraft f, String[] lines, int i, List<Mutant> out) {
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

    private static Mutant replaced(FileDraft f, String[] lines, int i, String newLine) {
        String[] copy = lines.clone();
        copy[i] = newLine;
        return new Mutant(f.path(), lines[i], newLine, String.join("\n", copy));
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
        return out;
    }
}
