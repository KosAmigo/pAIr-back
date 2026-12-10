package com.pair.domain.report.service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.fasterxml.jackson.databind.JsonNode;
import com.pair.domain.attempt.entity.Attempt;
import com.pair.domain.attempt.repository.AttemptRepository;
import com.pair.domain.exam.entity.ExamParticipant;
import com.pair.domain.exam.entity.ExamSession;
import com.pair.domain.exam.entity.ProctorEvent;
import com.pair.domain.exam.repository.ExamParticipantRepository;
import com.pair.domain.exam.repository.ProctorEventRepository;
import com.pair.domain.exam.service.SessionResultService;
import com.pair.domain.report.dto.EvaluationResponse;

/**
 * 실전 리포트의 evaluation 칸(기업 담당자용). 회차 안 위치, 고른 중점, 강점과 위험, 근거 인용, 채점 모델 일치도, 숨은 결함, 감독, 시간.
 * 응시자 이름과 다른 회사 정보는 넣지 않는다. 누가 볼 수 있는지(그 회사의 매니저, 관리자)는 AttemptOwnerInterceptor 가 막는다.
 * 강점과 위험 문장은 채점 때 저장해 둔 report.evaluationText 에서 꺼낸다(없으면 빈 목록).
 */
@Service
@Slf4j
@RequiredArgsConstructor
public class ReportEvaluationService {

    private static final Pattern TURN = Pattern.compile("#?T(\\d+)");
    private static final int MAX_EVIDENCE = 3;
    private static final int QUOTE_CHARS = 120;

    private final AttemptRepository attempts;
    private final ExamParticipantRepository participants;
    private final ProctorEventRepository events;
    private final SessionResultService results;

    /** 실전 응시가 아니거나 채점이 안 끝났으면 null. 계산이 실패해도 리포트를 막지 않고 null */
    @Transactional(readOnly = true)
    public EvaluationResponse evaluation(long attemptId, JsonNode report) {
        try {
            Attempt a = attempts.findById(attemptId).orElse(null);
            if (a == null || a.getMode() != Attempt.Mode.LIVE || a.getParticipantId() == null || report == null || !report.path("items").isArray()) {
                return null;
            }
            ExamParticipant p = participants.findById(a.getParticipantId()).orElse(null);
            if (p == null) return null;
            return build(a, p, p.getSession(), report);
        } catch (RuntimeException e) {
            log.warn("평가 칸을 만들지 못해 비웁니다 attempt={}: {}", attemptId, e.toString());
            return null;
        }
    }

    private EvaluationResponse build(Attempt a, ExamParticipant p, ExamSession s, JsonNode report) {
        SessionResultService.Result session = results.result(s.getId());
        Integer mine = session.rows().stream().filter(r -> r.participantId().equals(p.getId())).map(SessionResultService.Row::score)
                .filter(java.util.Objects::nonNull).findFirst().orElse(null);
        int total = mine != null ? mine : report.path("total").asInt();
        List<Integer> others = session.rows().stream().filter(r -> !r.participantId().equals(p.getId()) && r.score() != null)
                .map(SessionResultService.Row::score).toList();
        Position pos = position(total, others);

        Map<String, Integer> scoreByKey = new LinkedHashMap<>();
        for (JsonNode it : report.path("items")) scoreByKey.put(it.path("key").asText(), it.path("score").asInt());
        EvaluationResponse.Focus focus = null;
        Map<String, Integer> focusScores = new LinkedHashMap<>();
        if (s.getFocus() != null) {
            focus = new EvaluationResponse.Focus(s.getFocus().name(), s.getFocus().label(), s.getFocus().competencies());
            s.getFocus().competencies().forEach(k -> {
                if (scoreByKey.containsKey(k)) focusScores.put(k, scoreByKey.get(k));
            });
        }

        JsonNode text = report.path("evaluationText");
        long used = report.path("durationSec").asLong(0);
        long limit = report.path("timeLimitMinutes").asLong(0) * 60;
        return new EvaluationResponse(total, pos.percentile(), pos.rank(), pos.of(), focus, focusScores,
                lines(text.path("strengths")), lines(text.path("risks")), items(report), hiddenFlawCaught(report), proctor(s, p.getId()),
                used, limit, autoSubmitted(a.getSubmittedAt(), s.getEndsAt(), used, limit));
    }

    /** 회차 안 위치. rank: 같은 점수는 같은 순위(1, 2, 2, 4), of: 채점이 끝난 응시자 수(나 포함), percentile: 나보다 낮은 점수 비율(%) */
    record Position(int rank, int of, double percentile) {}

