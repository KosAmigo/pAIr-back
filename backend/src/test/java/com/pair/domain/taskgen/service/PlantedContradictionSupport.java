package com.pair.domain.taskgen.service;

import com.pair.domain.agent.dto.ReviewMaterialDto;
import com.pair.domain.taskgen.dto.BizDraftDto;
import com.pair.domain.taskgen.dto.DevDraftDto;
import com.pair.domain.taskgen.dto.ReviewResultDto.Violation;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 심은 모순 만들기(AI 호출 없음). 깨끗한 과제 한 개에서, 한 파일에 한 번만 나오고 다른 곳에도 적혀 있는 숫자나 날짜 하나를 코드로 바꾼 사본을 만든다.
 * 바꾼 값은 과제 어디에도 없던 값이라 그 글자가 검수의 지적에 들어 있으면 심은 모순을 찾은 것이다. 같은 입력과 번호면 항상 같은 사본이 나온다
 */
final class PlantedContradictionSupport {

    /** 값 앞뒤 경계. 후보를 고르는 규칙과 바꾸는 규칙이 같이 쓴다. 쉼표와 점은 숫자 사이에 끼어 있을 때만 값의 일부로 보고, 문장부호로 붙은 값은 인정한다 */
    private static final String BEFORE = "(?<![\\d-])(?<!\\d[,.])";
    private static final String AFTER = "(?!\\d|[,.]\\d|-\\d)";
    private static final Pattern DATE = Pattern.compile(BEFORE + "\\d{4}-\\d{2}-\\d{2}" + AFTER);
    private static final Pattern NUMBER = Pattern.compile(BEFORE + "(?:\\d{1,3}(?:,\\d{3})+|\\d+\\.\\d+|\\d{2,})" + AFTER);
    private static final Pattern YEAR = Pattern.compile("(19|20)\\d{2}");

    private PlantedContradictionSupport() {}

    /** path: 바꾼 파일, original: 원래 값, changed: 바꾼 값(과제 어디에도 없던 값), other: 같은 값이 적혀 있던 다른 파일 */
    record Spot(String path, String original, String changed, String other) {}

    record Planted(GateEvalSupport.Loaded loaded, Spot spot) {}

    /** PAIR_EVAL_MIX=1 이면 심는 모양을 섞는다(+3 만 쓰면 모양에 맞춘 판단이 점수를 부풀린다) */
    private static final boolean MIX = "1".equals(System.getenv("PAIR_EVAL_MIX"));

    /** variant 번째로 쓸 만한 값(0부터)을 바꾼다. 쓸 만한 값이 그만큼 없으면 비어 있다 */
    static Optional<Planted> plant(GateEvalSupport.Loaded base, int variant) {
        ReviewMaterialDto material = material(base);
        List<Candidate> candidates = candidates(material);
        int n = 0;
        for (Candidate c : candidates) {
            String changed = change(c.token(), MIX ? Math.floorMod(c.token().hashCode() + c.path().hashCode(), 3) : 0);
            if (changed == null || mentions(material, changed)) continue;
            GateEvalSupport.Loaded planted = replace(base, c.path(), c.token(), changed);
            // 실제로 바뀌지 않은 후보는 세지 않고 다음 후보로 넘어간다
            if (!mentions(material(planted), changed)) continue;
            if (n++ < variant) continue;
            return Optional.of(new Planted(planted, new Spot(c.path(), c.token(), changed, c.other())));
        }
        return Optional.empty();
    }

    /** 심은 값이 지적에 들어 있으면 적중 */
    static boolean hit(Spot spot, List<Violation> flags) {
        String want = GenTextService.norm(spot.changed());
        return flags.stream().anyMatch(f -> GenTextService.norm(f.quote()).contains(want));
    }

    static ReviewMaterialDto material(GateEvalSupport.Loaded l) {
        return l.dev() != null ? ReviewMaterialService.of(l.dev()) : ReviewMaterialService.of(l.biz(), l.bp());
    }

    private record Candidate(String path, String token, String other, int score) {}

