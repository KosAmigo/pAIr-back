package com.pair.domain.taskgen.exception;

/** 관리자가 작업을 취소해서 다음 모델 호출을 보내지 않고 멈출 때. 돌던 스레드는 조용히 끝난다(상태는 이미 CANCELED) */
public class JobCanceledException extends RuntimeException {
    public JobCanceledException(String jobId) {
        super("취소된 작업입니다: " + jobId);
    }
}
