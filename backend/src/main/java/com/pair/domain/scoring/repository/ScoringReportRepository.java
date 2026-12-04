package com.pair.domain.scoring.repository;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.pair.domain.scoring.entity.CheckResult;
import com.pair.domain.scoring.entity.JudgeCall;
import com.pair.domain.scoring.entity.JudgeVerdict;
import com.pair.domain.scoring.entity.RubricCheck;
import com.pair.domain.scoring.entity.RubricItem;
import com.pair.domain.scoring.entity.Scoring;
import com.pair.domain.scoring.service.ScoringService;

/**
 * GET /attempts/{id}/report 의 report 칸을 만든다(가산식 응답 형식. 예시: additive-report-example.json).
 * <pre>
 * scheme           "additive" 또는 "deduct" (옛 리포트는 없음 = deduct)
 * total, max       총점, 만점(100)
 * result           가산식만. {known, ratio(R 0~1), g(0.5~1), points(결과 점수), max(30)}. known=false 면 결과를 잴 수 없어 g=1
 * items[]          {key, name, max, score(최종 항목 점수), checks[]}. score = (받은 점수 합) x g(R)(결과 항목 delivery 는 곱하지 않음) - 큰 감점
 * items[].checks[] {code, label, method(AUTO|JUDGE), points(배점, S 는 감점폭), deducted(못 받은 점수, S 는 깎은 점수), status,
 *                   earned(받은 점수. S, G 는 0), kind(GAIN|RESULT|PENALTY|SCALE), reason, evidence[], judges[]}
 *   status         AWARDED 받음, NOT_SHOWN 안 보임, SPLIT 판정 엇갈려 일부만, NO_EVIDENCE 근거 없어 인정 안 함, SKIPPED 판정 안 함,
 *                  PARTIAL 결과 R 의 일부, 감점식은 PASSED/DEDUCTED. 큰 감점(S)은 DEDUCTED(깎음)나 PASSED(해당 없음)
 *   kind=SCALE     g(R)로 줄어든 점수를 보여 주는 줄(Gu 등). deducted = 줄어든 점수. 화면에서는 항목 아래 한 줄 설명으로 쓰면 된다
 *   evidence       "#T05"(대화 턴), "후속 Q1"(후속 질문 번호), 파일 이름, 한글로 푼 이벤트("실행: 공개 3개 통과") 중 하나
 * summary          {strength, weakness, next}. 없을 수 있음(모델 실패, 체크 결과와 어긋나 뺌)
 * coachingText     자가진단만. 역량key -> {did, why, next, reason, practice[]}. 없을 수 있음
 * </pre>
 * 점수와 판정은 채점 테이블이 기준이고, 표에 없는 부분(대화 기록, 안내 문구, 숨은 테스트 결과 등)은 attempt_reports 의 JSON 에서 가져온다. 채점 기록이 없는 옛 응시는 JSON 그대로. */
@Component
@RequiredArgsConstructor
public class ScoringReportRepository {

    private final ScoringRepository scorings;
    private final CheckResultRepository results;
    private final JudgeCallRepository calls;
    private final JudgeVerdictRepository verdicts;
    private final RubricItemRepository items;
    private final RubricCheckRepository checks;
    private final PromptVersionRepository versions;
    private final ObjectMapper json;

