package com.pair.domain.taskgen.exception;

/** 생성 작업이 더 이상 이 워커의 것이 아닐 때(heartbeat 가 끊겨 다른 워커가 이어 받았거나 이미 끝남). 이 워커는 과제를 저장하지 않고 조용히 끝난다 */
public class JobLostException extends RuntimeException {
    public JobLostException(String message) {
        super(message);
    }
}
