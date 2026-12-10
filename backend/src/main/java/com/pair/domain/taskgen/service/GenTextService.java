package com.pair.domain.taskgen.service;

import com.pair.domain.taskgen.dto.DevDraftDto;
import com.pair.domain.taskgen.dto.GenCheckResultDto;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 글 검사에 쓰는 작은 도구들(핵심어 찾기, 주석·테스트 이름 뽑기). DEV·BIZ 검사가 함께 쓴다 */
final class GenTextService {

    private static final Pattern LINE_COMMENT = Pattern.compile("//[^\\n]*");
    private static final Pattern BLOCK_COMMENT = Pattern.compile("/\\*[\\s\\S]*?\\*/");
    private static final Pattern JOSA = Pattern.compile("(으로|에서|에게|까지|부터|은|는|이|가|을|를|의|에|로|과|와|도|만)$");

    private GenTextService() {}

    static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    /** null 목록을 빈 목록(바꿀 수 없음)으로 */
    static <T> List<T> nz(List<T> l) {
        return l == null ? List.of() : l;
    }

    /** 메시지에 넣을 글 앞 40자(넘으면 …). null 은 빈 글 */
    static String shorten(String s) {
        return s == null ? "" : s.length() > 40 ? s.substring(0, 40) + "…" : s;
    }

    /** 대소문자와 모든 공백을 없앤 비교용 글 */
    static String squash(String s) {
        return s == null ? "" : s.replaceAll("\\s+", "").toLowerCase(Locale.ROOT);
    }

    /** 글자·숫자만 남긴 비교용 글(띄어쓰기·문장부호 차이 무시). 근거 문장 매칭(M4)에 쓴다 */
    static String norm(String s) {
        return s == null ? "" : s.replaceAll("[^\\p{L}\\p{N}]+", "").toLowerCase(Locale.ROOT);
    }

    private static final double SIMILAR = 0.9;
    private static final int MIN_FUZZY_CHARS = 10;

    /**
     * 사실·근거 문장(text)이 corpus 에 들어 있는가. 문장마다 따로 보고, 띄어쓰기·문장부호는 무시하며(norm),
     * 조사·어미가 한두 글자 다른 정도(글자 수 10%까지 고침)는 같은 문장으로 본다. 숫자는 그대로여야 한다.
     * 한 사실에 문장이 여럿이어도 문장마다 찾는다("
"·"/" 로 이은 옛 설계도 대비)
     */
    static boolean containsLike(String corpus, String text) {
        if (containsLikeRaw(corpus, text)) return true;
        // 사실은 "이름: 문장"인데 글이 "**이름** (날짜 시각): 문장"으로 쓴 경우. 말한 사람 머리를 양쪽에서 떼고 본문 문장만 다시 비교한다
        String bodyCorpus = stripSpeakerHeads(corpus), bodyText = stripSpeakerHeads(text);
        boolean changed = !Objects.equals(bodyCorpus, corpus) || !Objects.equals(bodyText, text);
        return changed && containsLikeRaw(bodyCorpus, bodyText);
    }

    /** 줄 앞의 말한 사람 머리: 굵은 이름, [시각] 또는 (날짜 시각) 스탬프, 콜론. 예: "**박소영** (09-17 10:20): ", "[10:20] 박소영: ", "박소영: " */
    private static final Pattern SPEAKER_HEAD = Pattern.compile(
            "(?m)^[ \\t>*\\-]*(?:[(\\[][^)\\]\\n]{0,30}[)\\]]\\s*)?\\*{0,2}[^\\s:：*()\\[\\]]{1,20}\\*{0,2}[ \\t]*(?:[(\\[][^)\\]\\n]{0,30}[)\\]][ \\t]*)?\\*{0,2}[:：][ \\t]*");

    static String stripSpeakerHeads(String s) {
        return s == null ? null : SPEAKER_HEAD.matcher(s).replaceAll("");
    }

    private static boolean containsLikeRaw(String corpus, String text) {
        String all = norm(corpus);
        List<String> corpusSentences = null;
        for (String part : text == null ? new String[0] : text.split(" / ")) {
            for (String sentence : TaskWritingService.sentences(part)) {
                String n = norm(sentence);
                if (n.isEmpty() || all.contains(n)) continue;
                if (n.length() < MIN_FUZZY_CHARS) return false;
                if (corpusSentences == null) corpusSentences = TaskWritingService.sentences(corpus);
                if (corpusSentences.stream().noneMatch(c -> similar(n, norm(c)))) return false;
            }
        }
        return true;
    }

