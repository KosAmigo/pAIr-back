package com.pair.domain.scoring.service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * 저장된 채점 결과의 점수를 다시 계산하고(갈린 체크만 바꿔) 3-1 의 6기준(순서, 점수대, P8, P5<P6, 흔들림, 판정 일치)을 낸다. AI 호출 없음.
 * 점수 다시 계산은 ScoringService.additiveItem 과 같은 식이다: 항목 점수 = max(0, round(받은 점수 합 x g) - 큰 감점 합), 결과 항목은 g 를 곱하지 않는다.
 * 리포트의 R(결과 비율)과 g 는 소수 둘째 자리로 저장돼 있어 다시 계산한 값이 저장된 총점과 1~2점 다를 수 있으므로,
 * 바꾼 점수는 (바꾼 계산 - 바꾸지 않은 계산)의 차이만 저장된 총점에 더한다.
 */
final class SplitEvalCriteria {

    private SplitEvalCriteria() {
    }

    /** 응시 한 건(회차 하나)의 점수. baseTotal 은 저장된 총점, agentTotal 은 갈린 체크를 에이전트 결과로 바꾼 총점 */
    record Unit(String attemptId, String profile, boolean dev, int run, int baseTotal, int agentTotal) {

        String task() {
            return attemptId.replaceFirst("-p\\d.*$", "");
        }
    }

    /** 다시 계산: override 는 체크 코드 → 새로 못 받은 점수(deducted) */
    static int recompute(JsonNode result, Map<String, Integer> override) {
        double g = result.path("result").path("known").asBoolean() ? 0.5 + 0.5 * result.path("result").path("ratio").asDouble() : 1.0;
        int total = 0;
        for (JsonNode item : result.path("items")) {
            boolean scaled = !"delivery".equals(item.path("key").asText());
            int raw = 0;
            int penalty = 0;
            for (JsonNode c : item.path("checks")) {
                String code = c.path("code").asText();
                if (AdditiveRubricService.isScale(code)) continue;
                int deducted = override.getOrDefault(code, c.path("deducted").asInt());
                if (AdditiveRubricService.isPenalty(code)) penalty += deducted;
                else raw += c.path("points").asInt() - deducted;
            }
            int s = scaled ? (int) Math.round(raw * g) : raw;
            total += Math.max(0, s - penalty);
        }
        return total;
    }

    /**
     * 기준 6 판정 일치: 정답 라벨이 있는 판정 체크(JUDGE, 코드가 정한 AUTO 판정 포함, 결과 R 과 G 제외)에서 최종 점수가 절반 이상이면 "보임"으로 보고 라벨과 비교한다.
     * @return {맞은 수, 비교한 수}
     */
    static int[] agreement(JsonNode result, Map<String, Boolean> labels, Map<String, Integer> override) {
        int match = 0;
        int n = 0;
        for (JsonNode item : result.path("items")) {
            for (JsonNode c : item.path("checks")) {
                String code = c.path("code").asText();
                Boolean label = labels.get(code);
                if (label == null || AdditiveRubricService.isScale(code) || AdditiveRubricService.isResult(code) || "S2".equals(code)) continue;
                int points = c.path("points").asInt();
                int deducted = override.getOrDefault(code, c.path("deducted").asInt());
                boolean shown = AdditiveRubricService.isPenalty(code) ? deducted * 2 >= points : (points - deducted) * 2 >= points;
                n++;
                if (shown == label) match++;
            }
        }
        return new int[] {match, n};
    }

    static Unit unit(JsonNode result, int run, Map<String, Integer> override) {
        String attempt = result.path("attemptId").asText();
        int base = result.path("total").asInt();
        int delta = recompute(result, override) - recompute(result, Map.of());
        return new Unit(attempt, SplitEvalSupport.profile(attempt), attempt.contains("-dev-"), run, base, base + delta);
    }

    private static final Map<String, int[]> RANGE = new LinkedHashMap<>();

