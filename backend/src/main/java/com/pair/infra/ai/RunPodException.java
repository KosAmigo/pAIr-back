package com.pair.infra.ai;

/** RunPod API 호출 실패. 메시지는 화면에 보여 줘도 되는 문장이다(API 키·요청 헤더 없음). status 0 은 연결 실패 */
public class RunPodException extends RuntimeException {
    private final int status;

    public RunPodException(String message, int status) {
        super(message);
        this.status = status;
    }

    public int status() {
        return status;
    }
}