    /** pattern 이 target 의 어떤 부분과 90% 이상 같고(고친 글자 수 기준) 숫자가 같으면 true */
    private static boolean similar(String pattern, String target) {
        if (target.length() < pattern.length() / 2) return false;
        int allowed = (int) Math.floor(pattern.length() * (1 - SIMILAR));
        if (Collections.indexOfSubList(digitRuns(target), digitRuns(pattern)) < 0) return false;
        // Sellers: 목표 글 안에서 pattern 과 가장 가까운 부분까지의 고친 횟수
        int m = pattern.length();
        int[] prev = new int[m + 1];
        for (int i = 0; i <= m; i++) prev[i] = i;
        int best = prev[m];
        for (int j = 1; j <= target.length(); j++) {
            int[] cur = new int[m + 1];
            for (int i = 1; i <= m; i++) {
                int sub = prev[i - 1] + (pattern.charAt(i - 1) == target.charAt(j - 1) ? 0 : 1);
                cur[i] = Math.min(sub, Math.min(prev[i] + 1, cur[i - 1] + 1));
            }
            best = Math.min(best, cur[m]);
            prev = cur;
        }
        return best <= allowed;
    }

    private static List<String> digitRuns(String s) {
        List<String> out = new ArrayList<>();
        Matcher m = Pattern.compile("\\d+").matcher(s);
        while (m.find()) out.add(m.group());
        return out;
    }

    /** 핵심어 중 text 에 들어 있는 것(대소문자·공백 무시). 입력 순서 유지, 중복 없음 */
    static List<String> hits(List<String> keywords, String text) {
        String t = squash(text);
        List<String> out = new ArrayList<>();
        for (String k : clean(keywords)) {
            if (t.contains(squash(k)) && !out.contains(k)) out.add(k);
        }
        return out;
    }

    /** 비어 있지 않은 핵심어만(앞뒤 공백 제거, 중복 제거) */
    static List<String> clean(List<String> keywords) {
        Set<String> out = new LinkedHashSet<>();
        if (keywords != null) for (String k : keywords) if (k != null && !k.isBlank()) out.add(k.strip());
        return new ArrayList<>(out);
    }

    /** 테스트 파일들의 테스트 이름(Java @Test 메서드, Python test_ 함수, C++ TEST 의 두 번째 이름) */
    static List<String> testNames(List<DevDraftDto.FileDraft> tests) {
        Set<String> out = new LinkedHashSet<>();
        if (tests != null) {
            for (var f : tests) {
                if (f != null) out.addAll(LanguageRuleService.testNames(f.path(), f.content()));
            }
        }
        return new ArrayList<>(out);
    }

    /** 테스트 메서드 이름 → 본문(주석 포함). 사례(case)별로 단정을 따로 볼 때 쓴다 */
    static java.util.Map<String, String> testBodies(List<DevDraftDto.FileDraft> tests) {
        java.util.Map<String, String> out = new java.util.LinkedHashMap<>();
        if (tests == null) return out;
        Pattern method = Pattern.compile("@(?:Test|ParameterizedTest|RepeatedTest)\\b[\\s\\S]*?void\\s+(\\w+)\\s*\\([^)]*\\)\\s*(?:throws[^{]*)?\\{");
        for (var f : tests) {
            if (f == null || f.content() == null) continue;
            Matcher m = method.matcher(f.content());
            while (m.find()) {
                int depth = 1, i = m.end();
                for (; i < f.content().length() && depth > 0; i++) {
                    char c = f.content().charAt(i);
                    if (c == '{') depth++;
                    else if (c == '}') depth--;
                }
                out.putIfAbsent(m.group(1), f.content().substring(m.end(), Math.max(m.end(), i - 1)).strip());
            }
        }
        return out;
    }

    private static final int MIN_BASIS_CHARS = 8;

