package com.pair.domain.taskgen.service;

import com.pair.domain.taskgen.dto.BizSentenceFixDto;
import com.pair.domain.taskgen.dto.GenCheckResultDto;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 답 노출 품질 게이트(1차, 2차)가 설계도 사실이 아닌 문장(작성한 글, 문항 문구, 설명, 요구사항)을 지적하면 단계를 통째로 다시 만들지 않고 그 문장만 고친다.
 * 지적한 문장과 품질 게이트가 말한 고칠 방향만 모델에 주고, 바꾼 문장을 그 자리에 넣는다. 숫자가 바뀌거나 설계도 사실 문장을 건드리면 적용하지 않는다(정답이나 기대값이 바뀌는 고침은 하지 않는다).
 * 모델 호출과 쪽 글 반영은 부르는 쪽이 한다
 */
final class GateSentenceFixService {

    private GateSentenceFixService() {}

    static final String SYSTEM = """
            You fix a few sentences in a Korean task text that an answer-leak reviewer flagged. You receive a numbered list: each item has the flagged sentence and the reviewer's direction for fixing it.
            Rules:
            - Rewrite each flagged sentence once, following the direction: remove the part that gives away the rule, the order, the cause, the calculation or the conclusion, and keep what the candidate needs to read the task.
            - Keep every number, name, item and date exactly. Add no fact and no number. One sentence in, one sentence out; keep the voice and the ending.
            - Return fixes: one entry per item, before = the flagged sentence exactly as given, after = the rewritten sentence.
            """ + TaskPromptService.KOREAN_STYLE;

    private static final Pattern SEGMENT = Pattern.compile("\\]\\s*(.+?)\\s*→\\s*(.+?)(?:\\s*\\[단계:\\w+])?$", Pattern.DOTALL);
    private static final int MIN_QUOTE = 10;

    /**
     * 고칠 문장 → 고칠 방향. 실패가 모두 답 노출 품질 게이트이고 지적한 문장이 모두 설계도 문장(blueprintSentences, 정규화)이 아닐 때만. 아니면 빈 맵
     */
    static Map<String, String> targets(List<GenCheckResultDto> failed, List<String> blueprintSentences) {
        Map<String, String> out = new LinkedHashMap<>();
        if (failed.isEmpty()) return out;
        for (GenCheckResultDto c : failed) {
            if (!c.name().equals(TaskPipelineService.LEAK_A_GATE) && !c.name().equals(TaskPipelineService.LEAK_B_GATE)) return Map.of();
            for (String seg : String.valueOf(c.detail()).split(" / ")) {
                Matcher m = SEGMENT.matcher(seg.strip());
                if (!m.find()) return Map.of();
                String quote = m.group(1).strip();
                String norm = GenTextService.norm(quote);
                if (norm.length() < MIN_QUOTE || blueprintSentences.stream().anyMatch(s -> s.contains(norm) || norm.contains(s))) return Map.of();
                out.putIfAbsent(quote, m.group(2).strip());
            }
        }
        return out;
    }

    /** 모델 입력: 번호 붙인 문장과 고칠 방향 */
    static String input(Map<String, String> targets) {
        StringBuilder sb = new StringBuilder("고칠 문장:\n");
        int i = 1;
        for (var e : targets.entrySet()) sb.append(i++).append(". [고칠 방향: ").append(e.getValue()).append("] ").append(e.getKey()).append('\n');
        return sb.toString();
    }

    /** 받은 고침 중 쓸 것: before 가 고칠 문장이고, after 가 비지 않고 달라졌고, 숫자가 같은 것 (before → after) */
    static Map<String, String> accepted(Map<String, String> targets, BizSentenceFixDto result) {
        return accepted(targets, result, false);
    }

    /** keepBasis: 비개발. 원문이 보고 기준을 가리키는 말(월보, 심사표 …)을 썼는데 고친 문장에서 사라지면 쓰지 않는다(기준 말을 지우면 정답 키 점검이 모호하다고 낸다) */
    static Map<String, String> accepted(Map<String, String> targets, BizSentenceFixDto result, boolean keepBasis) {
        Map<String, String> out = new LinkedHashMap<>();
        if (result == null || result.fixes() == null) return out;
        for (var fix : result.fixes()) {
            if (fix == null || fix.before() == null || fix.after() == null) continue;
            String before = fix.before().strip(), after = fix.after().strip();
            if (!targets.containsKey(before) || after.isEmpty() || after.equals(before)) continue;
            if (!BizNumbersService.numbers(before).equals(BizNumbersService.numbers(after))) continue;
            if (keepBasis && BizFairnessService.pointsAtBasis(before) && !BizFairnessService.pointsAtBasis(after)) continue;
            out.put(before, after);
        }
        return out;
    }

    /** 글 하나에서 고친 문장을 바꾼다(없으면 같은 글) */
    static String replaced(String text, Map<String, String> fixes) {
        if (text == null) return null;
        String out = text;
        for (var e : fixes.entrySet()) out = out.replace(e.getKey(), e.getValue());
        return out;
    }

    /** 글 목록의 각 글에서 바꾼다 */
    static List<String> replacedAll(List<String> texts, Map<String, String> fixes) {
        if (texts == null) return null;
        List<String> out = new ArrayList<>();
        for (String t : texts) out.add(replaced(t, fixes));
        return out;
    }
}
