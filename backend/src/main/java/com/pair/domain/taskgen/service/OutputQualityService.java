package com.pair.domain.taskgen.service;

import com.pair.domain.taskgen.dto.BlueprintDto;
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
    private static final String SUFFIX_SEQ = SINGLE_SEQ + "일삼오육칠팔구십둘셋넷";
    /** 한자음 숫자가 둘 이상 이어진 번호 낱말(칠구일번, 팔일번, 팔이번). "이번"처럼 숫자 한 글자인 낱말은 걸리지 않는다 */
    private static final Pattern NUMERAL_ID = Pattern.compile("[일이삼사오육칠팔구영공]{2,}번");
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
                // 거꾸로: 문장이 보이는 값(세 개 이상)이 모두 입력에 들어 있고 같은 순서면, 이름만 바꾸고 명령을 더한 같은 시연이다
                if (sameSequence(c.input(), s)) {
                    found.add(c.name() + " 의 입력이 \"" + clip(s) + "\" 의 값을 같은 순서로 모두 되풀이함(명령·이름만 다름)");
                    break;
                }
            }
        }
        if (found.isEmpty()) return new GenCheckResultDto(CASE_OVERLAP, true, "숨은 필수 사례의 입력 값이 설명·NOTES 의 시연 문장과 겹치지 않습니다.");
        return new GenCheckResultDto(CASE_OVERLAP, false, String.join(" / ", found)
                + ". 숨은 사례는 응시자가 읽은 시연을 되풀이하면 안 됩니다. 같은 규칙을 시험하되 입력 값(숫자·날짜·이름)을 모두 다른 값으로 바꿔 다시 쓰세요");
    }

    /** 글의 두 자리 이상 수 순서(쉼표 뺌, 날짜는 월·일)가 세 개 이상이고 입력의 수 순서에 (사이를 건너뛰며) 그대로 들어 있는가 */
    static boolean sameSequence(String input, String sentence) {
        List<String> want = numberSequence(sentence);
        if (want.size() < 3) return false;
        List<String> have = numberSequence(input);
        int at = 0;
        for (String v : have) if (at < want.size() && v.equals(want.get(at))) at++;
        return at == want.size();
    }

    private static List<String> numberSequence(String text) {
        String s = DATE.matcher(text == null ? "" : text).replaceAll(" $2 $3 ");
        List<String> out = new ArrayList<>();
        Matcher m = NUMBER.matcher(s);
        while (m.find()) {
            if (m.end() < s.length() && s.charAt(m.end()) == '년') continue;
            String v = m.group().replace(",", "").replaceFirst("^0+(?=\\d)", "");
            if (v.length() >= 2) out.add(v);
        }
        return out;
    }

    private static List<String> joined(List<String> description, String notes) {
        List<String> out = new ArrayList<>(description == null ? List.of() : description);
        if (notes != null) out.add(notes);
        return out;
    }

    // ---- 설명의 시연 개수와 결함 경계 값 ----

    static final String DEMO_CHECK = "설명 시연이 1개 이하이고 경계 값이 없음";
    /** 설명에 둘 수 있는 숫자 시연(사실 문장이 아닌, 두 자리 이상 수가 둘 이상인 문장)의 최대 개수(Q7) */
    static final int MAX_DEMOS = 1;
    private static final Pattern CLOCK = Pattern.compile("\\b\\d{1,2}:\\d{2}\\b");
    private static final Pattern STAMP = Pattern.compile("\\d{4}-\\d{2}-\\d{2}(?:T\\d{2}:\\d{2})?");

    /**
     * Q7·M5: 설명(사실 문장 제외)에 숫자 시연이 2개 이상이면 걸고, 숨은 결함 사례(required 중 결함을 겨누는 것과 optional)의 입력에 쓴 시각·날짜가 설명(사실 문장 제외)에 있으면
     * 경계 값을 설명이 알려 주는 것이니 건다. 걸리면 작성 단계만 다시 한다
     */
    static GenCheckResultDto demos(List<OutputCaseDto> cases, List<String> description, List<BlueprintDto.Fact> facts) {
        Set<String> factKeys = new LinkedHashSet<>();
        if (facts != null) facts.forEach(f -> factKeys.add(GenTextService.norm(f.text())));
        List<String> own = new ArrayList<>();
        for (String block : description == null ? List.<String>of() : description) {
            for (String line : block.split("\\R")) {
                for (String sentence : line.split("(?<=[.!?。])\\s+")) {
                    String key = GenTextService.norm(sentence);
                    if (key.isEmpty() || factKeys.stream().anyMatch(k -> key.contains(k) || (key.length() >= 10 && k.contains(key)))) continue;
                    own.add(sentence.strip());
                }
            }
        }
        List<String> problems = new ArrayList<>();
        List<String> demos = own.stream().filter(s -> numbers(s).stream().filter(v -> v.length() >= 2).count() >= 2).toList();
        if (demos.size() > MAX_DEMOS) problems.add("설명에 숫자 시연 문장이 " + demos.size() + "개입니다(1개 이하): " + demos.stream().map(OutputQualityService::clip).toList());
        Set<String> boundary = new LinkedHashSet<>();
        for (OutputCaseDto c : cases) {
            if (c.name() == null || c.input() == null || c.sample()) continue;
            if (c.name().startsWith(OutputCaseDto.REQUIRED) && !c.targetsFlaw()) continue;
            Matcher t = CLOCK.matcher(c.input());
            while (t.find()) boundary.add(t.group());
            Matcher d = STAMP.matcher(c.input());
            while (d.find()) boundary.add(d.group());
        }
        for (String b : boundary) {
            String hit = own.stream().filter(s -> s.contains(b)).findFirst().orElse(null);
            if (hit != null) problems.add("결함 사례가 쓰는 값 " + b + " 이 설명에 있습니다: \"" + clip(hit) + "\"");
        }
        if (problems.isEmpty()) return new GenCheckResultDto(DEMO_CHECK, true, "설명의 숫자 시연이 " + demos.size() + "개이고 결함 사례의 시각·날짜가 설명에 없습니다.");
        return new GenCheckResultDto(DEMO_CHECK, false, String.join(" / ", problems)
                + ". 설명은 숫자 시연을 하나 이하로 하고, 결함이 갈리는 경계(시각·날짜)는 자료의 기록에만 두고 설명에는 쓰지 마세요");
    }

    static final String ARTIFACT_DEMO_CHECK = "업무 자료의 새 기능 결과 시연(설명과 합쳐 1개 이하)";

    /**
     * Q7(경고만): 설명과 업무 자료를 합쳐 새 기능의 결과를 직접 보여 주는 시연이 1개 이하인가. 설계도의 사실 문장(숨은 사례 근거와 결함 근거)은 시연이 아니라 세지 않는다.
     * 어림: 사실이 아닌 문장 가운데 사례 하나의 입력 값(두 자리 이상 수) 하나 이상과 그 사례의 기대 출력 값 하나 이상을 함께 가진 문장을 시연으로 센다
     */
    static GenCheckResultDto artifactDemos(List<OutputCaseDto> cases, List<String> description, String artifactText, List<BlueprintDto.Fact> facts) {
        Set<String> factKeys = new LinkedHashSet<>();
        if (facts != null) facts.forEach(f -> factKeys.add(GenTextService.norm(f.text())));
        List<String> sentences = new ArrayList<>();
        for (String block : joined(description, artifactText)) {
            for (String line : block.split("\\R")) {
                for (String sentence : line.split("(?<=[.!?。])\\s+")) {
                    String key = GenTextService.norm(sentence);
                    if (key.isEmpty() || factKeys.stream().anyMatch(k -> key.contains(k) || (key.length() >= 10 && k.contains(key)))) continue;
                    sentences.add(sentence.strip());
                }
            }
        }
        List<String> demos = new ArrayList<>();
        for (String s : sentences) {
            Set<String> have = numbers(s);
            for (OutputCaseDto c : cases) {
                if (c.input() == null || c.expected() == null) continue;
                Set<String> in = new LinkedHashSet<>(numbers(c.input()));
                Set<String> out = new LinkedHashSet<>(numbers(c.expected()));
                in.removeIf(v -> v.length() < 2);
                out.removeIf(v -> v.length() < 2 || in.contains(v));
                if (have.stream().anyMatch(in::contains) && have.stream().anyMatch(out::contains)) {
                    demos.add(clip(s));
                    break;
                }
            }
        }
        if (demos.size() <= MAX_DEMOS) return new GenCheckResultDto(ARTIFACT_DEMO_CHECK, true, "설명과 업무 자료의 새 기능 결과 시연이 " + demos.size() + "개입니다.", GenCheckResultDto.WARN);
        return new GenCheckResultDto(ARTIFACT_DEMO_CHECK, false, "설명과 업무 자료에 사례의 입력과 기대 출력 값을 함께 보여 주는 문장이 " + demos.size() + "개입니다(1개 이하): " + demos
                + ". 새 기능 결과를 직접 주는 문장은 줄이고 근거 기록으로 바꾸세요", GenCheckResultDto.WARN);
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

    /** 차례를 이루는 글자 줄(가나다 차례 둘, 한자음 숫자). 이름 끝글자가 같은 줄에서 이웃해야 차례 이름으로 본다 */
    private static final List<String> SEQUENCES = List.of(SINGLE_SEQ.substring(0, 14), SINGLE_SEQ.substring(14), "일삼오육칠팔구십", "둘셋넷");
    /** 같은 줄에서 이 거리(칸) 안의 두 글자만 차례로 본다(문의가·문의하, 신청자·신청서처럼 줄 안에서 먼 글자는 낱말 어미일 뿐) */
    private static final int SEQUENCE_GAP = 2;

    /** 글에서 같은 이름(두 글자 이상)에 이웃한 가나다·한자음 숫자 끝글자만 붙은 낱말 묶음(회원칠, 회원팔). 낱말 어미(문의가, 문의하)는 이웃하지 않아 걸리지 않는다 */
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
            for (char c : suffixes) if (hasNeighbour(c, suffixes)) bad.add(prefix + c);
        });
        Matcher numeral = NUMERAL_ID.matcher(text == null ? "" : text);
        while (numeral.find()) if (!bad.contains(numeral.group())) bad.add(numeral.group());
        return bad;
    }

    private static boolean hasNeighbour(char c, Set<Character> suffixes) {
        for (String seq : SEQUENCES) {
            int i = seq.indexOf(c);
            if (i < 0) continue;
            for (char o : suffixes) {
                int j = seq.indexOf(o);
                if (o != c && j >= 0 && Math.abs(i - j) <= SEQUENCE_GAP) return true;
            }
        }
        return false;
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
