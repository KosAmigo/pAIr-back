package com.pair.domain.exam.service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalDouble;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.fasterxml.jackson.databind.JsonNode;
import com.pair.domain.attempt.repository.AttemptStateRepository;
import com.pair.domain.exam.entity.ExamParticipant;
import com.pair.domain.exam.entity.ExamSession;
import com.pair.domain.exam.entity.ProctorEvent;
import com.pair.domain.exam.repository.ExamParticipantRepository;
import com.pair.domain.exam.repository.ProctorEventRepository;

/**
 * 회차 결과 분석: 점수 분포, 순위, 역량(채점 항목)별 평균, 상·하위 비교, 감독 이벤트 요약, 포트폴리오 지표.
 * 점수는 팀원 1 채점 결과(report.json)를 읽기만 한다. 채점이 안 끝난 응시자는 점수 없이 나온다.
 * DB 조회는 대상자 1번 + 이벤트 집계 1번 + 사진 용량 합 1번 (대상자 수만큼 반복 조회하지 않는다).
 */
@Service
@Slf4j
@RequiredArgsConstructor
public class SessionResultService {
    /** 영상 스트리밍으로 감독했다면 보냈을 양 (cam-proctor 전송량 패널과 같은 가정) */
    static final long VIDEO_BITS_PER_SECOND = 1_500_000;
    private static final int BUCKET = 10;
    /** 상위·하위 비교 비율 */
    private static final double TOP_RATIO = 0.25;

    public enum State { NOT_ENTERED, WAITING, SOLVING, SUBMITTED }

    public record Row(int rank, Long participantId, String name, String email, State state, Instant enteredAt,
            Instant startedAt, Instant submittedAt, Integer score, Integer maxScore,
            Map<String, Integer> items, Map<ProctorEvent.Type, Long> events) {}

    public record Bucket(int from, int to, int count) {}

    public record Metrics(
            /* 자동 제출 처리 시각 - 종료 시각 (서버 시각 기준, 공정성 지표) */
            Long autoSubmitLagMs,
            long snapshotBytes,
            /* 시험 시간 동안 영상 스트리밍으로 보냈을 양 (응시 시작한 인원 기준) */
            long videoBytesEstimate,
            Double savedRatio) {}

    public record Result(Long sessionId, String title, ExamSession.Phase phase, int participants, int started,
            int submitted, int scored, Double average, List<Bucket> distribution, Map<String, Double> itemAverages,
            Map<String, Double> topItemAverages, Map<String, Double> bottomItemAverages,
            Map<ProctorEvent.Type, Long> eventTotals, Metrics metrics, List<Row> rows) {}

    private final ExamSessionService sessions;
    private final ExamParticipantRepository participants;
    private final ProctorEventRepository events;
    private final AttemptStateRepository attempts;
    private final ParticipantProgressService progress;
    private final Clock clock;

    @Transactional(readOnly = true)
    public Result result(Long sessionId) {
        Instant now = clock.instant();
        ExamSession s = sessions.require(sessionId);
        List<ExamParticipant> ps = participants.findBySessionIdOrderByIdAsc(sessionId);
        List<Long> ids = ps.stream().map(ExamParticipant::getId).toList();
        Map<Long, Map<ProctorEvent.Type, Long>> eventCounts = eventCounts(ids);
        Map<Long, ParticipantProgressService.Progress> states = progress.of(ps);

        List<Row> rows = new ArrayList<>();
        for (ExamParticipant p : ps) {
            ParticipantProgressService.Progress pr = states.get(p.getId());
            Score sc = score(pr);
            rows.add(new Row(0, p.getId(), p.getName(), p.getEmail(), state(p, pr), p.getEnteredAt(), pr.startedAt(),
                    pr.submittedAt(), sc.total, sc.max, sc.items, eventCounts.getOrDefault(p.getId(), Map.of())));
        }
        rows = ranked(rows);

        List<Row> scored = rows.stream().filter(r -> r.score() != null).toList();
        int topN = (int) Math.ceil(scored.size() * TOP_RATIO);
        Map<ProctorEvent.Type, Long> totals = new EnumMap<>(ProctorEvent.Type.class);
        eventCounts.values().forEach(m -> m.forEach((t, c) -> totals.merge(t, c, Long::sum)));

        int started = (int) states.values().stream().filter(ParticipantProgressService.Progress::started).count();
        return new Result(s.getId(), s.getTitle(), s.phase(now), ps.size(), started,
                (int) states.values().stream().filter(ParticipantProgressService.Progress::finished).count(), scored.size(), average(scored),
                distribution(scored), itemAverages(scored), itemAverages(scored.subList(0, topN)),
                itemAverages(scored.subList(scored.size() - topN, scored.size())), totals,
                metrics(s, ids, started), rows);
    }