    @Transactional(readOnly = true)
    public JsonNode overlay(long attemptId, JsonNode stored) {
        Scoring scoring = scorings.findFirstByAttemptIdAndStatusOrderByIdDesc(attemptId, "DONE").orElse(null);
        if (scoring == null) return stored;

        List<CheckResult> rs = results.findByScoringId(scoring.getId());
        Map<Long, RubricCheck> checkById = checks.findAllById(rs.stream().map(CheckResult::getCheckId).toList())
                .stream().collect(Collectors.toMap(RubricCheck::getId, c -> c));
        List<JudgeCall> cs = calls.findByScoringId(scoring.getId()).stream()
                .sorted(Comparator.comparing(JudgeCall::getId)).toList();
        Map<Long, String> judgeNames = judgeNames(cs);
        Map<Long, List<JudgeVerdict>> verdictsByResult = verdicts
                .findByResultIdIn(rs.stream().map(CheckResult::getId).toList()).stream()
                .sorted(Comparator.comparing(JudgeVerdict::getId))
                .collect(Collectors.groupingBy(JudgeVerdict::getResultId));
        Map<Long, JudgeCall> callById = cs.stream().collect(Collectors.toMap(JudgeCall::getId, c -> c));

        Map<String, List<CheckResult>> byItem = byItem(rs, checkById);

        ObjectNode report = stored != null && stored.isObject() ? ((ObjectNode) stored).deepCopy() : json.createObjectNode();
        ArrayNode itemArr = json.createArrayNode();
        int total = 0;
        int max = 0;
        for (RubricItem it : sortedItems()) {
            List<CheckResult> list = byItem.getOrDefault(it.getKey(), List.of());
            int score = itemScore(it, list);
            total += score;
            max += it.getMaxScore();
            ObjectNode itemNode = json.createObjectNode();
            itemNode.put("key", it.getKey());
            itemNode.put("name", it.getName());
            itemNode.put("max", it.getMaxScore());
            itemNode.put("score", score);
            ArrayNode checkArr = itemNode.putArray("checks");
            for (CheckResult r : list) {
                checkArr.add(checkNode(r, checkById.get(r.getCheckId()), verdictsByResult.getOrDefault(r.getId(), List.of()),
                        callById, judgeNames));
            }
            itemArr.add(itemNode);
        }
        report.put("version", 2);
        report.set("items", itemArr);
        report.put("total", total);
        report.put("max", max);
        versions.findById(scoring.getVersionId()).ifPresent(v -> report.put("promptVersion", v.getName()));
        ArrayNode callArr = report.putArray("judgeCalls");
        for (JudgeCall c : cs) {
            ObjectNode n = callArr.addObject();
            n.put("judge", judgeNames.get(c.getId()));
            n.put("model", c.getModel());
            n.put("input", c.getInputTokens());
            n.put("output", c.getOutputTokens());
            n.put("cached", c.getCachedTokens());
        }
        return report;
    }

    /**
     * 응시 목록·복기 트리용: 여러 응시의 점수만(version, total, max, items[key, name, max, score]) 한꺼번에 읽는다. overlay 를 응시마다 부르면
     * 쿼리가 응시 수만큼 늘어서, 응시 수와 상관없이 4번으로 읽는다. 점수 규칙은 overlay 와 같다.
     * 끝난 채점이 채점 표에 없는 응시는 결과에 없다.
     */
    @Transactional(readOnly = true)
    public Map<Long, ObjectNode> scores(Collection<Long> attemptIds) {
        if (attemptIds.isEmpty()) return Map.of();
        // 다시 채점한 응시는 가장 최근에 끝난 채점을 쓴다
        Map<Long, Scoring> latest = scorings.findByAttemptIdInAndStatus(attemptIds, "DONE").stream()
                .collect(Collectors.toMap(Scoring::getAttemptId, s -> s, (a, b) -> a.getId() > b.getId() ? a : b));
        if (latest.isEmpty()) return Map.of();
        Map<Long, List<CheckResult>> byScoring = results
                .findByScoringIdIn(latest.values().stream().map(Scoring::getId).toList()).stream()
                .collect(Collectors.groupingBy(CheckResult::getScoringId));
        Map<Long, RubricCheck> checkById = checks
                .findAllById(byScoring.values().stream().flatMap(List::stream).map(CheckResult::getCheckId).distinct().toList())
                .stream().collect(Collectors.toMap(RubricCheck::getId, c -> c));
        List<RubricItem> itemRows = sortedItems();

        Map<Long, ObjectNode> out = new HashMap<>();
        latest.forEach((attemptId, scoring) -> {
            Map<String, List<CheckResult>> byItem = byItem(byScoring.getOrDefault(scoring.getId(), List.of()), checkById);
            ObjectNode report = json.createObjectNode();
            report.put("version", 2);
            ArrayNode itemArr = report.putArray("items");
            int total = 0;
            int max = 0;
            for (RubricItem it : itemRows) {
                int score = itemScore(it, byItem.getOrDefault(it.getKey(), List.of()));
                total += score;
                max += it.getMaxScore();
                itemArr.addObject().put("key", it.getKey()).put("name", it.getName()).put("max", it.getMaxScore()).put("score", score);
            }
            report.put("total", total);
            report.put("max", max);
            out.put(attemptId, report);
        });
        return out;
    }

