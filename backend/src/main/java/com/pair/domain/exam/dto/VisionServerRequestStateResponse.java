package com.pair.domain.exam.dto;

/** 매니저 회차 화면용 읽기 전용 상태. NONE: 요청 없음(서버 추론 감독 아님), WAITING: 서버 준비 대기 중, READY: 준비됨 */
public record VisionServerRequestStateResponse(State state) {

    public enum State { NONE, WAITING, READY }
}
