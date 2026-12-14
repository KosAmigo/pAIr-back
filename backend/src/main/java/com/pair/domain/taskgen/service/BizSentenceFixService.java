package com.pair.domain.taskgen.service;

import com.pair.domain.taskgen.dto.BizSentenceFixDto;
import com.pair.domain.taskgen.dto.BlueprintDto;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * BIZ 문서의 문장 시작 반복(기준 문서 4장 Q2, BizCheckService.shapeProblem)을 걸린 문장만 고쳐 쓴다.
 * 2026-12-02 비개발 5개: 문서 전체를 다시 써도 같은 버릇("콘텐츠파트 …" 4~5번)이 되풀이돼 재시도를 다 썼다.
 * 코드가 반복된 시작어의 문장을 찾고(사실 문장은 원문 그대로 두므로 빼고) 그 문장들만 모델에게 시작을 바꿔 달라고 한다.
 * 숫자가 바뀌거나 피할 시작어로 다시 시작한 문장은 적용하지 않는다. 고친 뒤에도 걸리면 부른 쪽이 그 문서만 다시 쓴다.
 */
final class BizSentenceFixService {

    private BizSentenceFixService() {}

    static final String SYSTEM = """
            You fix sentence openings in one Korean business document. You receive the document kind with its voice and a numbered list of sentences, each with the opening words it must not use.
            Rules:
            - Rewrite each listed sentence so its first word differs from the words it must avoid and from the other rewritten sentences. Use another subject: the item, the figure, the period, the system or form, the next step, or move a clause to the front ("보호구 교체분은 …", "42건 가운데 …", "분기 말 기준으로 …", "장비대장에는 …", "후속 조치로 …").
            - A date at the very front does not change the opener; never just add or move a date to the front.
            - Keep every number, name, item, date and the meaning exactly. Keep the sentence ending and the document's voice. One sentence in, one sentence out. Add no facts and drop nothing.
            - Return fixes: one entry per listed sentence, before = the listed sentence exactly as given, after = the rewritten sentence.
            """ + TaskPromptService.KOREAN_STYLE;

    /** 이 자리(문서 경로)의 사실들이 이미 2번 이상 쓰는 시작어. 작성 입력에 넣어 모델이 자기 문장을 그 말로 시작하지 않게 한다 */
    static String factOpeningsLine(BlueprintDto b, String place) {
        List<String> facts = b.facts() == null ? List.of() : b.facts().stream().filter(f -> place.equals(f.place())).map(BlueprintDto.Fact::text).toList();
        Map<String, Integer> count = new LinkedHashMap<>();
        for (var o : BizCheckService.openings(facts)) count.merge(o.subject(), 1, Integer::sum);
        List<String> taken = count.entrySet().stream().filter(e -> e.getValue() >= 2).map(e -> "\"" + e.getKey() + "\" " + e.getValue() + "번").toList();
        return taken.isEmpty() ? "" : "[사실 문장 시작어] 사실 문장이 이미 " + String.join(", ", taken)
                + " 시작한다. 네가 쓰는 문장은 이 말로 시작하지 않는다(한 문서에서 같은 말로 시작하는 문장은 3개까지).\n";
    }

    /**
     * 고칠 문장 → 피할 시작어. 반복이 없으면 빈 맵, 사실 문장(원문 그대로 둬야 함)이 많아 고칠 수 없으면 null.
     * 같은 시작어 문장이 n개면 n-2개를 고쳐 2개만 남긴다(검사 기준 3개까지에 여유 하나)
     */
    static Map<String, Set<String>> targets(List<String> pages, List<String> facts) {
        List<BizCheckService.Opening> openings = BizCheckService.openings(pages);
        Map<String, Set<String>> out = new LinkedHashMap<>();
        Map<String, Integer> repeated = BizCheckService.repeatedStarts(openings);
        Set<String> banned = new LinkedHashSet<>();
        repeated.keySet().forEach(k -> banned.add(k.split(" ")[0].replaceFirst("(은|는|이|가|을|를|의|도)$", "")));
        for (String key : repeated.keySet()) {
            List<BizCheckService.Opening> members = openings.stream().filter(o -> o.start().equals(key) || o.subject().equals(key)).toList();
            if (!pick(members, facts, out, banned)) return null;
        }
        List<BizCheckService.Opening> person = openings.stream().filter(BizCheckService.Opening::person).toList();
        if (person.size() >= BizCheckService.MAX_PERSON_START && !pick(person, facts, out, Set.of("사람 이름과 직급"))) return null;
        return out;
    }