    private List<RubricItem> sortedItems() {
        return items.findAll().stream().sorted(Comparator.comparing(RubricItem::getSortOrder)).toList();
    }

    /** 항목별 체크 결과 (체크 id 순 = 기준표 순서) */
    private static Map<String, List<CheckResult>> byItem(List<CheckResult> rs, Map<Long, RubricCheck> checkById) {
        Map<String, List<CheckResult>> out = new HashMap<>();
        rs.stream().sorted(Comparator.comparing(CheckResult::getCheckId)).forEach(r ->
                out.computeIfAbsent(checkById.get(r.getCheckId()).getItemKey(), k -> new ArrayList<>()).add(r));
        return out;
    }

    private static int itemScore(RubricItem item, List<CheckResult> list) {
        return Math.max(0, item.getMaxScore() - list.stream().mapToInt(CheckResult::getDeducted).sum());
    }

    private ObjectNode checkNode(CheckResult r, RubricCheck c, List<JudgeVerdict> vs,
                                 Map<Long, JudgeCall> callById, Map<Long, String> judgeNames) {
        ObjectNode n = json.createObjectNode();
        n.put("code", c.getCode());
        n.put("label", c.getLabel());
        n.put("method", c.getMethod());
        n.put("points", c.getPoints());
        n.put("deducted", r.getDeducted());
        n.put("status", r.getStatus());
        n.put("earned", ScoringService.CheckOutcome.earnedOf(c.getCode(), c.getPoints(), r.getDeducted()));
        n.put("kind", ScoringService.CheckOutcome.kindOf(c.getCode()));
        // 근거: 걸림/받음/엇갈림은 그렇다고 한 판정의 근거, 통과/못 받음은 모든 판정의 근거, 근거 없음은 비움 (ScoringService.combine, combineAdditive 와 같은 규칙)
        Set<String> evidence = new LinkedHashSet<>();
        boolean violatedOnly = r.getStatus().equals("DEDUCTED") || r.getStatus().equals("AWARDED") || r.getStatus().equals("SPLIT");
        if (violatedOnly || r.getStatus().equals("PASSED") || r.getStatus().equals("NOT_SHOWN")) {
            for (JudgeVerdict v : vs) {
                if (!violatedOnly || (v.isViolated() && !v.getEvidences().isEmpty())) evidence.addAll(v.getEvidences());
            }
        }
        ArrayNode ev = n.putArray("evidence");
        evidence.forEach(ev::add);
        if (r.getReason() == null) n.putNull("reason");
        else n.put("reason", r.getReason());
        ArrayNode judges = n.putArray("judges");
        for (JudgeVerdict v : vs) {
            ObjectNode j = judges.addObject();
            j.put("judge", judgeNames.get(v.getJudgeCallId()));
            j.put("model", callById.get(v.getJudgeCallId()).getModel());
            j.put("violated", v.isViolated());
            j.put("count", v.getCount());
            ArrayNode jev = j.putArray("evidence");
            v.getEvidences().forEach(jev::add);
            if (v.getReason() == null) j.putNull("reason");
            else j.put("reason", v.getReason());
        }
        return n;
    }

    /** 같은 모델을 여러 번 불렀으면 model#1, model#2 로 구분한다 */
    private static Map<Long, String> judgeNames(List<JudgeCall> sortedCalls) {
        Map<String, Long> perModel = sortedCalls.stream().collect(Collectors.groupingBy(JudgeCall::getModel, Collectors.counting()));
        Map<String, Integer> seen = new HashMap<>();
        Map<Long, String> names = new HashMap<>();
        for (JudgeCall c : sortedCalls) {
            int n = seen.merge(c.getModel(), 1, Integer::sum);
            names.put(c.getId(), perModel.get(c.getModel()) > 1 ? c.getModel() + "#" + n : c.getModel());
        }
        return names;
    }
}
