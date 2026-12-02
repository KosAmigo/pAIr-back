package com.pair.domain.taskgen.dto;

import java.util.List;

/**
 * POST /api/admin/task-gen/auto: topics 가 있으면 그대로 쓰고(개수가 곧 count), 없으면 서버가 미리보기와 같은 방법으로 count 개를 고른다.
 * minutesMix 가 true 면 minutes 를 무시하고 20·40·60분에 개수를 고르게 나눈다(주제마다 minutes 가 실린다).
 * usage 는 SELF(기본)/LIVE, mode 는 NOW(기본)/BATCH, batchDeadlineHours 는 BATCH 일 때만 3/6/12/24(기본 3)
 */
public record TaskGenAutoRequest(String track, Integer minutes, String usage, Integer count, String mode, Integer batchDeadlineHours,
        List<AutoTopicDto> topics, Boolean minutesMix) {

    public TaskGenAutoRequest(String track, Integer minutes, String usage, Integer count, String mode, Integer batchDeadlineHours,
            List<AutoTopicDto> topics) {
        this(track, minutes, usage, count, mode, batchDeadlineHours, topics, null);
    }
}