    /** members 중 사실이 아닌 문장을 뒤에서부터 n-2개 고를 대상에 넣는다. n-3개도 못 고르면 false */
    private static boolean pick(List<BizCheckService.Opening> members, List<String> facts, Map<String, Set<String>> out, Set<String> banned) {
        int keep = BizCheckService.MAX_SAME_START - 2;
        List<String> free = new ArrayList<>();
        for (int i = members.size() - 1; i >= 0; i--) {
            String s = members.get(i).sentence();
            if (!isFact(s, facts)) free.add(s);
        }
        int want = members.size() - keep;
        if (free.size() < members.size() - (BizCheckService.MAX_SAME_START - 1)) return false;
        free.stream().limit(want).forEach(s -> out.computeIfAbsent(s, k -> new LinkedHashSet<>()).addAll(banned));
        return true;
    }

    static boolean isFact(String sentence, List<String> facts) {
        String n = GenTextService.norm(sentence);
        return facts.stream().map(GenTextService::norm).anyMatch(f -> !f.isEmpty() && (f.contains(n) || n.contains(f)));
    }

    /** 모델 입력: 문서 종류(말투)와 번호 붙인 문장, 문장마다 피할 시작어 */
    static String input(String kindGuide, Map<String, Set<String>> targets) {
        StringBuilder sb = new StringBuilder("문서 종류와 말투: ").append(kindGuide == null || kindGuide.isBlank() ? "(일반 업무 문서)" : kindGuide).append("\n고칠 문장:\n");
        int i = 1;
        for (var e : targets.entrySet()) sb.append(i++).append(". [피할 시작어: ").append(String.join(", ", e.getValue())).append("] ").append(e.getKey()).append('\n');
        return sb.toString();
    }

    /**
     * 고친 문장을 쪽 글에 넣는다. before 가 고칠 대상이고, after 의 숫자가 before 와 같고, after 가 피할 시작어로 시작하지 않을 때만.
     * 쪽 글에 문장이 그대로 없으면(굵게 표시 등) 넣지 않는다
     */
    static List<String> apply(List<String> pages, BizSentenceFixDto result, Map<String, Set<String>> targets) {
        List<String> out = new ArrayList<>(pages);
        if (result == null || result.fixes() == null) return out;
        for (var fix : result.fixes()) {
            if (fix == null || fix.before() == null || fix.after() == null || fix.after().isBlank()) continue;
            String before = fix.before().strip(), after = fix.after().strip();
            Set<String> avoid = targets.get(before);
            if (avoid == null || !BizNumbersService.numbers(before).equals(BizNumbersService.numbers(after))) continue;
            String first = BizCheckService.leadingDateStripped(after).split("\\s+")[0].replaceFirst("(은|는|이|가|을|를|의|도)$", "");
            if (avoid.contains(first)) continue;
            for (int i = 0; i < out.size(); i++) {
                if (out.get(i).contains(before)) {
                    out.set(i, out.get(i).replace(before, after));
                    break;
                }
            }
        }
        return out;
    }

    static final String SYSTEM_EMPTY = """
            You fix empty sentences in one Korean business document (criteria Q2). You receive the document kind with its voice and a numbered list of sentences that only name items ("X는 Y를 안건으로 다뤘다", "범위에 포함됐다", "항목으로 구성됐다") or only say who handed over or checked what ("…를 확인함", "…에게 전달함") without any value or result.
            Rules:
            - For each listed sentence return the best of two fixes. Either rewrite it into one sentence that says what happened, using only words already in that sentence (no invented number, date, name or result), or delete it by returning an empty after.
            - Delete when the sentence adds nothing. Never add a number, date or fact; keep the document's voice and sentence ending.
            - Return fixes: one entry per listed sentence, before = the listed sentence exactly as given, after = the rewritten sentence or an empty string.
            """ + TaskPromptService.KOREAN_STYLE;

