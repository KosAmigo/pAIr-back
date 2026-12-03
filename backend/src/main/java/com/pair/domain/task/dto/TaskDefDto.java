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
        AiLimitsDto aiLimits,  // 없으면 null → 전역 pair.assistant.*
        String origin,  // 실전에서 은퇴해 자가진단으로 옮긴 복사본이면 "LIVE_RETIRED", 아니면 null. 회사·회차 정보는 담지 않는다
        TicketDto ticket,  // 개발(출력 비교형): 업무 티켓. 없으면 null(화면은 설명·요구사항만 보인다)
        DeliverableDto deliverable) {  // 비개발: 산출물 형태(회신 메일, 의사결정 메모 …). 개발은 null

    public static final String LIVE_RETIRED = "LIVE_RETIRED";

    /** 산출물 형태 없이 만든다 */
    public TaskDefDto(String id, String type, String title, int minutes, List<String> description, List<String> requirements,
            List<String> notes, List<String> followUps, String openFile, List<Integer> d4Minutes, List<String> requiredHeadings,
            String editableFile, AiLimitsDto aiLimits, String origin, TicketDto ticket) {
        this(id, type, title, minutes, description, requirements, notes, followUps, openFile, d4Minutes, requiredHeadings, editableFile, aiLimits, origin, ticket, null);
    }

    /** 티켓·산출물 형태 없이 만든다 */
    public TaskDefDto(String id, String type, String title, int minutes, List<String> description, List<String> requirements,
            List<String> notes, List<String> followUps, String openFile, List<Integer> d4Minutes, List<String> requiredHeadings,
            String editableFile, AiLimitsDto aiLimits, String origin) {
        this(id, type, title, minutes, description, requirements, notes, followUps, openFile, d4Minutes, requiredHeadings, editableFile, aiLimits, origin, null, null);
    }

    /** origin 없이(null) 만든다 */
    public TaskDefDto(String id, String type, String title, int minutes, List<String> description, List<String> requirements,
            List<String> notes, List<String> followUps, String openFile, List<Integer> d4Minutes, List<String> requiredHeadings,
            String editableFile, AiLimitsDto aiLimits) {
        this(id, type, title, minutes, description, requirements, notes, followUps, openFile, d4Minutes, requiredHeadings, editableFile, aiLimits, null, null, null);
    }

    /** 응시자 화면용: 복사본 자신의 id(code)와 출신을 붙인다 */
    public TaskDefDto forCopy(String copyId, String origin) {
        return new TaskDefDto(copyId, type, title, minutes, description, requirements, notes, followUps, openFile, d4Minutes,
                requiredHeadings, editableFile, aiLimits, origin, ticket, deliverable);
    }

    public boolean isDev() {
        return "dev".equals(type);
    }
}
