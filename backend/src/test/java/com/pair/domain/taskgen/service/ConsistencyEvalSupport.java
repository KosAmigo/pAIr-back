package com.pair.domain.taskgen.service;

import java.util.List;
import java.util.Locale;
import java.util.function.Predicate;

/**
 * 일관성 검수 평가(classic 대 에이전트)의 집계 표. 평가 세트: 정답 세트의 원래 일관성 위반(violation), 깨끗한 과제를 코드로 한 곳 바꾼 사본(planted), 깨끗한 과제(clean).
 * 설계 pAIr-docs 설계/과제_검수_에이전트.md 의 통과 기준: 위반 적중(원래+심은 것) 12/18 이상, 깨끗한 과제 오탐 3/22 이하, 과제당 비용 classic 의 3배 이하
 */
final class ConsistencyEvalSupport {

    static final String CLASSIC = "classic";
    static final String AGENT = "agent";
    /** 비개발 후보 쌍 한 번 판정(도구 없음) */
    static final String PAIRS = "pairs";

    private ConsistencyEvalSupport() {}

    /**
     * 과제 하나를 한 방식으로 돌린 결과. group: violation, planted, clean. gold: 찾아야 할 곳 수(violation 은 정답 항목 수, planted 는 1, clean 은 0),
     * hits: 찾은 수, flags: 낸 지적 수, decided: 판정까지 갔는가(classic 은 항상 true), notes: 분석용 한 줄들(정답을 포함하므로 build 밖으로 내지 않는다)
     */
    record Run(String task, String group, String method, int gold, int hits, int flags, long inputTokens, long outputTokens, double usd, boolean decided, List<String> notes) {}

    private static List<Run> pick(List<Run> runs, String method, String group) {
        return runs.stream().filter(r -> r.method().equals(method) && r.group().equals(group)).toList();
    }

    private static int sum(List<Run> runs, java.util.function.ToIntFunction<Run> f) {
        return runs.stream().mapToInt(f).sum();
    }

    static String markdown(List<Run> runs, String label) {
        StringBuilder md = new StringBuilder("# 일관성 검수 평가 (").append(label).append(")\n\n");
        md.append("| 방식 | 원래 위반 적중 | 심은 모순 적중 | 위반 적중 합계 | 깨끗한 과제 오탐(과제) | 심은 과제의 다른 지적 | 판정 못 함 | 과제당 토큰(입력/출력) | 과제당 비용 |\n| --- | --- | --- | --- | --- | --- | --- | --- | --- |\n");
        for (String method : List.of(CLASSIC, AGENT, PAIRS)) {
            List<Run> v = pick(runs, method, "violation"), p = pick(runs, method, "planted"), c = pick(runs, method, "clean");
            List<Run> all = runs.stream().filter(r -> r.method().equals(method)).toList();
            if (all.isEmpty()) continue;
            int gv = sum(v, Run::gold), hv = sum(v, Run::hits), gp = sum(p, Run::gold), hp = sum(p, Run::hits);
            int falseTasks = (int) c.stream().filter(r -> r.flags() > 0).count();
            int otherFlags = p.stream().mapToInt(r -> Math.max(0, r.flags() - r.hits())).sum();
            long undecided = all.stream().filter(r -> !r.decided()).count();
            double n = all.size();
            md.append(String.format(Locale.ROOT, "| %s | %d/%d | %d/%d | %d/%d | %d/%d | %d | %d | %.0f / %.0f | $%.4f |\n", method, hv, gv, hp, gp, hv + hp, gv + gp, falseTasks, c.size(), otherFlags, undecided,
                    all.stream().mapToLong(Run::inputTokens).sum() / n, all.stream().mapToLong(Run::outputTokens).sum() / n, all.stream().mapToDouble(Run::usd).sum() / n));
        }
        md.append("\n합계 비용: classic $").append(String.format(Locale.ROOT, "%.4f", total(runs, r -> r.method().equals(CLASSIC)))).append(", agent $")
                .append(String.format(Locale.ROOT, "%.4f", total(runs, r -> r.method().equals(AGENT)))).append(", pairs $")
                .append(String.format(Locale.ROOT, "%.4f", total(runs, r -> r.method().equals(PAIRS)))).append("\n\n## 과제별\n\n");
        for (Run r : runs) {
            md.append("- ").append(r.method()).append(' ').append(r.group()).append(' ').append(r.task()).append(": 적중 ").append(r.hits()).append('/').append(r.gold()).append(", 지적 ").append(r.flags())
                    .append(r.decided() ? "" : ", 판정 못 함").append(", 토큰 ").append(r.inputTokens()).append('/').append(r.outputTokens()).append('\n');
            r.notes().forEach(n -> md.append("    - ").append(n).append('\n'));
        }
        return md.toString();
    }

    static double total(List<Run> runs, Predicate<Run> which) {
        return runs.stream().filter(which).mapToDouble(Run::usd).sum();
    }
}
