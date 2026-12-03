package com.pair.domain.task.dto;

/**
 * 비개발 과제의 산출물 형태. kind: MAIL_REPLY, DECISION_MEMO, ONE_PAGE_REPORT, CALC_SHEET, PLAN. file 은 응시자가 쓰는 파일 이름.
 * mail 은 MAIL_REPLY 일 때만(받는 사람·참조·제목을 코드가 채운다), 나머지는 null.
 * 옛 과제(settings 에 deliverable 이 없는 것)는 plan() 으로 본다
 */
public record DeliverableDto(String kind, String file, Mail mail) {

    public static final String PLAN_FILE = "기획안.md";

    /** 회신 메일 머리: to 는 시나리오의 요청자, cc 는 비어 있을 수 있다 */
    public record Mail(String to, String cc, String subject) {}

    /** 기획안(옛 과제의 기본) */
    public static DeliverableDto plan() {
        return new DeliverableDto("PLAN", PLAN_FILE, null);
    }

    /** 옛 과제는 편집 파일이 무엇이든 기획안 형태로 본다 */
    public static DeliverableDto planOf(String editableFile) {
        return new DeliverableDto("PLAN", editableFile == null || editableFile.isBlank() ? PLAN_FILE : editableFile, null);
    }
}
