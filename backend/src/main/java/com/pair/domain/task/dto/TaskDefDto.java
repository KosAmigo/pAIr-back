package com.pair.domain.task.dto;

import java.util.List;

/** 숨은 파일(task_files 의 HIDDEN)은 담지 않고 채점할 때만 따로 읽는다. */
public record TaskDefDto(
        String id,
        String type,
        String title,
        int minutes,
        List<String> description,
        List<String> requirements,
        List<String> notes,
        List<String> followUps,
        String openFile,
        List<Integer> d4Minutes,  // D4 환산 구간 상한(분). 예: [20,30,40,50] → 100/85/70/55, 그 이상 40
        List<String> requiredHeadings,  // 비개발: 첫 유효 결과 판정에 쓰는 필수 제목
        String editableFile,
        AiLimitsDto aiLimits) {  // 없으면 null → 전역 pair.assistant.*

    public boolean isDev() {
        return "dev".equals(type);
    }
}
