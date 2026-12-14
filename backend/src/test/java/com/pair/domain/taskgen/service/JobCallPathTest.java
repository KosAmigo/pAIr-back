package com.pair.domain.taskgen.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.pair.domain.taskgen.exception.JobCanceledException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** StageCallService 를 거치지 않는 호출(번역, AI 단독 풀이, 에이전트, 마무리 수정)이 지나는 공통 취소 확인과 비용 합산 */
class JobCallPathTest {

    @AfterEach
    void tearDown() {
        JobCallService.unbind();
    }

    private static JobCallService job() {
        JobCallService job = new JobCallService("path-job", null, BatchTestKit.JSON);
        job.bind();
        return job;
    }

    @Test
    @DisplayName("작업에 묶이지 않은 스레드(테스트, 이미 만든 과제에 언어판 붙이기)에서는 취소 확인과 비용 합산이 아무 일도 하지 않는다")
    void noJobNoEffect() {
        JobCallService.checkCanceled();
        JobCallService.addCurrentCost(1.0);
    }

    @Test
    @DisplayName("취소된 작업이면 공통 확인이 JobCanceledException 을 던지고, 아니면 통과한다")
    void checkCanceledThrowsOnlyWhenCanceled() {
        JobCallService job = job();
        JobCallService.checkCanceled();
        job.canceledWhen(() -> true);
        assertThatThrownBy(JobCallService::checkCanceled).isInstanceOf(JobCanceledException.class);
    }

    @Test
    @DisplayName("공통 경로 밖 호출의 비용이 작업 비용에 합산된다")
    void costIsAddedToJob() {
        JobCallService job = job();
        JobCallService.addCurrentCost(0.25);
        JobCallService.addCurrentCost(0.5);
        assertThat(job.costUsd()).isEqualTo(0.75);
    }
}
