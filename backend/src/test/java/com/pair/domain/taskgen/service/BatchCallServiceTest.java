package com.pair.domain.taskgen.service;

import static com.pair.domain.taskgen.service.BatchTestKit.EMPTY_REVIEW;
import static com.pair.domain.taskgen.service.BatchTestKit.await;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

import com.pair.domain.taskgen.dto.ReviewResultDto;
import com.pair.domain.taskgen.entity.TaskGenCall;
import com.pair.domain.taskgen.service.BatchTestKit.Calls;
import com.pair.domain.taskgen.service.BatchTestKit.FakeBatch;
import com.pair.domain.taskgen.service.BatchTestKit.MutableClock;
import com.pair.domain.taskgen.service.TaskPipelineService.Stage;
import com.pair.global.config.TaskGenBatchProperties;
import com.pair.infra.ai.BatchClient;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 배치 창구: 묶기, 회사별 나누기, 결과 나눠 주기, 대기 초과, 끊김·실패, 서버를 다시 켠 뒤 이어 가기 (가짜 시계·가짜 BatchClient) */
class BatchCallServiceTest {

    private final MutableClock clock = new MutableClock();
    private final FakeBatch batch = new FakeBatch();
    private final Calls calls = new Calls();
    private final AtomicInteger running = new AtomicInteger(1);
    private BatchCallService svc;
    private com.pair.domain.taskgen.repository.TaskGenJobRepository jobs;
    private final java.util.concurrent.ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor();

    @BeforeEach
    void setUp() {
        jobs = BatchTestKit.jobsRunning(running);
        svc = new BatchCallService(batch, calls.repo, jobs, TaskGenBatchProperties.defaults(), clock, "test");
    }

    @Test
    @DisplayName("취소: 보내기 전 대기 중인 요청은 바로 풀리고, 보내지 않는다")
    void canceledWhileQueuedIsReleased() {
        running.set(2);
        var f = submit("job-1", "gpt-6.2-sol", false, "a");
        await(() -> svc.queuedCount() == 1);
        when(jobs.findCanceledIds(any())).thenReturn(java.util.List.of("job-1"));
        svc.tick();
        assertThat(f.join().fallback()).isEqualTo(BatchCallService.CANCELED);
        assertThat(batch.created).isEmpty();
        assertThat(svc.queuedCount()).isZero();
    }

    @Test
    @DisplayName("취소: 배치를 보낸 뒤 기다리는 요청은 풀리고, 그 배치에 남은 요청이 없으면 공급사 배치를 취소한다. 다른 작업 요청이 남은 배치는 취소하지 않는다")
    void canceledWhileSentCancelsProviderBatchOnlyWhenEmpty() {
        running.set(1);
        var a = submit("job-1", "gpt-6.2-sol", false, "a");
        var b = submit("job-2", "gpt-6.2-sol", false, "b");
        await(() -> svc.queuedCount() == 2);
        svc.tick();
        assertThat(batch.created).hasSize(1);

        when(jobs.findCanceledIds(any())).thenReturn(java.util.List.of("job-1"));
        svc.tick();
        assertThat(a.join().fallback()).isEqualTo(BatchCallService.CANCELED);
        assertThat(b.isDone()).isFalse();
        assertThat(batch.cancelled).isEmpty();

        when(jobs.findCanceledIds(any())).thenReturn(java.util.List.of("job-1", "job-2"));
        svc.tick();
        assertThat(b.join().fallback()).isEqualTo(BatchCallService.CANCELED);
        assertThat(batch.cancelled).containsExactly("batch-1");
        assertThat(svc.sentBatchCount()).isZero();
    }

    @Test
    @DisplayName("취소: 공급사 배치 취소가 실패해도 기다림은 끝나고 창구는 정리된다")
    void providerCancelFailureStillReleases() {
        running.set(1);
        var f = submit("job-1", "gpt-6.2-sol", false, "a");
        await(() -> svc.queuedCount() == 1);
        svc.tick();
        batch.failCancel = true;
        when(jobs.findCanceledIds(any())).thenReturn(java.util.List.of("job-1"));
        svc.tick();
        assertThat(f.join().fallback()).isEqualTo(BatchCallService.CANCELED);
        assertThat(svc.sentBatchCount()).isZero();
    }

