package com.pair.domain.compose.dto;

/** task: 후보가 없으면 null. candidates: excludeTaskIds 를 뺀 후보 수 */
public record ComposeNextResponse(ComposeTaskDto task, int candidates) {}