    /** 엑셀에서 바로 열리도록 UTF-8 BOM + CRLF. 수식으로 해석될 수 있는 값은 막는다 (CSV 주입) */
    @Transactional(readOnly = true)
    public String csv(Long sessionId) {
        Result r = result(sessionId);
        List<String> itemKeys = new ArrayList<>(r.itemAverages().keySet());
        List<String> header = new ArrayList<>(List.of("순위", "이름", "이메일", "상태", "입장", "시작", "제출", "총점", "만점"));
        header.addAll(itemKeys);
        for (ProctorEvent.Type t : ProctorEvent.Type.values()) header.add("감독:" + eventLabel(t));

        StringBuilder sb = new StringBuilder("﻿");
        line(sb, header);
        for (Row row : r.rows()) {
            List<String> cells = new ArrayList<>(List.of(row.rank() == 0 ? "" : String.valueOf(row.rank()), row.name(),
                    row.email(), row.state().name(), str(row.enteredAt()), str(row.startedAt()), str(row.submittedAt()),
                    str(row.score()), str(row.maxScore())));
            for (String k : itemKeys) cells.add(str(row.items().get(k)));
            for (ProctorEvent.Type t : ProctorEvent.Type.values()) cells.add(String.valueOf(row.events().getOrDefault(t, 0L)));
            line(sb, cells);
        }
        return sb.toString();
    }

    /** 꾸민 엑셀(.xlsx) 결과표 */
    @Transactional(readOnly = true)
    public byte[] xlsx(Long sessionId) {
        return ParticipantWorkbookService.results(result(sessionId));
    }

    public static String cell(String v) {
        if (v == null) return "";
        String s = v;
        if (!s.isEmpty() && "=+-@\t\r".indexOf(s.charAt(0)) >= 0) s = "'" + s;
        if (s.contains(",") || s.contains("\"") || s.contains("\n") || s.contains("\r")) s = "\"" + s.replace("\"", "\"\"") + "\"";
        return s;
    }

    private static void line(StringBuilder sb, List<String> cells) {
        for (int i = 0; i < cells.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append(cell(cells.get(i)));
        }
        sb.append("\r\n");
    }

    private static String str(Object o) {
        return o == null ? "" : o.toString();
    }

    /** 결과 파일의 감독 이벤트 열 이름은 콘솔에서 쓰는 한국어 명칭으로 맞춘다. */
    static String eventLabel(ProctorEvent.Type type) {
        return switch (type) {
            case TAB_HIDDEN -> "탭 전환"; case WINDOW_BLUR -> "창 이탈"; case MOUSE_LEAVE -> "마우스 이탈";
            case PASTE -> "외부 붙여넣기"; case FULLSCREEN_EXIT -> "전체 화면 해제"; case NO_FACE -> "얼굴 없음";
            case MULTI_FACE -> "여러 얼굴"; case HEAD_TURN -> "고개 돌림"; case HEAD_DOWN -> "고개 숙임";
            case GAZE_AWAY -> "시선 이탈"; case TORSO_SHIFT -> "자세 이동"; case TORSO_TURN -> "몸 돌림";
            case HAND_MISSING -> "손 안 보임"; case HAND_MOVED -> "손 움직임"; case ARM_MOVE -> "팔 움직임";
            case PHONE -> "휴대폰"; case EXTRA_SCREEN -> "다른 화면"; case BOOK -> "책·종이";
            case PHONE_DISCONNECTED -> "휴대폰 카메라 끊김"; case CONNECTION_LOST -> "시험 화면 연결 끊김";
            case LINK_EXPIRED -> "유예 시간 초과(링크 만료)"; case LINK_RESTORED -> "담당자가 링크 복구";
            case SCREEN_STOPPED -> "화면 공유 중단"; case SCREEN_PARTIAL -> "창·탭만 공유"; case SCREEN_RESTARTED -> "화면 공유 재시작";
            case HANDS_OUT -> "두 손이 키보드·마우스 밖"; case HAND_OUT_ONE -> "한 손이 키보드·마우스 밖";
            case TABLET -> "태블릿 감지"; case NOTE -> "메모·종이 감지"; case SMARTWATCH -> "스마트워치 감지";
            case PHONE_MOVED -> "휴대폰 위치 변경"; case SUPERVISION_PAUSED -> "감독 중단(서버 장애)";
        };
    }

    private record Score(Integer total, Integer max, Map<String, Integer> items) {}