    /** 사건 없이 항목만 나열한 문장 → 피할 말(없음). 사실 문장(원문 그대로 둬야 함)은 뺀다. 고칠 문장이 없으면 빈 맵 */
    static Map<String, Set<String>> emptyTargets(String documentText, List<String> facts) {
        Map<String, Set<String>> out = new LinkedHashMap<>();
        for (String s : TaskWritingService.circularHits(documentText)) if (!isFact(s, facts)) out.put(s, new LinkedHashSet<>());
        return out;
    }

    /** 순환·메타 문장만 고친(고치거나 지운) 쪽 글. 고칠 것이 없으면 null */
    static List<String> fixEmpty(StageCallService calls, TaskPipelineService.Stage stage, String kindGuide, List<String> pages, List<String> facts) {
        Map<String, Set<String>> t = emptyTargets(String.join("\n", pages.stream().map(PdfMarkdownService::plain).toList()), facts);
        if (t.isEmpty()) return null;
        BizSentenceFixDto r = calls.call(stage, SYSTEM_EMPTY, input(kindGuide, t), BizSentenceFixDto.class);
        return applyEmpty(pages, r, t);
    }

    /**
     * 순환·메타 문장의 고침을 넣는다. 문장을 지우면(after 가 빈 글) 그 소제목 아래가 비는 경우는 지우지 않는다
     * (20차: 회의록 "1. 안건" 아래 "…를 안건으로 다뤘다" 한 문장을 지워 "소제목 아래 본문이 없습니다"가 나왔다)
     */
    static List<String> applyEmpty(List<String> pages, BizSentenceFixDto r, Map<String, Set<String>> t) {
        List<String> out = new ArrayList<>(pages);
        if (r == null || r.fixes() == null) return out;
        for (var fix : r.fixes()) {
            if (fix == null || fix.before() == null || fix.after() == null) continue;
            String before = fix.before().strip(), after = fix.after().strip();
            if (!t.containsKey(before) || !BizNumbersService.numbers(before).equals(BizNumbersService.numbers(after))) continue;
            for (int i = 0; i < out.size(); i++) {
                if (out.get(i).contains(before)) {
                    String replaced = out.get(i).replace(before, after);
                    boolean wasEmpty = BizCheckService.emptyHeading(out) != null;
                    List<String> tried = new ArrayList<>(out);
                    tried.set(i, replaced);
                    if (after.isEmpty() && !wasEmpty && BizCheckService.emptyHeading(tried) != null) break;
                    out.set(i, replaced);
                    break;
                }
            }
        }
        return out;
    }

    static final String SYSTEM_RECORD = """
            You fix list-like sentences in one NEEDED Korean business document (criteria Q2). The listed sentences only name who checked, handled or covered an item ("…를 확인함", "…를 대조했습니다", "…를 담당함") with no date, count or result, so the document reads as a plan list, not a record of events.
            Rules:
            - Rewrite each listed sentence into ONE record sentence that says what happened: a date (only when the input allows dates; format 2026-MM-DD, never later than the given document date and not earlier than 40 days before it), who did it (a person from the given list, written as name + title), which item (words already in the listed sentence) and what was done to it (a concrete action: 접수, 대조, 반영, 회신, 이관, 정정, 재요청 ...).
            - Spread the dates: never put the same date on more than two rewritten sentences.
            - Use no number except that date. Never invent an amount, count, rate, result, cause, rule or condition, and never add a deadline or a plan ("예정", "~까지"). Everything narrated is already done on or before the document date.
            - Keep the document's voice and sentence ending. One sentence in, one sentence out. Return an empty after only when the sentence names no item at all.
            - Return fixes: one entry per listed sentence, before = the listed sentence exactly as given, after = the rewritten sentence.
            """ + TaskPromptService.KOREAN_STYLE;

    /** 필요한 문서에서 "확인함, 대조함"으로만 이어진 나열 문장(사실 문장 제외) → 피할 말(없음). 나열이 기준 이하이면 빈 맵 */
    static Map<String, Set<String>> neededTargets(List<String> pages, List<String> facts) {
        Map<String, Set<String>> out = new LinkedHashMap<>();
        String text = BizRecordTableService.strippedPages(pages).stream().map(PdfMarkdownService::plainKeepTables).collect(java.util.stream.Collectors.joining("\n"));
        for (String s : TaskWritingService.neededListHits(text, x -> isFact(x, facts))) out.put(s, new LinkedHashSet<>());
        return out;
    }

