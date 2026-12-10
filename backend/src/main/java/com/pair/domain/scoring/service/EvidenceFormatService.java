package com.pair.domain.scoring.service;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 판정 근거(evidence) 표기를 세 가지로 통일한다.
 * <ul>
 *   <li>대화 턴: {@code #T05}</li>
 *   <li>후속 질문: {@code 후속 Q1} (문항 점수의 Q01 과 헷갈리지 않게 "후속"을 붙임)</li>
 *   <li>파일: 파일 이름 또는 경로 그대로</li>
 * </ul>
 * 이벤트 요약을 그대로 옮긴 근거({@code run passed=3 failed=0}, {@code save X.java})는 한글로 풀어 쓴다.
 * 채점 모델이 프롬프트를 어겨도 저장 전에 이 클래스로 한 번 더 맞춘다.
 */
public final class EvidenceFormatService {

    private EvidenceFormatService() {
    }

    private static final Pattern CLOCK_PREFIX = Pattern.compile("^\\d{2}:\\d{2}:\\d{2}\\s+");
    private static final Pattern TURN = Pattern.compile("^(?:#\\s*)?(?:T|turn\\s*|턴\\s*)(\\d{1,4})$", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern TURN_IN_TEXT = Pattern.compile("#T(\\d{1,4})");
    private static final Pattern FOLLOW_UP = Pattern.compile("^(?:후속\\s*)?Q\\s*0*(\\d{1,2})$", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern RUN = Pattern.compile("^run(?:\\s+(.*))?$", Pattern.CASE_INSENSITIVE);
    private static final Pattern BUILD = Pattern.compile("^build(?:\\s+(.*))?$", Pattern.CASE_INSENSITIVE);
    private static final Pattern SAVE = Pattern.compile("^save\\s+(\\S+)(?:\\s*\\(\\d+자\\))?$", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern PASSED = Pattern.compile("passed=(\\d+)");
    private static final Pattern FAILED = Pattern.compile("failed=(\\d+)");
    private static final Pattern COMPILED = Pattern.compile("compiled=(true|false)");

    /** 근거 목록을 통일된 표기로 바꾼다. 빈 항목은 빼고 같은 근거는 한 번만 둔다 */
    public static List<String> normalize(List<String> evidence) {
        if (evidence == null) return List.of();
        LinkedHashSet<String> out = new LinkedHashSet<>();
        for (String e : evidence) {
            String n = normalizeOne(e);
            if (!n.isEmpty()) out.add(n);
        }
        return new ArrayList<>(out);
    }

    static String normalizeOne(String raw) {
        if (raw == null) return "";
        String s = CLOCK_PREFIX.matcher(raw.strip()).replaceFirst("");
        if (s.isEmpty()) return "";
        Matcher m = TURN.matcher(s);
        if (m.matches()) return turn(m.group(1));
        m = FOLLOW_UP.matcher(s);
        if (m.matches()) return "후속 Q" + Integer.parseInt(m.group(1));
        m = TURN_IN_TEXT.matcher(s);
        if (m.find() && s.startsWith("aiEdit")) return turn(m.group(1));
        m = RUN.matcher(s);
        if (m.matches()) return run(rest(m));
        m = BUILD.matcher(s);
        if (m.matches()) return "빌드: " + (compiled(rest(m)) ? "컴파일 성공" : "컴파일 실패");
        m = SAVE.matcher(s);
        if (m.matches()) return m.group(1) + " 저장";
        return s;
    }

    private static String rest(Matcher m) {
        return m.group(1) == null ? "" : m.group(1);
    }

    private static String turn(String digits) {
        int n = Integer.parseInt(digits);
        return "#T" + (n < 10 ? "0" + n : String.valueOf(n));
    }

    private static boolean compiled(String rest) {
        Matcher c = COMPILED.matcher(rest);
        return !c.find() || "true".equals(c.group(1));
    }

    /** "실행: 공개 3개 통과", 실패가 있으면 "실행: 공개 3개 통과, 1개 실패", 컴파일하지 못했으면 "실행: 컴파일 실패" */
    private static String run(String rest) {
        if (!compiled(rest)) return "실행: 컴파일 실패";
        Matcher p = PASSED.matcher(rest);
        Matcher f = FAILED.matcher(rest);
        int passed = p.find() ? Integer.parseInt(p.group(1)) : 0;
        int failed = f.find() ? Integer.parseInt(f.group(1)) : 0;
        return "실행: 공개 " + passed + "개 통과" + (failed > 0 ? ", " + failed + "개 실패" : "");
    }
}
