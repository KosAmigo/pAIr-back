package com.pair.domain.taskgen.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.pair.domain.taskgen.dto.FillerDto;

/** BIZ 필러 병렬 작업: 실행이 예외로 끝나면 남은 작업을 멈추고, 함께 적는 기록은 깨지지 않는다 */
class BizFillerRunTest {

    @Test
    @DisplayName("도는 필러 작업은 stop 으로 끊기고 스레드가 끝날 때까지 기다린다")
    void stopInterruptsRunningJob() throws Exception {
        BizPipelineService.FillerRun run = new BizPipelineService.FillerRun();
        CountDownLatch started = new CountDownLatch(1);
        AtomicBoolean interrupted = new AtomicBoolean();
        run.job = CompletableFuture.supplyAsync(() -> {
            started.countDown();
            try {
                Thread.sleep(60_000);
            } catch (InterruptedException e) {
                interrupted.set(true);
            }
            return new FillerDto(List.of());
        }, r -> run.thread.set(Thread.ofVirtual().start(r)));
        assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();

        run.stop();

        assertThat(interrupted).isTrue();
        assertThat(run.thread.get().isAlive()).isFalse();
        assertThat(run.job.isCancelled()).isTrue();
    }

    @Test
    @DisplayName("이미 끝난 필러 작업이나 시작 안 한 작업에는 아무 일도 하지 않는다")
    void stopIsNoopWhenDone() {
        BizPipelineService.FillerRun none = new BizPipelineService.FillerRun();
        none.stop();

        BizPipelineService.FillerRun done = new BizPipelineService.FillerRun();
        done.job = CompletableFuture.completedFuture(new FillerDto(List.of()));
        done.stop();

        assertThat(done.job.isCancelled()).isFalse();
    }
}