    /** 모델 입력: 문서 작성일(날짜를 쓰면 안 되는 문서는 null), 쓸 수 있는 사람, 번호 붙인 문장 */
    static String recordInput(String kindGuide, Map<String, Set<String>> targets, String docDate, boolean dated, String people) {
        StringBuilder sb = new StringBuilder();
        sb.append(dated && docDate != null ? "[문서 작성일] " + docDate + " (문장의 날짜는 이 날 이전)\n" : "[날짜 금지] 이 문서는 문장에 날짜를 쓰지 않는다. 항목과 한 일로 사건을 쓴다.\n");
        sb.append("[쓸 수 있는 사람] ").append(people).append('\n');
        return sb.append(input(kindGuide, targets)).toString();
    }

    /**
     * 고친 문장을 쪽 글에 넣는다. before 가 대상이고, after 에 날짜 말고는 새 숫자가 없고, 날짜는 문서 작성일 이전의 ISO 날짜만(날짜 금지 문서는 날짜 없음)일 때만.
     * 쪽 글에 문장이 그대로 없으면 넣지 않는다
     */
    static List<String> applyRecord(List<String> pages, BizSentenceFixDto result, Map<String, Set<String>> targets, String docDate, boolean dated) {
        List<String> out = new ArrayList<>(pages);
        if (result == null || result.fixes() == null) return out;
        for (var fix : result.fixes()) {
            if (fix == null || fix.before() == null || fix.after() == null || fix.after().isBlank()) continue;
            String before = fix.before().strip(), after = fix.after().strip();
            if (!targets.containsKey(before) || !BizNumbersService.numbers(before).equals(BizNumbersService.numbers(after))) continue;
            if (!validDates(after, docDate, dated)) continue;
            for (int i = 0; i < out.size(); i++) {
                if (out.get(i).contains(before)) {
                    out.set(i, out.get(i).replace(before, after));
                    break;
                }
            }
        }
        return out;
    }

    private static final java.util.regex.Pattern ISO_DATE = java.util.regex.Pattern.compile("(?<!\\d)((?:19|20)\\d{2}-\\d{2}-\\d{2})(?!\\d)");

    /** 문장의 날짜가 모두 작성일 이전의 ISO 날짜인가(날짜를 쓰면 안 되는 문서이면 날짜가 없어야 한다). 날짜 꼴이 다른 "10월 3일"은 허용하지 않는다 */
    private static boolean validDates(String sentence, String docDate, boolean dated) {
        var m = ISO_DATE.matcher(sentence);
        while (m.find()) {
            if (!dated || docDate == null || m.group(1).compareTo(docDate) > 0) return false;
        }
        return !MONTH_DAY.matcher(sentence).find();
    }

    private static final java.util.regex.Pattern MONTH_DAY = java.util.regex.Pattern.compile("\\d{1,2}월\\s*\\d{1,2}일");

    /** 필요한 문서의 나열 문장을 날짜, 사람, 항목, 한 일이 있는 사건 줄로 고친 쪽 글. 고칠 것이 없으면 null */
    static List<String> fixNeeded(StageCallService calls, TaskPipelineService.Stage stage, String kindGuide, List<String> pages, List<String> facts,
            String docDate, boolean dated, String people) {
        Map<String, Set<String>> t = neededTargets(pages, facts);
        if (t.isEmpty()) return null;
        BizSentenceFixDto r = calls.call(stage, SYSTEM_RECORD, recordInput(kindGuide, t, docDate, dated, people), BizSentenceFixDto.class);
        return applyRecord(pages, r, t, docDate, dated);
    }

    /** 걸린 문장만 고친 쪽 글. 고칠 것이 없거나 고칠 수 없으면 null(부른 쪽이 문서를 다시 쓴다) */
    static List<String> fix(StageCallService calls, TaskPipelineService.Stage stage, String kindGuide, List<String> pages, List<String> facts) {
        Map<String, Set<String>> t = targets(pages, facts);
        if (t == null || t.isEmpty()) return null;
        BizSentenceFixDto r = calls.call(stage, SYSTEM, input(kindGuide, t), BizSentenceFixDto.class);
        return apply(pages, r, t);
    }
}
