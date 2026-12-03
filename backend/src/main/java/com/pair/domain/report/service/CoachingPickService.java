package com.pair.domain.report.service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Service;

/** 코칭 리포트가 보여 줄 것을 고르는 규칙(저장소를 읽지 않는 계산). 키울 역량 고르기, 추천 과제 고르기 */
@Service
public class CoachingPickService {

    /** 반복해서 감점된 응시 하나당 더하는 가중치 (점수가 낮은 정도는 0~1) */
    static final double REPEAT_WEIGHT = 0.15;
    /** 최대 고르는 수 */
    static final int MAX_GROW = 2;
    static final int MAX_TASKS = 2;

    public record Score(String key, int score, int max) {}

    /** 추천 후보 과제(기준 과제). competencies 는 과제 settings.competencies, solved 는 이 사용자가 이미 푼(언어판 포함) 과제인지 */
    public record TaskCandidate(long id, String code, String title, String track, int minutes, String origin,
                                List<String> competencies, boolean solved) {}

    /**
     * 키울 역량 1~2개. 이번 점수가 낮은 정도(1 - 점수/만점)에 지난 응시들에서 반복 감점된 횟수 x 0.15 를 더해 큰 순서로 고른다.
     * 가장 큰 것은 항상 고르고(감점이 하나도 없어도 가장 낮은 하나), 두 번째는 신호가 있을 때(가중치 0.15 이상)만 더한다.
     *
     * @param current 이번 응시의 역량별 점수(기준표 순서)
     * @param repeats 역량 key → 지난 응시들 중 그 역량에서 감점이 있었던 응시 수
     */
    public List<String> pickGrow(List<Score> current, Map<String, Integer> repeats) {
        List<Score> ordered = new ArrayList<>(current.stream().filter(s -> s.max() > 0).toList());
        if (ordered.isEmpty()) return List.of();
        ordered.sort(Comparator.comparingDouble((Score s) -> -weight(s, repeats)));  // 정렬은 안정적이라 같으면 기준표 순서
        List<String> out = new ArrayList<>();
        out.add(ordered.getFirst().key());
        for (int i = 1; i < ordered.size() && out.size() < MAX_GROW; i++) {
            if (weight(ordered.get(i), repeats) >= REPEAT_WEIGHT) out.add(ordered.get(i).key());
        }
        return out;
    }

    private static double weight(Score s, Map<String, Integer> repeats) {
        return (1.0 - (double) s.score() / s.max()) + REPEAT_WEIGHT * repeats.getOrDefault(s.key(), 0);
    }

    /**
     * 그 역량을 보는, 아직 안 푼 공개 자가진단 과제 최대 2개. 실전에서 은퇴해 옮겨 온 기출(LIVE_RETIRED)을 먼저, 그다음 과제 번호 순.
     * 언어판은 후보에 넣지 않는다(호출하는 쪽이 기준 과제만 넘긴다)
     */
    public List<TaskCandidate> pickTasks(String competency, List<TaskCandidate> candidates) {
        return candidates.stream()
                .filter(c -> !c.solved() && c.competencies().contains(competency))
                .sorted(Comparator.comparing((TaskCandidate c) -> !"LIVE_RETIRED".equals(c.origin())).thenComparingLong(TaskCandidate::id))
                .limit(MAX_TASKS)
                .toList();
    }
}