    /**
     * E2 판단 지점 검사(DEV·BIZ 공통). 기준 문서 M4 중 자동으로 확인할 수 있는 부분: 판단 지점이 1개 이상 있고,
     * 선택지가 2개 이상이며, 근거 문장이 응시자에게 보이는 자료(corpus)에 그대로 있다.
     * 판단 지점 필드가 아예 없으면(옛 형식, null) warn, 있는데 비었거나 근거를 못 찾으면 fail.
     * requireEvidence(DEV): 선택지마다 뒷받침하는 사실(evidence)이 보이는 자료에 실제로 있어야 한다(없으면 fail, M4)
     */
    static GenCheckResultDto judgmentPoints(List<DevDraftDto.JudgmentPoint> points, String corpus, boolean requireEvidence) {
        if (points == null) return new GenCheckResultDto("", false, "judgmentPoints 가 없는 옛 형식이라 판단 지점을 확인하지 못했어요", GenCheckResultDto.WARN);
        if (points.isEmpty()) return new GenCheckResultDto("", false, "판단 지점(judgmentPoints)이 1개 이상 있어야 합니다(사람이 정해야 하는 모호한 요구나 트레이드오프).");
        String all = norm(corpus);
        List<String> bad = new ArrayList<>();
        List<String> warns = new ArrayList<>();
        int i = 0;
        boolean[] pointer = {false};
        for (var p : points) {
            i++;
            if (p == null || p.question() == null || p.question().isBlank()) {
                bad.add("판단 지점 " + i + "에 무엇을 정해야 하는지(question)가 없습니다");
            } else if (clean(p.options()).size() < 2) {
                bad.add("판단 지점 " + i + "의 선택지(options)가 2개 이상이어야 합니다");
            } else {
                String b = norm(p.basis() == null ? "" : p.basis());
                if (b.length() < MIN_BASIS_CHARS) bad.add("판단 지점 " + i + "의 근거 문장(basis)이 너무 짧거나 없습니다");
                else if (!all.contains(b)) bad.add("판단 지점 " + i + "의 근거 문장을 응시자 자료에서 찾지 못했습니다: " + clip(p.basis()));
                else {
                    String e = evidenceProblem(p, all, requireEvidence, warns, i, pointer);
                    if (e != null) bad.add("판단 지점 " + i + e);
                }
            }
        }
        if (!bad.isEmpty()) {
            return new GenCheckResultDto("", false, String.join(" / ", bad) + ". 근거 문장과 선택지별 근거 사실은 응시자에게 보이는 설명·요구사항·자료에 있는 그대로 한 줄씩 복사하세요(자료가 있다고만 쓰지 말고 값·사례를 그 자료에 실제로 넣으세요).")
                    .withStages(pointer[0] ? "BLUEPRINT" : "WRITING");
        }
        return warns.isEmpty() ? new GenCheckResultDto("", true, "판단 지점 " + points.size() + "개의 근거 문장이 응시자 자료에 있습니다.")
                : new GenCheckResultDto("", false, String.join(" / ", warns) + ". 위치 말고 자료의 문장을 복사하세요.", GenCheckResultDto.WARN);
    }

    /** 자료가 있다고만 가리키는 문장(사례가 있다, 정해지지 않았다, 서비스마다 다르다). 숫자·코드가 없으면 사실이 아니다 */
    private static final Pattern POINTER = Pattern.compile("(사례|기록|자료|내역)[가는도]?\\s*(모두\\s*)?있|정해지지\\s*않|정해져\\s*있지|다를\\s*수\\s*있|따라\\s*다르");
    private static final Pattern CONCRETE = Pattern.compile("\\d|[`\"'“”‘’]");
    /** "자료/검토 메모.pdf 2쪽" 처럼 문장이 아니라 위치만 적은 evidence */
    private static final Pattern LOCATION = Pattern.compile("^[^.!?]{0,60}(\\.(pdf|csv|md|java)|\\d\\s*(쪽|페이지|p\\b))\\s*(\\d+\\s*(쪽|페이지))?\\s*$", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    /**
     * M4: 선택지마다 근거 사실이 자료에 있는지. 문제가 없으면 null.
     * 위치만 적힌 evidence 는 실패시키지 않고 warns 에 담는다(문장 복사를 요청). 한 문장이 여러 선택지의 근거를 함께 말해도 된다
     */
    private static String evidenceProblem(DevDraftDto.JudgmentPoint p, String all, boolean required, List<String> warns, int no, boolean[] pointer) {
        List<String> ev = clean(p.evidence());
        if (ev.isEmpty()) return required ? "에 선택지별 근거 사실(evidence)이 없습니다" : null;
        List<String> sentences = new ArrayList<>();
        for (String e : ev) {
            String t = e.strip().replaceAll("(?:^[\"'“”‘’]+)|(?:[\"'“”‘’]+$)", "");
            if (!all.contains(norm(t)) && LOCATION.matcher(t).find()) warns.add("판단 지점 " + no + "의 근거(evidence)가 문장이 아니라 위치입니다: " + clip(e));
            else sentences.add(t);
        }
        // 한 문장에 선택지 둘의 근거를 함께 쓴 경우도 인정: 줄 수가 적어도 선택지마다 그 말이 근거 글에 있으면 된다(M4).
        // 위치만 적은 줄이 있으면 선택지별 확인은 건너뛴다(warn 으로 이미 알림)
        if (sentences.size() == ev.size() && ev.size() < clean(p.options()).size()) {
            String joined = norm(String.join(" ", ev));
            for (String o : clean(p.options())) {
                if (Arrays.stream(o.split("[^\\p{L}\\p{N}]+")).map(w -> JOSA.matcher(w).replaceFirst("")).filter(w -> w.length() >= 2).noneMatch(w -> joined.contains(norm(w))))
                    return "의 근거 사실(evidence)에 선택지 '" + clip(o) + "' 의 근거가 없습니다";
            }
        }
        for (String t : sentences) {
            if (!all.contains(norm(t))) return "의 근거 사실을 응시자 자료에서 찾지 못했습니다: " + clip(t);
            if (POINTER.matcher(t).find() && !CONCRETE.matcher(t).find()) {
                pointer[0] = true;
                return "의 근거 사실이 자료가 있다고만 가리킵니다(실제 사실·값이 없음): " + clip(t);
            }
        }
        return null;
    }

    private static String clip(String s) {
        return s == null ? "" : s.length() > 60 ? s.substring(0, 60) + "…" : s;
    }
}
