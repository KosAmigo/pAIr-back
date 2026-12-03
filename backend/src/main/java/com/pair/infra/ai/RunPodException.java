package com.pair.infra.ai;

/**
 * RunPod API 호출 실패. 메시지는 화면에 그대로 보여 주는 짧은 한국어 문장이다(HTTP 코드·영어 원문·API 키 없음).
 * 원인 확인용 원문은 {@link #logDetail()} 에만 담아 서버 로그로만 쓴다. status 0 은 연결 실패
 */
public class RunPodException extends RuntimeException {
    private final int status;
    private final String logDetail;

    public RunPodException(String message, int status) {
        this(message, status, message);
    }

    public RunPodException(String message, int status, String logDetail) {
        super(message);
        this.status = status;
        this.logDetail = logDetail;
    }

    public int status() {
        return status;
    }

    /** 서버 로그용 원문(HTTP 코드·RunPod 응답 포함). 화면에는 내보내지 않는다 */
    public String logDetail() {
        return logDetail;
    }
}