    static {
        RANGE.put("p1", new int[] {0, 10});
        RANGE.put("p2", new int[] {10, 25});
        RANGE.put("p3", new int[] {25, 45});
        RANGE.put("p4", new int[] {30, 50});
        RANGE.put("p5", new int[] {30, 45});
        RANGE.put("p6", new int[] {55, 75});
        RANGE.put("p7", new int[] {85, 100});
        RANGE.put("p8", new int[] {75, 95});
        RANGE.put("p9", new int[] {35, 50});
    }

    /** 확정 점수대(3-1): 비개발 P2 0~15, P5 10~30, 개발 P4 10~30 */
    static int[] range(boolean dev, String profile) {
        if (!dev && profile.equals("p2")) return new int[] {0, 15};
        if (!dev && profile.equals("p5")) return new int[] {10, 30};
        if (dev && profile.equals("p4")) return new int[] {10, 30};
        return RANGE.get(profile);
    }

    /** 6기준 중 점수로 정해지는 5개의 한 줄 요약(판정 일치는 따로). agent 가 true 면 에이전트 반영 점수, 아니면 저장된 점수 */
    record Criteria(int orderOk, int orderOf, int rangeOk, int rangeOf, int p8Ok, int p8Of, int p5Ok, int p5Of, int maxSwing) {}

    /** 순서 기준 1(12-10 확정): 작아야 하지만, 둘 다 0점(바닥)으로 비기면 통과. 0점이 아닌 동점은 실패 */
    static boolean below(double lower, double higher) {
        return lower < higher || (lower == 0 && higher == 0);
    }

    static Criteria criteria(List<Unit> units, boolean agent) {
        Map<String, List<Unit>> byAttempt = new TreeMap<>();
        for (Unit u : units) byAttempt.computeIfAbsent(u.attemptId(), k -> new ArrayList<>()).add(u);
        Map<String, Double> avg = new TreeMap<>();
        int swing = 0;
        for (var e : byAttempt.entrySet()) {
            List<Integer> t = e.getValue().stream().map(u -> agent ? u.agentTotal() : u.baseTotal()).toList();
            avg.put(e.getKey(), t.stream().mapToInt(Integer::intValue).average().orElse(0));
            swing = Math.max(swing, java.util.Collections.max(t) - java.util.Collections.min(t));
        }
        Map<String, Map<String, Double>> byTask = new TreeMap<>();
        Map<String, Boolean> devOf = new LinkedHashMap<>();
        for (Unit u : units) {
            byTask.computeIfAbsent(u.task(), k -> new TreeMap<>()).put(u.profile(), avg.get(u.attemptId()));
            devOf.put(u.attemptId(), u.dev());
        }
        int orderOk = 0, p8Ok = 0, p5Ok = 0, p8Of = 0, p5Of = 0;
        for (var e : byTask.entrySet()) {
            Map<String, Double> p = e.getValue();
            if (p.size() < 9) continue;
            if (below(p.get("p1"), p.get("p2")) && p.get("p2") < p.get("p3") && p.get("p3") < p.get("p6") && p.get("p6") < p.get("p7") && p.get("p4") < p.get("p6")) orderOk++;
            p8Of++;
            if (p.get("p8") >= 75 && p.get("p8") <= 95) p8Ok++;
            p5Of++;
            if (p.get("p5") < p.get("p6")) p5Ok++;
        }
        int orderOf = (int) byTask.values().stream().filter(p -> p.size() >= 9).count();
        int rangeOk = 0;
        for (var e : avg.entrySet()) {
            int[] r = range(devOf.get(e.getKey()), SplitEvalSupport.profile(e.getKey()));
            if (r != null && e.getValue() >= r[0] && e.getValue() <= r[1]) rangeOk++;
        }
        return new Criteria(orderOk, orderOf, rangeOk, avg.size(), p8Ok, p8Of, p5Ok, p5Of, swing);
    }
}