    /** 바꿀 파일(응시자 자료)의 값 중 다른 파일에도 같은 뜻으로 적힌 것(또는 CSV 가 아닌 같은 파일에 두세 번 적힌 것). 과제 글(task/)에도 적힌 값을 먼저, 긴 값을 먼저 */
    private static List<Candidate> candidates(ReviewMaterialDto m) {
        List<Candidate> out = new ArrayList<>();
        for (String path : m.paths()) {
            if (path.startsWith("task/")) continue;
            String text = m.text(path);
            for (String token : tokens(text)) {
                int here = count(text, token);
                if (YEAR.matcher(token).matches() || here > 3 || (here > 1 && path.endsWith(".csv"))) continue;
                String other = null;
                int score = 0;
                for (String p : m.paths()) {
                    if (p.equals(path) || count(m.text(p), token) == 0 || !sameContext(token, text, 0, m.text(p), 0)) continue;
                    if (other == null || p.startsWith("task/")) other = p;
                    score += p.startsWith("task/") ? 2 : 1;
                }
                // 같은 파일 안에 같은 값이 둘 이상이면(CSV 제외) 첫 곳을 바꿔 둘째와 어긋나게 한다
                if (other == null && here > 1 && sameContext(token, text, 0, text, 1)) {
                    other = path;
                    score = 1;
                }
                if (other != null) out.add(new Candidate(path, token, other, score));
            }
        }
        out.sort(Comparator.comparingInt(Candidate::score).reversed().thenComparing(c -> -c.token().length()).thenComparing(Candidate::path).thenComparing(Candidate::token));
        return out;
    }

    /**
     * 짧은 숫자는 우연히 같을 수 있어, 두 곳에서 값 둘레의 글자(숫자 제외)가 두 글자 이상 이어서 겹칠 때만 같은 대상으로 본다.
     * 날짜, 쉼표 숫자, 네 자리 이상 숫자는 그대로 인정. 값이 여러 번 나오면 nth 번째 곳을 본다
     */
    private static boolean sameContext(String token, String a, int nthA, String b, int nthB) {
        if (token.contains(",") || token.contains("-") || token.matches("\\d{4,}")) return true;
        Set<String> ga = grams(around(a, token, nthA)), gb = grams(around(b, token, nthB));
        ga.retainAll(gb);
        return !ga.isEmpty();
    }

    private static String around(String text, String token, int nth) {
        Matcher m = exact(token).matcher(text);
        for (int i = 0; i <= nth; i++) if (!m.find()) return "";
        String ctx = text.substring(Math.max(0, m.start() - 10), m.start()) + " " + text.substring(m.end(), Math.min(text.length(), m.end() + 6));
        return ctx.replaceAll("[^\\p{L}]+", "");
    }

    private static Set<String> grams(String s) {
        Set<String> out = new LinkedHashSet<>();
        for (int i = 0; i + 2 <= s.length(); i++) out.add(s.substring(i, i + 2));
        return out;
    }

    /** 날짜를 먼저, 그다음 숫자(처음 나온 순, 중복 없이) */
    private static Set<String> tokens(String text) {
        Set<String> out = new LinkedHashSet<>();
        for (Pattern p : List.of(DATE, NUMBER)) {
            Matcher m = p.matcher(text);
            while (m.find()) out.add(m.group());
        }
        return out;
    }

    private static Pattern exact(String token) {
        return Pattern.compile(BEFORE + Pattern.quote(token) + AFTER);
    }

    private static int count(String text, String token) {
        Matcher m = exact(token).matcher(text);
        int n = 0;
        while (m.find()) n++;
        return n;
    }

    private static boolean mentions(ReviewMaterialDto m, String token) {
        return m.paths().stream().anyMatch(p -> count(m.text(p), token) > 0);
    }

    /** 날짜는 날을 3일 옮기고(25일을 넘으면 앞으로), 숫자는 끝자리를 3 올린다(쉼표는 그대로) */
    static String change(String token) {
        return change(token, 0);
    }

