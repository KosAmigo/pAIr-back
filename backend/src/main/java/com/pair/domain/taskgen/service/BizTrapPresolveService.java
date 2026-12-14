package com.pair.domain.taskgen.service;

import static com.pair.domain.taskgen.service.GenTextService.nz;
import com.pair.domain.taskgen.dto.BlueprintDto;
import com.pair.domain.taskgen.dto.SoloBizAnswerDto;
import com.pair.domain.taskgen.dto.SoloBizItemDto;
import com.pair.domain.taskgen.service.TaskPipelineService.Stage;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 설계도 직후 함정 사전 풀이(기록만). 글을 쓰기 전에 설계도의 사실 문장, 숫자표, 문항 계획만으로 한 번 풀어 함정 문항을 맞히는지 report blueprintFixes 에 남긴다.
 * 맞히면 "필요한 자료로 풀어도 함정이 통함"(BizSoloSolveService.trapDodged)이 최종 검사에서 걸려 글쓰기부터 다시 하게 될 가능성이 크다.
 * 이번에는 결과로 설계도를 고치지 않고, 최종 풀이와 얼마나 맞는지 모은 뒤 앞당길지 정한다.
 */
final class BizTrapPresolveService {

    private BizTrapPresolveService() {}

    static final String SYSTEM = """
            You answer questions about a business situation. You receive the situation, the recorded facts, the CSV tables and numbered questions.
            Rules:
            - Use only the facts and tables you were given.
            - For a multiple-choice question answer with the choice number only. For a short-answer question answer with the number only.
            - Return answers: one entry per question with no (the question number, starting at 1) and answer.
            """;

    private static final Pattern Q_NUMBER = Pattern.compile("Q\\s*(\\d+)");

    /** 사전 풀이를 부르고 report 에 남길 한 줄을 돌려준다. 호출이 실패해도 생성은 멈추지 않는다 */
    static String run(StageCallService calls, BlueprintDto bp) {
        List<Integer> traps = trapCases(bp);
        if (traps.isEmpty()) return "[shadow] 함정 사전 풀이: 함정 문항이 정해지지 않아 건너뜀";
        try {
            // review(1차 검사)는 12-10에 sol 로 바뀌었다. sol 은 설계도 사실만 줘도 함정을 다 맞혀 신호가 사라지니(19차) 응시자 AI 쪽 모델인 review2(Sonnet)로 푼다
            SoloBizAnswerDto a = calls.call(Stage.REVIEW2, "TRAP_PRESOLVE", SYSTEM, input(bp), SoloBizAnswerDto.class);
            return note(bp, traps, a);
        } catch (RuntimeException e) {
            return "[shadow] 함정 사전 풀이: 호출 실패(" + e.getMessage() + ")";
        }
    }

    /** 응시자 AI 가 받을 만한 모양의 입력: 상황, 사실, CSV, 문항(판단 문항 제외) */
    static String input(BlueprintDto bp) {
        StringBuilder sb = new StringBuilder("[상황]\n").append(bp.scenario()).append("\n\n[사실]\n");
        nz(bp.facts()).forEach(f -> sb.append("- ").append(f.text()).append('\n'));
        for (var t : nz(bp.tables())) {
            sb.append("\n[CSV ").append(t.path()).append("]\n").append(String.join(",", nz(t.columns()))).append('\n');
            nz(t.rows()).forEach(r -> sb.append(String.join(",", r)).append('\n'));
        }
        sb.append("\n[문항]\n");
        for (var c : questionCases(bp)) {
            sb.append(c.name()).append(". ").append(c.ask()).append(": ").append(c.situation());
            if (nz(c.choices()).isEmpty()) sb.append(" (단답형, 숫자만)\n");
            else {
                sb.append(" (객관식)\n");
                for (int j = 0; j < c.choices().size(); j++) sb.append("  ").append(j + 1).append(") ").append(c.choices().get(j)).append('\n');
            }
        }
        return sb.toString();
    }

    private static List<BlueprintDto.Case> questionCases(BlueprintDto bp) {
        return nz(bp.cases()).stream().filter(c -> c != null && !c.judgment() && c.name() != null && Q_NUMBER.matcher(c.name()).find()).toList();
    }

    /** 함정이 걸린 문항 번호(1부터): 숨은 결함의 caughtBy 가 가리키는 Q 번호 중 판단 문항이 아닌 것 */
    static List<Integer> trapCases(BlueprintDto bp) {
        Set<Integer> caught = new LinkedHashSet<>();
        for (var f : nz(bp.flaws())) {
            if (f == null || f.caughtBy() == null) continue;
            Matcher m = Q_NUMBER.matcher(f.caughtBy());
            while (m.find()) caught.add(Integer.parseInt(m.group(1)));
        }
        List<Integer> out = new ArrayList<>();
        for (var c : questionCases(bp)) {
            Matcher m = Q_NUMBER.matcher(c.name());
            if (m.find() && caught.contains(Integer.parseInt(m.group(1)))) out.add(Integer.parseInt(m.group(1)));
        }
        return out;
    }

    /** 풀이 답을 함정 문항의 정답과 맞춰 본 기록 한 줄 */
    static String note(BlueprintDto bp, List<Integer> traps, SoloBizAnswerDto a) {
        List<SoloBizItemDto> items = a == null ? List.of() : nz(a.answers());
        List<String> right = new ArrayList<>(), wrong = new ArrayList<>();
        for (int no : traps) {
            var c = questionCases(bp).stream().filter(x -> {
                Matcher m = Q_NUMBER.matcher(x.name());
                return m.find() && Integer.parseInt(m.group(1)) == no;
            }).findFirst().orElse(null);
            String got = items.stream().filter(i -> i != null && i.no() != null && i.no() == no).map(SoloBizItemDto::answer).findFirst().orElse(null);
            if (c == null || got == null) continue;
            (isRight(c, got) ? right : wrong).add("Q" + no);
        }
        if (right.isEmpty() && wrong.isEmpty()) return "[shadow] 함정 사전 풀이: 답을 문항에 맞추지 못함";
        return "[shadow] 함정 사전 풀이: 함정 문항 " + (right.size() + wrong.size()) + "개 중 맞힘 " + right + ", 틀림 " + wrong
                + (right.isEmpty() ? " (함정이 통함)" : " (맞힌 문항은 최종 풀이에서도 함정이 안 통할 수 있음)");
    }

    private static boolean isRight(BlueprintDto.Case c, String answer) {
        if (nz(c.choices()).isEmpty()) return BizSoloSolveService.sameAtDigits(BizTableService.num(answer), c.expected());
        int correct = c.choices().indexOf(c.expected());
        return correct >= 0 && answer.strip().equals(String.valueOf(correct + 1));
    }
}
