package com.pair.domain.taskgen.service;

import com.pair.domain.taskgen.dto.GenCheckResultDto;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 응시자에게 보이는 글이 깨졌는지 보는 결정적 검사(AI 를 부르지 않는다, 비용 0). 걸리면 실패이고 걸린 줄 원문이 상세에 들어간다.
 * 잡는 것: (a) 숫자 바로 뒤에 ID 가 붙은 것(10R-1001: 코드가 낱말을 지운 흔적), (b) 한글 글자에 붙은 자모나 혼자 떨어진 자모,
 * (c) 같은 한글 글자 4번 이상 반복이나 같은 낱말 연속 반복("의 의"), (d) 입력 틀 라벨(TaskFixGuardService.LABEL), (e) 깨진 문자(�, 제어 문자)
 */
final class TextIntegrityService {

    private TextIntegrityService() {}

    /** 다시 돌릴 단계: 글 표시(앞부분) → 단계. 한자 검사와 같은 표시를 쓴다 */
    private static final Map<String, String> TAG_STAGE = Map.of("[설계도]", "BLUEPRINT", "[작성]", "WRITING", "[문항]", "QUESTIONS", "[관련 적은 자료]", "FILLER");

    /** 번호 꼴 ID: 영문 대문자 1~4자, 하이픈, 숫자 3~5자. 앞이 영문·숫자가 아니어야 한다 */
    private static final Pattern PLAIN_ID = Pattern.compile("(?<![A-Za-z0-9])([A-Z]{1,4})-\\d{3,5}(?!\\d)");
    private static final Pattern REPEATED_CHAR = Pattern.compile("([가-힣])\\1{3,}");
    /** 같은 낱말이 공백만 두고 이어짐. 뒤에 한글이 더 붙으면(이 이상) 다른 낱말이다 */
    private static final Pattern REPEATED_WORD = Pattern.compile("(?<![가-힣])([가-힣]+)[ \\t]+\\1(?![가-힣])");
    /** 한글 글자에 붙은 자모(ㄱ자, ㄱ형 같은 표기는 뺀다) */
    private static final Pattern ATTACHED_JAMO = Pattern.compile("[가-힣][ㄱ-ㅎㅏ-ㅣ]|[ㄱ-ㅎㅏ-ㅣ](?![자형])[가-힣]");
    /** 앞뒤가 공백이나 줄 끝인 자모 한 글자 */
    private static final Pattern LONE_JAMO = Pattern.compile("(?<![^\\s])[ㄱ-ㅎㅏ-ㅣ](?![^\\s])");
    private static final Pattern BROKEN_CHAR = Pattern.compile("�|[\\x00-\\x08\\x0B\\x0C\\x0E-\\x1F\\x7F]");

    /** 걸린 줄 하나: 이유와 줄 원문 */
    record Hit(String reason, String line) {
        @Override
        public String toString() {
            return reason + ": \"" + line + "\"";
        }
    }

    /** 글들에 단독으로 나온 ID 접두어(R-1001 의 R) */
    static Set<String> prefixesIn(String... texts) {
        Set<String> out = new LinkedHashSet<>();
        for (String t : texts) {
            if (t == null) continue;
            Matcher m = PLAIN_ID.matcher(t);
            while (m.find()) out.add(m.group(1));
        }
        return out;
    }

    private static Pattern gluedId(Set<String> prefixes) {
        return Pattern.compile("(?<![A-Za-z0-9-])\\d+(?:" + String.join("|", prefixes.stream().map(Pattern::quote).toList()) + ")-\\d{3,5}(?!\\d)");
    }

    /** text 의 줄마다 깨짐을 찾는다. prefixes 는 그 과제의 ID 접두어(비면 (a)는 보지 않는다) */
    static List<Hit> hits(String text, Set<String> prefixes) {
        List<Hit> out = new ArrayList<>();
        if (text == null || text.isEmpty()) return out;
        Pattern glued = prefixes.isEmpty() ? null : gluedId(prefixes);
        for (String raw : text.split("\\R")) {
            String line = raw.strip();
            if (line.isEmpty()) continue;
            if (glued != null && glued.matcher(line).find()) out.add(new Hit("숫자 뒤에 ID 가 붙어 낱말이 지워진 흔적", clip(line)));
            if (ATTACHED_JAMO.matcher(line).find() || LONE_JAMO.matcher(line).find()) out.add(new Hit("한글 자모가 따로 남음", clip(line)));
            if (REPEATED_CHAR.matcher(line).find()) out.add(new Hit("같은 글자가 4번 이상 반복됨", clip(line)));
            if (REPEATED_WORD.matcher(line).find()) out.add(new Hit("같은 낱말이 연이어 반복됨", clip(line)));
            Matcher label = TaskFixGuardService.LABEL.matcher(line);
            if (label.find()) out.add(new Hit("입력 틀의 라벨 " + label.group() + " 이 남음", clip(line)));
            if (BROKEN_CHAR.matcher(line).find()) out.add(new Hit("깨진 문자나 제어 문자가 있음", clip(line)));
        }
        return out;
    }

    /** 걸린 곳이 있는가(접두어는 이 글에서만 구한다) */
    static boolean broken(String text) {
        return !hits(text, prefixesIn(text)).isEmpty();
    }

    private static String clip(String line) {
        return line.length() <= 140 ? line : line.substring(0, 140) + "…";
    }

    /**
     * parts: 글 표시 → 그 글(보이는 글만. 코드는 넣지 않는다). 표시 앞부분이 다시 돌릴 단계를 가른다.
     * ID 접두어는 모든 글에서 모은다
     */
    static GenCheckResultDto check(Map<String, String> parts) {
        return check(parts, Set.of());
    }

    /** known: 보이는 글 밖(사례 입력, 설계도, CSV)에서 구한 ID 접두어. 보이는 글에 단독 ID 가 없어도 (a)를 볼 수 있게 한다 */
    static GenCheckResultDto check(Map<String, String> parts, Set<String> known) {
        Set<String> prefixes = new LinkedHashSet<>(known);
        prefixes.addAll(prefixesIn(parts.values().toArray(String[]::new)));
        Map<String, List<Hit>> found = new LinkedHashMap<>();
        Set<String> stages = new LinkedHashSet<>();
        parts.forEach((tag, text) -> {
            List<Hit> h = hits(text, prefixes);
            if (h.isEmpty()) return;
            found.put(tag, h);
            TAG_STAGE.entrySet().stream().filter(e -> tag.startsWith(e.getKey())).map(Map.Entry::getValue).findFirst().ifPresent(stages::add);
        });
        if (found.isEmpty()) return new GenCheckResultDto(TaskPipelineService.TEXT_CHECK, true, "글이 깨진 곳이 없습니다.");
        List<String> lines = new ArrayList<>();
        found.forEach((tag, h) -> h.stream().limit(5).forEach(x -> lines.add(tag + " " + x)));
        return new GenCheckResultDto(TaskPipelineService.TEXT_CHECK, false, "글이 깨진 곳이 있습니다. 그 줄만 자연스러운 글로 다시 쓰세요: " + String.join(" / ", lines))
                .withStages(stages.toArray(String[]::new));
    }
}
