package com.pair.domain.taskgen.service;

import com.pair.domain.taskgen.dto.DevDraftDto.FileDraft;
import com.pair.domain.taskgen.dto.GenCheckResultDto;
import com.pair.domain.taskgen.dto.OutputCaseDto;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 출력 비교형 개발 과제의 글자·줄 수준 품질 검사(좋은_과제_기준.md Q7·Q8·6장). 모델을 부르지 않고 글과 사례 입력만 본다.
 * - Q7: 숨은 필수 사례의 입력 값이 설명·NOTES 의 시연 문장과 같으면 걸고, 사례 단계만 다시 만든다
 * - Q8: 응시자에게 보이는 ID 가 한 글자 한글(가, 나)이나 가나다·한자음 숫자 차례(접수가, 회원칠)이면 걸린다
 * - 6장: 정답이 시작 코드의 줄 절반 이상을 바꾸면(시작 코드를 일부러 부풀렸다는 뜻) 경고한다
 */
final class OutputQualityService {

    static final String CASE_OVERLAP = "숨은 사례가 설명·NOTES 시연과 다름";
    static final String ID_CASE_CHECK = "사례 입력의 ID가 현실적임";
    static final String ID_TEXT_CHECK = "글의 ID가 현실적임";
    static final String REWRITE_CHECK = "정답이 시작 코드를 갈아엎지 않음";
    /** 정답이 바꾸는 시작 코드 줄의 비율이 이 값 이상이면 경고 */
    static final double REWRITE_WARN_RATIO = 0.5;

    /** 한 글자만으로 ID 처럼 쓰인 한글(가나다 차례) */
    private static final String SINGLE_SEQ = "가나다라마바사아자차카타파하거너더러머버서어저처커터퍼허";
    /** 이름 끝에 붙어 차례를 만드는 글자: 가나다 차례와 한자음 숫자(이는 조사와 겹쳐 뺀다) */
    private static final String SUFFIX_SEQ = SINGLE_SEQ + "일삼오육칠팔구십";
    private static final Pattern HANGUL = Pattern.compile("[가-힣]+");
    private static final Pattern DATE = Pattern.compile("(\\d{4})-(\\d{1,2})-(\\d{1,2})");
    private static final Pattern NUMBER = Pattern.compile("\\d+(?:,\\d{3})*");

    private OutputQualityService() {}

    // ---- 숨은 사례와 설명·NOTES 시연의 중복 ----

    /** 문자열의 값(숫자) 집합: 쉼표를 빼고 앞의 0을 떼며, 날짜(2026-06-02)는 월·일만, "2026년" 의 연도는 뺀다 */
    static Set<String> numbers(String text) {
        String s = DATE.matcher(text == null ? "" : text).replaceAll(" $2 $3 ");
        Set<String> out = new LinkedHashSet<>();
        Matcher m = NUMBER.matcher(s);
        while (m.find()) {
            if (m.end() < s.length() && s.charAt(m.end()) == '년') continue;
            String v = m.group().replace(",", "").replaceFirst("^0+(?=\\d)", "");
            out.add(v);
        }
        return out;
    }

    /**
     * required_ 사례의 입력 값이 설명이나 NOTES 의 한 문장(줄)에 모두 들어 있으면 그 사례를 낸다.
     * 두 자리 이상 수가 둘 이상일 때만 센다(작은 수와 수 하나는 규칙의 상수와 우연히 겹친다)
     */
    static GenCheckResultDto caseOverlap(List<OutputCaseDto> cases, List<String> description, String notes) {
        List<String> sentences = new ArrayList<>();
        for (String block : joined(description, notes)) {
            for (String line : block.split("\\R")) {
                for (String sentence : line.split("(?<=[.!?。])\\s+")) if (!sentence.isBlank()) sentences.add(sentence.strip());
            }
        }
        List<String> found = new ArrayList<>();
        for (OutputCaseDto c : cases) {
            if (c.name() == null || !c.name().startsWith(OutputCaseDto.REQUIRED) || c.input() == null) continue;
            // 한 자리 수(개수, 달·일)는 글에서 "두 대"처럼 한글로 쓰이므로 값 비교에서 뺀다
            Set<String> values = numbers(c.input()).stream().filter(v -> v.length() >= 2).collect(java.util.stream.Collectors.toCollection(LinkedHashSet::new));
            if (values.size() < 2) continue;
            for (String s : sentences) {
                if (numbers(s).containsAll(values)) {
                    found.add(c.name() + " 의 입력 값 " + values + " 이 \"" + clip(s) + "\" 와 같음");
                    break;
                }
            }
        }
        if (found.isEmpty()) return new GenCheckResultDto(CASE_OVERLAP, true, "숨은 필수 사례의 입력 값이 설명·NOTES 의 시연 문장과 겹치지 않습니다.");
        return new GenCheckResultDto(CASE_OVERLAP, false, String.join(" / ", found)
                + ". 숨은 사례는 응시자가 읽은 시연을 되풀이하면 안 됩니다. 같은 규칙을 시험하되 입력 값(숫자·날짜·이름)을 모두 다른 값으로 바꿔 다시 쓰세요");
    }

    private static List<String> joined(List<String> description, String notes) {
        List<String> out = new ArrayList<>(description == null ? List.of() : description);
        if (notes != null) out.add(notes);
        return out;
    }

    // ---- ID ----

