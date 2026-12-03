package com.pair.infra.ai;

/**
 * API 키가 없거나 AI 호출이 실패했을 때. 메시지는 로그·채점 기록·관리자 화면용이라 내부 내용(키 이름, 업체 응답)이 들어갈 수 있다.
 * 그래서 API 응답에는 일반 문구를 보낸다(ApiExceptionHandler). 응시자에게 그대로 보여 줄 안내 문구만 {@link #forUser} 로 만든다.
 */
public class AiUnavailableException extends RuntimeException {
    private final boolean forUser;

    public AiUnavailableException(String message) {
        this(message, false);
    }

    private AiUnavailableException(String message, boolean forUser) {
        super(message);
        this.forUser = forUser;
    }

    /** 내부 내용이 없는 안내 문구. API 응답에 그대로 나간다 */
    public static AiUnavailableException forUser(String message) {
        return new AiUnavailableException(message, true);
    }

    public boolean isForUser() {
        return forUser;
    }
}
