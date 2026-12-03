package com.pair.global.config;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

/** 주기 작업 스레드 수가 실제로 적용되는지(설정 이름이 틀리면 조용히 기본값 1로 돈다) */
class SchedulingLimitsTest extends ExamIntegrationTest {

    @Autowired ThreadPoolTaskScheduler scheduler;

    @Test
    void scheduledJobsShareFourThreads() {
        assertThat(scheduler.getPoolSize()).isEqualTo(4);
        assertThat(scheduler.getThreadNamePrefix()).isEqualTo("pair-sched-");
    }
}