    /** 사례 입력에서 현실적이지 않은 ID: 한 글자 한글(가, 나)과 같은 이름에 가나다·한자음 숫자만 달리 붙은 차례(접수가, 접수나) */
    static List<String> badIdsInInput(String input) {
        Set<String> bad = new LinkedHashSet<>();
        Matcher m = HANGUL.matcher(input == null ? "" : input);
        while (m.find()) if (m.group().length() == 1 && SINGLE_SEQ.contains(m.group())) bad.add(m.group());
        bad.addAll(badIdsInText(input));
        return new ArrayList<>(bad);
    }

    /** 글에서 같은 이름(두 글자 이상)에 서로 다른 가나다·한자음 숫자 끝글자만 붙은 낱말 묶음(회원칠, 회원팔) */
    static List<String> badIdsInText(String text) {
        Map<String, Set<Character>> bySuffix = new LinkedHashMap<>();
        Matcher m = HANGUL.matcher(text == null ? "" : text);
        while (m.find()) {
            String w = m.group();
            addSequenced(bySuffix, w);
            if (w.length() >= 4 && PARTICLES.indexOf(w.charAt(w.length() - 1)) >= 0) addSequenced(bySuffix, w.substring(0, w.length() - 1)); // 접수일과 → 접수일
        }
        List<String> bad = new ArrayList<>();
        bySuffix.forEach((prefix, suffixes) -> {
            if (suffixes.size() >= 2) suffixes.forEach(c -> bad.add(prefix + c));
        });
        return bad;
    }

    private static final String PARTICLES = "과와은는을를의도에만로";

    private static void addSequenced(Map<String, Set<Character>> bySuffix, String w) {
        if (w.length() < 3 || SUFFIX_SEQ.indexOf(w.charAt(w.length() - 1)) < 0) return;
        bySuffix.computeIfAbsent(w.substring(0, w.length() - 1), k -> new LinkedHashSet<>()).add(w.charAt(w.length() - 1));
    }

    static final String ID_FIX = "응시자에게 보이는 ID 는 R-1042, ORD-7781 같은 현실적인 번호 꼴(영문 약자-숫자)이나 실제 사람 이름으로 쓰세요(한 글자 한글이나 가·나·다, 일·이·삼 차례 이름은 금지)";

    static GenCheckResultDto idsInCases(List<OutputCaseDto> cases) {
        List<String> found = new ArrayList<>();
        for (OutputCaseDto c : cases) {
            List<String> bad = badIdsInInput(c.input());
            if (!bad.isEmpty()) found.add(c.name() + ": " + bad);
        }
        return found.isEmpty() ? new GenCheckResultDto(ID_CASE_CHECK, true, "사례 입력의 ID 가 한 글자 한글이나 차례 이름이 아닙니다.")
                : new GenCheckResultDto(ID_CASE_CHECK, false, "사례 입력에 어색한 ID 가 있습니다: " + String.join(" / ", found) + ". " + ID_FIX);
    }

    static GenCheckResultDto idsInText(String text) {
        List<String> bad = badIdsInText(text);
        return bad.isEmpty() ? new GenCheckResultDto(ID_TEXT_CHECK, true, "글에 차례 이름 ID 가 없습니다.")
                : new GenCheckResultDto(ID_TEXT_CHECK, false, "글에 차례 이름처럼 보이는 ID 가 있습니다: " + bad + ". " + ID_FIX);
    }

    // ---- 정답이 시작 코드를 갈아엎는 정도 ----

    /** 시작 코드 파일마다, 정답에 없는 줄(공백 뺀 비어 있지 않은 줄)의 합 / 시작 코드의 줄 수. 정답에 없는 파일은 그대로(바꾸지 않음)로 센다 */
    static double changedRatio(List<FileDraft> start, List<FileDraft> solution) {
        Map<String, String> sol = new HashMap<>();
        for (FileDraft f : solution) if (f != null && f.path() != null && f.content() != null) sol.put(f.path(), f.content());
        int total = 0;
        int removed = 0;
        for (FileDraft f : start) {
            if (f == null || f.content() == null) continue;
            List<String> lines = codeLines(f.content());
            total += lines.size();
            String other = sol.get(f.path());
            if (other == null) continue;
            Map<String, Integer> left = new HashMap<>();
            for (String l : codeLines(other)) left.merge(l, 1, Integer::sum);
            for (String l : lines) {
                Integer n = left.get(l);
                if (n == null || n == 0) removed++;
                else left.put(l, n - 1);
            }
        }
        return total == 0 ? 0 : removed / (double) total;
    }

    private static List<String> codeLines(String code) {
        return code.lines().map(String::strip).filter(l -> !l.isEmpty()).toList();
    }

    static GenCheckResultDto rewrite(List<FileDraft> start, List<FileDraft> solution) {
        double ratio = changedRatio(start, solution);
        int percent = (int) Math.round(ratio * 100);
        if (ratio >= REWRITE_WARN_RATIO) {
            return new GenCheckResultDto(REWRITE_CHECK, false, "정답이 시작 코드 줄의 " + percent + "%를 바꿉니다(기준 50% 미만). 시작 코드를 일부러 부풀려 정답이 갈아엎는 과제가 되었을 수 있습니다: "
                    + "규칙 하나를 record 나 중첩 클래스 여럿으로 감싸거나, 쓰지 않는 계산·캐시·평가 객체를 넣거나, 표준 날짜 API 대신 손으로 날짜를 계산하지 않았는지 보세요", GenCheckResultDto.WARN);
        }
        return new GenCheckResultDto(REWRITE_CHECK, true, "정답이 시작 코드 줄의 " + percent + "%를 바꿉니다(50% 미만).", GenCheckResultDto.WARN);
    }

    private static String clip(String s) {
        return s.length() > 80 ? s.substring(0, 80) + "…" : s;
    }
}
