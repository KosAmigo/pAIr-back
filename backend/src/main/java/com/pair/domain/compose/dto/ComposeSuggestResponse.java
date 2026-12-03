package com.pair.domain.compose.dto;

import java.util.List;

public record ComposeSuggestResponse(List<Slot> slots) {

    /** task: 후보가 없으면 null. candidates: 이 칸에 고를 수 있는 후보 수(이미 고른 과제를 뺀 것) */
    public record Slot(int index, com.pair.domain.task.entity.Task.Format format, int minutes, ComposeTaskDto task, int candidates) {}
}