    private CompletableFuture<BatchCallService.Reply> submit(String job, String model, boolean review, String user) {
        var req = new BatchCallService.Request(job, "REVIEW", null, "h-" + job + "-" + user, 0, model, "SYS", user, ReviewResultDto.class, 1000, "low", review);
        return CompletableFuture.supplyAsync(() -> svc.submit(req), pool);
    }

    @Test
    @DisplayName("묶기 (a): 배치로 도는 작업이 모두 창구에서 기다리면 바로 보낸다(그 전에는 보내지 않는다)")
    void sendsWhenAllRunningJobsWait() {
        running.set(2);
        var f1 = submit("job-1", "gpt-6.2-sol", false, "a");
        await(() -> svc.queuedCount() == 1);
        svc.tick();
        assertThat(batch.created).isEmpty();
        var f2 = submit("job-2", "gpt-6.2-sol", false, "b");
        await(() -> svc.queuedCount() == 2);
        svc.tick();
        assertThat(batch.created).hasSize(1);
        assertThat(batch.created.getFirst().reqs()).hasSize(2);
        assertThat(f1.isDone()).isFalse();
        assertThat(f2.isDone()).isFalse();
    }

    @Test
    @DisplayName("묶기 (b): 가장 오래 기다린 요청이 60초가 되면 다른 작업이 안 와도 보낸다")
    void sendsAfterSixtySeconds() {
        running.set(3);
        submit("job-1", "gpt-6.2-sol", false, "a");
        await(() -> svc.queuedCount() == 1);
        clock.advance(Duration.ofSeconds(59));
        svc.tick();
        assertThat(batch.created).isEmpty();
        clock.advance(Duration.ofSeconds(1));
        svc.tick();
        assertThat(batch.created).hasSize(1);
    }

    @Test
    @DisplayName("회사별로 나눠 보낸다: Anthropic 한 배치, OpenAI 한 배치")
    void splitsByVendor() {
        running.set(1);
        submit("job-1", "gpt-6.2-sol", false, "a");
        submit("job-1", "claude-sonnet-5-5", true, "b");
        submit("job-1", "gpt-6.2-sol", false, "c");
        await(() -> svc.queuedCount() == 3);
        svc.tick();
        assertThat(batch.created).hasSize(2);
        assertThat(batch.created).extracting(BatchTestKit.Created::vendor).containsExactlyInAnyOrder("openai", "anthropic");
        var openai = batch.created.stream().filter(c -> c.vendor().equals("openai")).findFirst().orElseThrow();
        assertThat(openai.reqs()).hasSize(2);
        assertThat(calls.all()).hasSize(3).allSatisfy(c -> {
            assertThat(c.getStatus()).isEqualTo(TaskGenCall.PENDING);
            assertThat(c.getVia()).isEqualTo(TaskGenCall.BATCH);
            assertThat(c.getVendor()).isIn("openai", "anthropic");
        });
    }

    @Test
    @DisplayName("확인: 30초마다만 상태를 보고, 끝나면 결과를 호출마다 나눠 기다리던 스레드를 깨운다")
    void pollsAndDistributesResults() {
        running.set(1);
        var f1 = submit("job-1", "gpt-6.2-sol", false, "a");
        var f2 = submit("job-1", "gpt-6.2-sol", false, "b");
        await(() -> svc.queuedCount() == 2);
        svc.tick();
        String id = "batch-1";
        batch.finish(id);
        clock.advance(Duration.ofSeconds(10));
        svc.tick();
        assertThat(batch.statusCalls).isEmpty();
        assertThat(f1.isDone()).isFalse();
        clock.advance(Duration.ofSeconds(20));
        batch.answerFor = customId -> new BatchClient.Answer(true, EMPTY_REVIEW, 100 + customId.length(), 50, 0, "stop", null);
        svc.tick();
        assertThat(batch.statusCalls).containsExactly(id);
        var r1 = f1.join();
        var r2 = f2.join();
        assertThat(r1.answered()).isTrue();
        assertThat(r1.value()).isEqualTo(new ReviewResultDto(java.util.List.of()));
        assertThat(r1.inputTokens()).isGreaterThan(100);
        assertThat(r1.waitedMs()).isEqualTo(30_000);
        assertThat(r2.answered()).isTrue();
        assertThat(svc.sentBatchCount()).isZero();
    }

