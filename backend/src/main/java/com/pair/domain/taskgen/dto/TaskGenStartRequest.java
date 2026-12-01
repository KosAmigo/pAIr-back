package com.pair.domain.taskgen.dto;

import java.util.List;

/** POST /api/admin/task-gen(직접 만들기): 기존 폼 + mode(NOW 기본/BATCH), batchDeadlineHours(BATCH 일 때만 3/6/12/24, 기본 3), threeLanguages(개발 과제를 Java·Python·C++ 세 언어로 출제, 비우면 설정을 따름) */
public record TaskGenStartRequest(String track, String topic, String trap, String usage, Integer minutes, List<String> competencies,
        String mode, Integer batchDeadlineHours, Boolean threeLanguages) {

    public TaskGenRequest toForm() {
        return new TaskGenRequest(track, topic, trap, usage, minutes, competencies, threeLanguages);
    }
}
