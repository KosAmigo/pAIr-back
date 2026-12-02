package com.pair.domain.taskgen.dto;

import java.util.List;

/**
 * POST /api/admin/task-gen/auto/preview: count 는 1~20(기본 10), minutes 는 20/40/60(기본 60), exclude 는 이미 본 주제.
 * minutesMix 가 true 면 minutes 를 무시하고 20·40·60분에 개수를 고르게 나눈다
 */
public record TaskGenPreviewRequest(String track, Integer minutes, Integer count, List<String> exclude, Boolean minutesMix) {

    public TaskGenPreviewRequest(String track, Integer minutes, Integer count, List<String> exclude) {
        this(track, minutes, count, exclude, null);
    }
}