    @Test
    @DisplayName("배치 결과를 기다리는 동안 상태 확인이 성공할 때마다(아직 진행 중이어도) 그 작업의 진행 시각을 갱신한다. 확인이 안 되는 동안과 확인 간격 사이에는 갱신하지 않는다")
    void touchesProgressWhilePollingSucceeds() {
        running.set(1);
        submit("job-1", "gpt-6.2-sol", false, "a");
        await(() -> svc.queuedCount() == 1);
        svc.tick();
        clock.advance(Duration.ofSeconds(10));
        svc.tick(); // 아직 확인 간격 전: 상태를 보지 않으니 갱신도 없다
        org.mockito.Mockito.verify(jobs, org.mockito.Mockito.never()).touchProgress(any(), any());

        clock.advance(Duration.ofSeconds(20));
        svc.tick(); // 30초: 확인 성공, 아직 끝나지 않음
        org.mockito.Mockito.verify(jobs).touchProgress(java.util.List.of("job-1"), clock.instant());

        batch.failStatus = true;
        clock.advance(Duration.ofSeconds(30));
        svc.tick(); // 공급사 확인 실패: 진짜 멈춘 것과 구분할 수 없으니 갱신하지 않는다
        org.mockito.Mockito.verify(jobs, org.mockito.Mockito.times(1)).touchProgress(any(), any());
    }

    @Test
    @DisplayName("대기 상한: 품질 게이트는 10분, 생성은 20분이 넘으면 그 요청만 빼고 바로 호출로 바꾼다. 배치는 남은 요청이 모두 빠졌을 때만 취소한다")
    void waitLimitDropsOnlyThatRequest() {
        running.set(1);
        var gate = submit("job-1", "gpt-6.2-sol", true, "gate");
        var gen = submit("job-1", "gpt-6.2-sol", false, "gen");
        await(() -> svc.queuedCount() == 2);
        svc.tick();
        clock.advance(Duration.ofMinutes(10));
        svc.tick();
        assertThat(gate.join().fallback()).isEqualTo(BatchCallService.WAIT);
        assertThat(gen.isDone()).isFalse();
        assertThat(batch.cancelled).isEmpty();
        clock.advance(Duration.ofMinutes(10));
        svc.tick();
        assertThat(gen.join().fallback()).isEqualTo(BatchCallService.WAIT);
        assertThat(batch.cancelled).containsExactly("batch-1");
    }

    @Test
    @DisplayName("대기 상한을 넘겨 빠진 요청의 늦은 배치 결과는 버린다")
    void lateResultIsDiscarded() {
        running.set(1);
        var gate = submit("job-1", "gpt-6.2-sol", true, "gate");
        var gen = submit("job-1", "gpt-6.2-sol", false, "gen");
        await(() -> svc.queuedCount() == 2);
        svc.tick();
        clock.advance(Duration.ofMinutes(10));
        svc.tick();
        assertThat(gate.join().fallback()).isEqualTo(BatchCallService.WAIT);
        batch.finish("batch-1");
        clock.advance(Duration.ofSeconds(30));
        svc.tick();
        assertThat(gen.join().answered()).isTrue();
        assertThat(gate.join().answered()).isFalse();
    }

    @Test
    @DisplayName("출력 한도 끊김(finish=length / max_tokens)은 바로 호출로 바꾸고, 버려진 토큰은 알려 준다")
    void truncatedGoesDirect() {
        running.set(1);
        batch.answerFor = id -> new BatchClient.Answer(true, "{\"violations\":", 500, 16000, 0, "max_tokens", null);
        var f = submit("job-1", "claude-sonnet-5-5", false, "a");
        await(() -> svc.queuedCount() == 1);
        svc.tick();
        batch.finish("batch-1");
        clock.advance(Duration.ofSeconds(30));
        svc.tick();
        var r = f.join();
        assertThat(r.fallback()).isEqualTo(BatchCallService.LENGTH);
        assertThat(r.outputTokens()).isEqualTo(16000);
    }

