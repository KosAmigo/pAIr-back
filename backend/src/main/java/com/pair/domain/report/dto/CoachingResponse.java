package com.pair.domain.report.dto;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * 자가진단 리포트의 코칭 칸(응시자 본인용). competency 는 역량 key(리포트 items[].key 와 같은 값).
 * 문장 칸(reason, practice, did, why, next)은 채점 때 모델이 만들어 두므로, 모델이 실패했거나 옛 리포트면 null/빈 목록이다.
 *
 * @param grow    다음에 키울 역량 1~2개
 * @param items   역량마다 한 것 → 왜 중요 → 다음엔. 문장이 없으면 빈 목록
 * @param rating  이번 응시로 바뀐 평점. 반영되지 않은 응시면 null
 * @param history 같은 사용자의 최근 응시 최대 5개(이번 응시 포함, 최신순)
 */
public record CoachingResponse(List<Grow> grow, List<Item> items, Rating rating, List<History> history) {

    public record Grow(String competency, String reason, List<String> practice, List<TaskRef> tasks) {}

    public record TaskRef(String code, String title, String track, int minutes, String origin) {}

    public record Item(String competency, String did, String why, String next) {}

    /** tier, tierBefore: 티어가 아직 없으면(배치 중 등) null */
    public record Rating(int before, int after, String tier, String tierBefore) {}

    public record History(String attemptId, String taskTitle, Instant finishedAt, Map<String, Integer> scores) {}
}