    /** 과제가 여러 개면 합산. 한 과제라도 채점이 안 끝났으면 점수 없음 */
    private Score score(ParticipantProgressService.Progress pr) {
        Map<String, String> as = pr.attempts();
        if (as.isEmpty()) return new Score(null, null, Map.of());
        int total = 0;
        int max = 0;
        Map<String, Integer> items = new LinkedHashMap<>();
        for (String attemptId : as.values()) {
            JsonNode report;
            try {
                report = attempts.readReport(attemptId);
            } catch (RuntimeException e) {
                log.warn("채점 결과를 읽지 못함: {}", attemptId, e);
                return new Score(null, null, Map.of());
            }
            if (report == null || !report.has("total")) return new Score(null, null, Map.of());
            total += report.path("total").asInt();
            max += report.path("max").asInt();
            for (JsonNode it : report.path("items")) {
                items.merge(it.path("name").asText(it.path("key").asText()), it.path("score").asInt(), Integer::sum);
            }
        }
        return new Score(total, max, items);
    }

    /** 응시 화면에서 과제를 직접 제출해도 응시 행(attempts)의 제출 시각이 채워지므로 같은 기준으로 본다 */
    private static State state(ExamParticipant p, ParticipantProgressService.Progress pr) {
        if (pr.finished()) return State.SUBMITTED;
        if (pr.started()) return State.SOLVING;
        return p.getEnteredAt() != null ? State.WAITING : State.NOT_ENTERED;
    }

    /** 같은 점수는 같은 순위 (1, 2, 2, 4). 점수 없는 응시자는 순위 0 으로 맨 뒤 */
    private static List<Row> ranked(List<Row> rows) {
        List<Row> sorted = new ArrayList<>(rows);
        sorted.sort(Comparator.comparing((Row r) -> r.score() == null).thenComparing(r -> r.score() == null ? 0 : -r.score()));
        List<Row> out = new ArrayList<>();
        Integer prev = null;
        int rank = 0;
        for (int i = 0; i < sorted.size(); i++) {
            Row r = sorted.get(i);
            if (r.score() != null && !r.score().equals(prev)) rank = i + 1;
            prev = r.score();
            out.add(new Row(r.score() == null ? 0 : rank, r.participantId(), r.name(), r.email(), r.state(), r.enteredAt(),
                    r.startedAt(), r.submittedAt(), r.score(), r.maxScore(), r.items(), r.events()));
        }
        return out;
    }

    private static Double average(List<Row> scored) {
        OptionalDouble avg = scored.stream().mapToInt(Row::score).average();
        return avg.isPresent() ? round(avg.getAsDouble()) : null;
    }

    /** 만점 대비 % 로 10점 구간 */
    private static List<Bucket> distribution(List<Row> scored) {
        int[] counts = new int[100 / BUCKET];
        for (Row r : scored) {
            int pct = r.maxScore() == null || r.maxScore() == 0 ? 0 : (int) Math.floor(100.0 * r.score() / r.maxScore());
            counts[Math.clamp(pct / BUCKET, 0, counts.length - 1)]++;
        }
        List<Bucket> out = new ArrayList<>();
        for (int i = 0; i < counts.length; i++) out.add(new Bucket(i * BUCKET, (i + 1) * BUCKET, counts[i]));
        return out;
    }

    private static Map<String, Double> itemAverages(List<Row> rows) {
        Map<String, int[]> acc = new LinkedHashMap<>();
        for (Row r : rows) r.items().forEach((k, v) -> {
            int[] a = acc.computeIfAbsent(k, x -> new int[2]);
            a[0] += v;
            a[1]++;
        });
        Map<String, Double> out = new LinkedHashMap<>();
        acc.forEach((k, a) -> out.put(k, round((double) a[0] / a[1])));
        return out;
    }

    private Map<Long, Map<ProctorEvent.Type, Long>> eventCounts(List<Long> ids) {
        if (ids.isEmpty()) return Map.of();
        Map<Long, Map<ProctorEvent.Type, Long>> out = new HashMap<>();
        for (ProctorEventRepository.TypeCount c : events.countByParticipantAndType(ids)) {
            out.computeIfAbsent(c.getParticipantId(), x -> new EnumMap<>(ProctorEvent.Type.class)).put(c.getType(), c.getCount());
        }
        return out;
    }

    private Metrics metrics(ExamSession s, List<Long> ids, int started) {
        Long lag = s.getClosedAt() == null ? null : Duration.between(s.getEndsAt(), s.getClosedAt()).toMillis();
        long snapBytes = ids.isEmpty() ? 0 : events.sumSnapshotBytes(ids);
        long seconds = Duration.between(s.getStartsAt(), s.getEndsAt()).toSeconds();
        long video = s.isProctoring() ? started * seconds * VIDEO_BITS_PER_SECOND / 8 : 0;
        Double saved = video == 0 ? null : round(1.0 - (double) snapBytes / video);
        return new Metrics(lag, snapBytes, video, saved);
    }

    private static double round(double v) {
        return Math.round(v * 1000) / 1000.0;
    }
}