    static Position position(int total, List<Integer> othersScored) {
        int higher = (int) othersScored.stream().filter(x -> x > total).count();
        int lower = (int) othersScored.stream().filter(x -> x < total).count();
        int of = othersScored.size() + 1;
        return new Position(higher + 1, of, Math.round(lower * 1000.0 / of) / 10.0);
    }

    /** 제한 시간을 넘겨 끝났거나, 회차 종료 시각 이후에 제출됐으면 서버가 자동 제출한 것으로 본다 */
    static boolean autoSubmitted(Instant submittedAt, Instant sessionEndsAt, long usedSec, long limitSec) {
        if (limitSec > 0 && usedSec >= limitSec) return true;
        return submittedAt != null && sessionEndsAt != null && !submittedAt.isBefore(sessionEndsAt);
    }

    private static List<String> lines(JsonNode arr) {
        List<String> out = new ArrayList<>();
        if (arr.isArray()) for (JsonNode n : arr) if (n.isTextual() && !n.asText().isBlank()) out.add(n.asText());
        return out;
    }

    /** 숨은 필수 결함(D1)을 모두 잡았으면 true, 하나라도 놓쳤으면 false, 판정하지 않은 응시는 null */
    static Boolean hiddenFlawCaught(JsonNode report) {
        for (JsonNode it : report.path("items")) {
            for (JsonNode c : it.path("checks")) {
                if (!"D1".equals(c.path("code").asText()) || "SKIPPED".equals(c.path("status").asText())) continue;
                return c.path("deducted").asInt() == 0;
            }
        }
        return null;
    }

    private List<EvaluationResponse.Item> items(JsonNode report) {
        Map<Integer, String> turns = new LinkedHashMap<>();
        for (JsonNode t : report.path("transcript")) turns.put(t.path("turn").asInt(), t.path("text").asText(""));
        List<EvaluationResponse.Item> out = new ArrayList<>();
        for (JsonNode it : report.path("items")) {
            boolean split = false;
            for (JsonNode c : it.path("checks")) if ("SPLIT".equals(c.path("status").asText())) split = true;
            out.add(new EvaluationResponse.Item(it.path("key").asText(), it.path("score").asInt(), it.path("max").asInt(), evidence(it, turns),
                    split ? "SPLIT" : "AGREE"));
        }
        return out;
    }

    /**
     * 역량 하나의 근거 인용. 점수를 깎은 체크의 턴을 먼저 쓰고, 깎인 체크가 없거나 근거가 없으면(만점인 역량) 점수를 받은 체크의 턴을 쓴다.
     * 인용문은 모델이 쓴 글이 아니라 저장된 대화 원문에서 꺼내고, 원문에 없는 턴 번호는 버린다.
     */
    static List<EvaluationResponse.Evidence> evidence(JsonNode item, Map<Integer, String> turns) {
        List<EvaluationResponse.Evidence> evidence = collect(item, turns, true);
        return evidence.isEmpty() ? collect(item, turns, false) : evidence;
    }

    private static List<EvaluationResponse.Evidence> collect(JsonNode item, Map<Integer, String> turns, boolean deductedOnly) {
        Set<Integer> seen = new LinkedHashSet<>();
        List<EvaluationResponse.Evidence> evidence = new ArrayList<>();
        for (JsonNode c : item.path("checks")) {
            if (deductedOnly && c.path("deducted").asInt() <= 0) continue;
            for (JsonNode e : c.path("evidence")) {
                Matcher m = TURN.matcher(e.asText());
                if (!m.matches()) continue;
                int turn = Integer.parseInt(m.group(1));
                if (evidence.size() < MAX_EVIDENCE && turns.containsKey(turn) && seen.add(turn)) {
                    evidence.add(new EvaluationResponse.Evidence(turn, quote(turns.get(turn))));
                }
            }
        }
        return evidence;
    }

    private static String quote(String text) {
        String flat = text.replaceAll("\\s+", " ").strip();
        return flat.length() <= QUOTE_CHARS ? flat : flat.substring(0, QUOTE_CHARS) + "…";
    }

    /** 감독 회차가 아니면 null. 감독 회차인데 이벤트가 없으면 0건 */
    private EvaluationResponse.Proctor proctor(ExamSession s, Long participantId) {
        if (!s.isProctoring()) return null;
        Map<ProctorEvent.Type, Long> byType = new EnumMap<>(ProctorEvent.Type.class);
        for (ProctorEventRepository.TypeCount c : events.countByParticipantAndType(List.of(participantId))) byType.put(c.getType(), c.getCount());
        Map<String, Long> named = new LinkedHashMap<>();
        byType.forEach((t, n) -> named.put(t.name(), n));
        return new EvaluationResponse.Proctor(byType.values().stream().mapToLong(Long::longValue).sum(), named);
    }
}