    /**
     * 섞어 심기(mode 0 은 위의 +3 방식, 1·2 는 다른 모양): 날짜 mode 1 은 달을 하나 옮기고 mode 2 는 날을 8~13일 옮긴다.
     * 숫자 mode 1 은 10~30% 바꾸고, mode 2 는 이웃한 두 자리를 맞바꾼다(바꿀 수 없으면 +3 방식)
     */
    static String change(String token, int mode) {
        if (mode == 0) return shiftThree(token);
        boolean date = DATE.matcher(token).matches();
        if (date) {
            int month = Integer.parseInt(token.substring(5, 7)), day = Integer.parseInt(token.substring(8));
            if (mode == 1) return token.substring(0, 5) + "%02d".formatted(month == 12 ? 11 : month + 1) + "-" + "%02d".formatted(Math.min(day, 28));
            int shift = 8 + Math.floorMod(token.hashCode(), 6);
            return token.substring(0, 8) + "%02d".formatted(day > 15 ? day - shift : Math.min(28, day + shift));
        }
        String digits = token.replace(",", "");
        if (!digits.matches("\\d{2,}")) return shiftThree(token);
        String out;
        if (mode == 1) {
            long v = Long.parseLong(digits);
            long delta = Math.max(1, v * (10 + Math.floorMod(token.hashCode(), 21)) / 100);
            out = String.valueOf(v + (Math.floorMod(token.hashCode(), 2) == 0 ? delta : -delta));
        } else {
            char[] c = digits.toCharArray();
            int at = -1;
            for (int i = c.length - 1; i > 0; i--) if (c[i] != c[i - 1]) {
                at = i;
                break;
            }
            if (at < 0) return shiftThree(token);
            char t = c[at];
            c[at] = c[at - 1];
            c[at - 1] = t;
            out = new String(c);
        }
        if (token.contains(",")) out = java.text.NumberFormat.getIntegerInstance(java.util.Locale.US).format(Long.parseLong(out));
        return out;
    }

    private static String shiftThree(String token) {
        if (DATE.matcher(token).matches()) {
            int day = Integer.parseInt(token.substring(8));
            return token.substring(0, 8) + "%02d".formatted(day > 25 ? day - 3 : day + 3);
        }
        char last = token.charAt(token.length() - 1);
        return token.substring(0, token.length() - 1) + (char) ('0' + (last - '0' + 3) % 10);
    }

    private static String once(String text, String token, String changed) {
        return exact(token).matcher(text).replaceFirst(Matcher.quoteReplacement(changed));
    }

    private static List<String> onceInAll(List<String> texts, String token, String changed) {
        List<String> out = new ArrayList<>();
        boolean done = false;
        for (String t : texts) {
            if (!done && count(t, token) > 0) {
                out.add(once(t, token, changed));
                done = true;
            } else out.add(t);
        }
        return out;
    }

    private static GateEvalSupport.Loaded replace(GateEvalSupport.Loaded l, String path, String token, String changed) {
        if (l.dev() != null) {
            DevDraftDto d = l.dev();
            List<DevDraftDto.FileDraft> files = d.files().stream().map(f -> f.path().equals(path) ? new DevDraftDto.FileDraft(f.path(), once(f.content(), token, changed)) : f).toList();
            DevDraftDto out = new DevDraftDto(d.title(), d.summary(), d.code(), d.category(), d.description(), d.requirements(), d.answer(), files, d.hiddenTests(), d.solution(),
                    d.difficulty(), d.competencies(), d.trapKeywords(), d.wrongFixes(), d.taskFollowUp(), d.altSolutions(), d.judgmentPoints(), d.hiddenFlaws(), d.commandList(), d.cases(), d.ticket());
            return new GateEvalSupport.Loaded(l.track(), l.minutes(), l.bp(), out, null);
        }
        BizDraftDto d = l.biz();
        List<BizDraftDto.DocDraft> docs = d.documents().stream().map(x -> x.path().equals(path) ? new BizDraftDto.DocDraft(x.path(), onceInAll(x.pages(), token, changed)) : x).toList();
        List<DevDraftDto.FileDraft> csvs = d.csvFiles().stream().map(f -> f.path().equals(path) ? new DevDraftDto.FileDraft(f.path(), once(f.content(), token, changed)) : f).toList();
        BizDraftDto out = new BizDraftDto(d.title(), d.summary(), d.code(), d.category(), d.description(), d.requirements(), d.followUps(), docs, csvs, d.checklist(), d.trap(), d.questions(),
                d.difficulty(), d.competencies(), d.trapKeywords(), d.judgmentPoints(), d.hiddenFlaws(), d.deliverable());
        return new GateEvalSupport.Loaded(l.track(), l.minutes(), l.bp(), null, out);
    }

    /** 사본을 만든 뒤 바꾼 곳이 정말 한 곳뿐인지 보는 용도: 바꾼 글 모음에서 값이 어디 있는지 */
    static Map<String, Integer> where(GateEvalSupport.Loaded l, String token) {
        ReviewMaterialDto m = material(l);
        java.util.LinkedHashMap<String, Integer> out = new java.util.LinkedHashMap<>();
        for (String p : m.paths()) if (count(m.text(p), token) > 0) out.put(p, count(m.text(p), token));
        return out;
    }
}
