package com.pair.domain.taskgen.service;

import static com.pair.domain.taskgen.service.BlueprintService.nz;

import com.pair.domain.taskgen.dto.BizQuestionsDto;
import com.pair.domain.taskgen.dto.BizSentenceFixDto;
import com.pair.domain.taskgen.dto.BlueprintDto;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 함정 문항 문장이 회사 보고 기준을 가리키지 않을 때(BizFairnessService.reportBasis) 그 문항 문장만 다시 쓴다(좋은_과제_기준 M2, 5장 B9).
 * 7차 비개발 검토(2026-12-04): 6개 중 2개가 "정시 도착률은 몇 %입니까?"처럼 기준 없이 물어 정직한 계산이 오답이 됐다.
 * 정답 키, 보기, 자료는 그대로 두고 문장에 문서가 실제로 쓰는 기준 말("분기 보고에 기재되는", "공동 성과표 기준으로")만 끼운다.
 * 숫자가 바뀌거나, 자료 이름을 그대로 넣거나, 여전히 기준을 가리키지 않는 문장은 쓰지 않는다
 */
final class BizQuestionFixService {

    private BizQuestionFixService() {}

    static final int TRIES = 2;

    static final String SYSTEM = """
            You fix question sentences of one Korean business task so that each says which company reporting standard its value belongs to. You receive the situation, standard words the documents really use, and a numbered list of question sentences with what each asks for.
            Rules:
            - Rewrite each listed sentence so it states that the asked value is the one reported under the company's reporting standard, using one of the given standard words exactly as given (for example "<word>에 기재되는 …"). Never use a generic phrase such as "회사 보고에 기재되는" and never add a word that is not in the given list. Keep the asked value, the unit, the period and every number exactly. Keep it 1–2 sentences.
            - Never say how to calculate, in which order, which rule or which cause. Only name whose standard the value is reported under.
            - Never copy a material title or a file name into the sentence, and never name which material to use. Use only the standard words given.
            - Do not add choices, hints about the right answer, or any new fact.
            - Return fixes: one entry per listed sentence, before = the sentence exactly as given, after = the rewritten sentence.
            """ + TaskPromptService.KOREAN_STYLE;

    private static final Pattern STANDARD_PHRASE = Pattern.compile("[가-힣]{0,6}(?:월보|종합표|성과표|심사표|보고서|정산표|집계표|점검표|명세서)");

    /** 문서 글에서 보고 기준 말 후보를 많이 나온 순서로(자료 이름과 같은 말은 뺀다) */
    static List<String> standardWords(String visibleText, List<String> titles) {
        Map<String, Integer> count = new LinkedHashMap<>();
        Matcher m = STANDARD_PHRASE.matcher(visibleText == null ? "" : visibleText);
        while (m.find()) count.merge(m.group(), 1, Integer::sum);
        return count.entrySet().stream()
                .filter(e -> titles.stream().noneMatch(t -> t.contains(e.getKey()) || e.getKey().contains(t)))
                .sorted((a, b) -> b.getValue() - a.getValue())
                .limit(8).map(Map.Entry::getKey).toList();
    }

    /** 모델 입력: 상황, 기준 말 후보, 고칠 문장(문항 번호, 구할 값) */
    static String input(BlueprintDto bp, List<String> words, Map<String, String> targets) {
        StringBuilder sb = new StringBuilder("상황: ").append(bp.scenario()).append("\n[문서가 쓰는 기준 말]\n");
        sb.append(String.join(", ", words)).append("\n[고칠 문장]\n");
        int i = 1;
        for (var e : targets.entrySet()) {
            var c = nz(bp.cases()).stream().filter(x -> e.getKey().equals(x.name() == null ? "" : x.name().replace(" ", ""))).findFirst().orElse(null);
            sb.append(i++).append(". [").append(e.getKey()).append(" | 구할 값: ").append(c == null ? "" : c.ask()).append("] ").append(e.getValue()).append('\n');
        }
        return sb.toString();
    }

