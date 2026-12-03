package com.pair.domain.compose.dto;

import java.util.List;
import java.util.Map;

/** slots: 직무 key → 총 시간(문자열 키) → 칸 목록 */
public record ComposeOptionsResponse(List<Job> jobs, List<Integer> totals, List<Focus> focuses,
        Map<String, Map<String, List<ComposeSlotDto>>> slots) {

    public record Job(String key, String label) {}

    public record Focus(String key, String label, String description, List<String> competencies) {}
}
