package com.pair.domain.taskgen.dto;

/**
 * 저장된 과제의 지적 종류와 고치는 방법(설계 AI_에이전트_도구 4절, 6절).
 * CODE 는 코드가 고치고, REWRITE 는 그 문서만 모델이 다시 쓰고, NONE 은 못 고쳐서 바로 "공개 안 함"이다.
 */
public enum FixKindDto {
    /** 작성일과 본문 날짜, 기한이 어긋남 */
    DATE(Way.CODE),
    /** 표 줄이 상한을 넘음 */
    TABLE_ROWS(Way.CODE),
    /** 소제목이 빠졌거나 빈 소제목이 있음 */
    HEADING(Way.CODE),
    /** 한 문단이 너무 길거나 목록 항목이 상한을 넘음 */
    LONG_PARAGRAPH(Way.CODE),
    /** 요구사항 번호가 겹치거나 한 줄에 둘이 붙음 */
    REQUIREMENT_FORMAT(Way.CODE),
    /** 문항별 근거 파일 표시가 틀림 */
    SOURCES(Way.CODE),
    /** 문장이나 문단을 다시 써야 함(나열 문장, 이름 파편, 요청 빠짐, 문항 문구 등) */
    REWRITE(Way.REWRITE),
    /** 정답 키 */
    ANSWER_KEY(Way.NONE),
    /** 숨은 사례 */
    HIDDEN_CASE(Way.NONE),
    /** 정답 코드, 시작 코드 */
    ANSWER_CODE(Way.NONE),
    /** CSV 숫자나 칸 */
    CSV_NUMBER(Way.NONE),
    /** 함정 설계, 파일 구성 */
    TRAP_DESIGN(Way.NONE),
    /** 자료에 없는 숫자나 사실을 새로 만들어야 하는 지적 */
    NEW_FACTS(Way.NONE);

    public enum Way { CODE, REWRITE, NONE }

    private final Way way;

    FixKindDto(Way way) {
        this.way = way;
    }

    public Way way() {
        return way;
    }
}