    /**
     * 고친 문장을 문항에 넣는다: before 가 고칠 문장이고, 숫자가 같고, 자료 이름(titles)을 새로 넣지 않았고, 보고 기준을 가리킬 때만.
     * 문항 번호가 targets 에 없는 문항은 그대로 둔다
     */
    static BizQuestionsDto apply(BizQuestionsDto questions, BizSentenceFixDto result, Map<String, String> targets, List<String> titles) {
        return apply(questions, result, targets, titles, null);
    }

    /** words 가 있으면 고친 문장이 그 기준 말(문서에 실제로 있는 말) 중 하나를 써야 한다. 일반 대체 문구("회사 보고에 기재되는")는 쓰지 않는다 */
    static BizQuestionsDto apply(BizQuestionsDto questions, BizSentenceFixDto result, Map<String, String> targets, List<String> titles, List<String> words) {
        if (questions == null || result == null || result.fixes() == null) return questions;
        Map<String, String> after = new LinkedHashMap<>();
        for (var fix : result.fixes()) {
            if (fix == null || fix.before() == null || fix.after() == null) continue;
            String before = fix.before().strip(), text = fix.after().strip();
            if (text.isEmpty() || !targets.containsValue(before)) continue;
            if (!BizNumbersService.numbers(before).equals(BizNumbersService.numbers(text))) continue;
            if (!BizFairnessService.pointsAtBasis(text)) continue;
            if (words != null && words.stream().noneMatch(text::contains)) continue;
            if (titles.stream().anyMatch(t -> t.length() >= 3 && text.contains(t) && !before.contains(t))) continue;
            after.put(before, text);
        }
        List<BizQuestionsDto.Question> out = new ArrayList<>();
        for (var q : nz(questions.questions())) {
            String content = q == null || q.content() == null ? null : after.get(q.content().strip());
            out.add(content == null ? q : new BizQuestionsDto.Question(q.id(), content, q.choices()));
        }
        return new BizQuestionsDto(out);
    }

    /** 문항 문장이 이미 기준이 되는 달, 시점을 말하는가("9월 출장", "9월 지급"): 거기에 보고 기준 말을 끼우면 다른 읽기가 열린다 */
    private static final Pattern CLOSED_BASIS = Pattern.compile("\\d+\\s*월\\s*(?:출장|지급|신청|접수|결제|주문|승인|완료|사용|이용)");

    /** 함정에 걸린 문항(caughtBy, 기본 해석 값이 정답과 다름) 중 보고 기준을 가리키지 않고 기준이 닫혀 있지도 않은 문항 번호 → 문장 */
    static Map<String, String> targets(BlueprintDto bp, String formTrap, BizQuestionsDto questions) {
        Map<String, String> out = new LinkedHashMap<>();
        for (String id : BizFairnessService.reportBasisMissingCaught(bp, formTrap, questions)) {
            nz(questions.questions()).stream().filter(q -> q != null && id.equalsIgnoreCase(String.valueOf(q.id()).replace(" ", ""))).findFirst()
                    .filter(q -> !CLOSED_BASIS.matcher(q.content()).find())
                    .ifPresent(q -> out.put(id, q.content().strip()));
        }
        return out;
    }

    /** 고칠 문항이 없으면 그대로. 최대 TRIES 번 고치고, 그래도 남으면 남은 채로 돌려준다(검사가 경고로 남긴다) */
    static BizQuestionsDto fix(StageCallService calls, TaskPipelineService.Stage stage, BlueprintDto bp, String formTrap, BizQuestionsDto questions, String visibleText) {
        List<String> titles = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (var d : nz(bp.docs())) if (seen.add(d.path())) titles.add(BizCheckService.titleOf(d.path()));
        for (var f : nz(bp.fillers())) if (seen.add(f.path())) titles.add(BizCheckService.titleOf(f.path()));
        List<String> words = standardWords(visibleText, titles);
        if (words.isEmpty()) return questions; // 문서에 기준 말이 없으면 일반 말로 대체하지 않고 고치지 않는다
        BizQuestionsDto cur = questions;
        for (int i = 0; i < TRIES; i++) {
            Map<String, String> t = targets(bp, formTrap, cur);
            if (t.isEmpty()) break;
            BizSentenceFixDto r = calls.call(stage, SYSTEM, input(bp, words, t), BizSentenceFixDto.class);
            cur = apply(cur, r, t, titles, words);
        }
        return cur;
    }
}