    @Test
    @DisplayName("실패·만료(결과에 없음)·못 읽는 답·배치 생성 실패는 바로 호출로 바꾼다")
    void failuresGoDirect() {
        running.set(1);
        batch.answerFor = id -> id.equals("x") ? null : new BatchClient.Answer(false, "", 0, 0, 0, "none", "expired");
        var failed = submit("job-1", "gpt-6.2-sol", false, "a");
        await(() -> svc.queuedCount() == 1);
        svc.tick();
        batch.finish("batch-1");
        clock.advance(Duration.ofSeconds(30));
        svc.tick();
        assertThat(failed.join().fallback()).isEqualTo(BatchCallService.FAILED);
        assertThat(failed.join().note()).contains("stop_reason=none").contains("expired");

        batch.answerFor = id -> new BatchClient.Answer(true, "이건 JSON 이 아님", 10, 10, 0, "stop", null);
        var garbage = submit("job-1", "gpt-6.2-sol", false, "b");
        await(() -> svc.queuedCount() == 1);
        svc.tick();
        batch.finish("batch-2");
        clock.advance(Duration.ofSeconds(30));
        svc.tick();
        assertThat(garbage.join().fallback()).isEqualTo(BatchCallService.FAILED);
        assertThat(garbage.join().note()).contains("stop_reason=stop").contains("이건 JSON 이 아님"); // 9: 못 읽은 이유를 나중에 볼 수 있다

        batch.failCreate = true;
        var noBatch = submit("job-1", "gpt-6.2-sol", false, "c");
        await(() -> svc.queuedCount() == 1);
        svc.tick();
        assertThat(noBatch.join().fallback()).isEqualTo(BatchCallService.FAILED);
    }

    @Test
    @DisplayName("서버를 다시 켠 뒤: 같은 호출이 배치 id 와 함께 PENDING 으로 남아 있으면 새로 보내지 않고 그 배치를 다시 확인한다")
    void restartRechecksPendingBatch() {
        running.set(1);
        calls.repo.save(TaskGenCall.pendingBatch("row-1", "job-1", "h-job-1-a", 0, "REVIEW", null, "openai", "batch-old", Instant.parse("2026-11-25T23:00:00Z")));
        var f = submit("job-1", "gpt-6.2-sol", false, "a");
        await(() -> svc.reattachedCount() == 1); // submit 이 기록을 보고 다시 확인할 배치로 넘길 때까지
        svc.tick();
        assertThat(batch.created).isEmpty();
        assertThat(batch.statusCalls).containsExactly("batch-old");
        assertThat(f.isDone()).isFalse();
        batch.finish("batch-old");
        batch.byId.put("batch-old", new BatchTestKit.Created("openai", java.util.List.of(new BatchClient.Req("row-1", null))));
        clock.advance(Duration.ofSeconds(30));
        svc.tick();
        assertThat(f.join().answered()).isTrue();
    }

    @Test
    @DisplayName("마감: 남은 시간이 (남은 단계 × 90초 + 15분)보다 적으면 true, 마감이 없으면 false")
    void deadlineTightRule() {
        Instant now = clock.instant();
        int remaining = Stage.values().length - Stage.ANSWER.ordinal();
        long need = remaining * 90L + 15 * 60;
        assertThat(svc.deadlineTight(now.plusSeconds(need - 1), Stage.ANSWER)).isTrue();
        assertThat(svc.deadlineTight(now.plusSeconds(need + 1), Stage.ANSWER)).isFalse();
        assertThat(svc.deadlineTight(now.plusSeconds(need - 1), Stage.FILLER_REVIEW)).isFalse();
        assertThat(svc.deadlineTight(null, Stage.BLUEPRINT)).isFalse();
    }
}
