package com.pair.domain.compose.dto;

import com.pair.domain.task.entity.Task;

/** 칸 하나: 과제 형식과 시간(분) */
public record ComposeSlotDto(Task.Format format, int minutes) {}
