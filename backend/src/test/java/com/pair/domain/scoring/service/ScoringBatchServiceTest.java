package com.pair.domain.scoring.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pair.domain.attempt.entity.Attempt;
import com.pair.domain.attempt.repository.AttemptRepository;
import com.pair.domain.attempt.repository.AttemptStateRepository;
import com.pair.domain.grader.dto.PromptVersionStateDto;
import com.pair.domain.scoring.entity.ScoringBatch;
import com.pair.domain.scoring.repository.ScoringBatchRepository;
import com.pair.domain.scoring.repository.ScoringResultRepository;
import com.pair.infra.ai.BatchClient;
import com.pair.infra.ai.Judge;

/** 실전 시험 배치 채점 (가짜 BatchClient, 가짜 채점 서비스). 잠금 동시성은 ScoringBatchPostgresTest. */
class ScoringBatchServiceTest {

    static final Instant T0 = Instant.parse("2026-12-01T00:00:00Z");

    ScoringService scoring = mock(ScoringService.class);
    ScoringBatchRepository jobs = mock(ScoringBatchRepository.class);
    ScoringResultRepository records = mock(ScoringResultRepository.class);
    AttemptRepository attempts = mock(AttemptRepository.class);
    com.pair.domain.exam.repository.ExamParticipantRepository participants = mock(com.pair.domain.exam.repository.ExamParticipantRepository.class);
    AttemptStateRepository store = mock(AttemptStateRepository.class);
    BatchClient batch = mock(BatchClient.class);
    PlatformTransactionManager tm = mock(PlatformTransactionManager.class);
    io.micrometer.core.instrument.simple.SimpleMeterRegistry registry = new io.micrometer.core.instrument.simple.SimpleMeterRegistry();
    ScoringBatchService svc;
    final ScoringService.Calls liveCalls = (base, repeat, system, prefix, body) -> null;

    @BeforeEach
    void setUp() {
        when(tm.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        svc = new ScoringBatchService(scoring, jobs, records, attempts, participants, store, batch, new ObjectMapper(), new ScoringMetricsService(registry), tm, 10);
        setNow(T0);
        PromptVersionStateDto v = new PromptVersionStateDto("v1", "v1", null, T0, null, "규칙", Map.of());
        ScoringService.Options opt = new ScoringService.Options(v, 1);
        when(scoring.defaultOptions()).thenReturn(opt);
        when(scoring.live()).thenReturn(liveCalls);
        when(records.start(anyLong(), any())).thenReturn(5L);
        when(jobs.owned(any(), org.mockito.ArgumentMatchers.anyLong())).thenReturn(1L);
    }

    @Test
    void 임대를_잃었으면_최종_채점을_하지_않고_결과도_저장하지_않는다() {
        ScoringBatch j = job(9L);
        j.sent(1, "{\"claude\":\"b1\"}");
        when(jobs.claim(eq(9L), any(), any())).thenReturn(1);
        when(jobs.findById(9L)).thenReturn(Optional.of(j));
        when(jobs.owned(any(), org.mockito.ArgumentMatchers.anyLong())).thenReturn(0L);
        when(batch.anthropicStatus("b1")).thenReturn(status(true));
        when(batch.anthropicResults("url")).thenReturn(Map.of());
        when(scoring.evaluate(any(), anyString(), any(), any(ScoringService.Calls.class))).thenReturn(Map.of());
        svc.process(9L, new ScoringBatchService.Round());
        verify(scoring, never()).scoreWith(anyLong(), anyString(), any(), any(), any());
        verify(jobs, never()).save(any());
        assertThat(j.getStatus()).isEqualTo("WAITING");
    }

    void setNow(Instant t) {
        svc.clock = Clock.fixed(t, ZoneOffset.UTC);
    }

    ScoringBatch job() {
        return job(7L);
    }

    ScoringBatch job(long id) {
        ScoringBatch j = new ScoringBatch(id, 5L, T0, T0.plus(Duration.ofMinutes(10)));
        ReflectionTestUtils.setField(j, "id", id);
        return j;
    }

    /** 이 응시의 채점 요청 하나를 모으게 한다 */
    void collects(String attemptId) {
        Judge claude = new Judge() {
            public String name() { return "claude"; }
            public String model() { return "claude-test"; }
            public <T> Result<T> judge(String s, String p, String u, Class<T> t) { return null; }
        };
        when(scoring.evaluate(any(), eq(attemptId), any(), any(ScoringService.Calls.class))).thenAnswer(inv -> {
            ScoringService.Calls c = inv.getArgument(3);
            c.judge(claude, 1, "sys", "prefix", "body");
            return Map.of();
        });
    }

    void collectsOneRequest() {
        Judge claude = new Judge() {
            public String name() { return "claude"; }
            public String model() { return "claude-test"; }
            public <T> Result<T> judge(String s, String p, String u, Class<T> t) { return null; }
        };
        when(scoring.evaluate(any(), eq("7"), any(), any(ScoringService.Calls.class))).thenAnswer(inv -> {
            ScoringService.Calls c = inv.getArgument(3);
            c.judge(claude, 1, "sys", "prefix", "body");
            return Map.of();
        });
    }

    BatchClient.Status status(boolean done) {
        return new BatchClient.Status(done ? "ended" : "in_progress", done, done ? "url" : null, null, null, "라벨", 0, 1);
    }

    @Test
    void LIVE_응시만_배치_대상이다() {
        when(attempts.findById(1L)).thenReturn(Optional.of(Attempt.live(1L, 1L, "m", T0)));
        when(attempts.findById(2L)).thenReturn(Optional.of(Attempt.self(1L, 1L, "m", T0)));
        assertThat(svc.accepts("1")).isTrue();
        assertThat(svc.accepts("2")).isFalse();
        assertThat(svc.accepts("3")).isFalse();
    }

    @Test
    void 회차_채점_방식이_IMMEDIATE_면_배치_대상이_아니다() {
        when(attempts.findById(1L)).thenReturn(Optional.of(Attempt.live(11L, 1L, "m", T0)));
        when(attempts.findById(2L)).thenReturn(Optional.of(Attempt.live(12L, 1L, "m", T0)));
        when(participants.findScoringModeByParticipantId(11L)).thenReturn(Optional.of(com.pair.domain.exam.entity.ExamSession.ScoringMode.BATCH));
        when(participants.findScoringModeByParticipantId(12L)).thenReturn(Optional.of(com.pair.domain.exam.entity.ExamSession.ScoringMode.IMMEDIATE));
        assertThat(svc.accepts("1")).isTrue();
        assertThat(svc.accepts("2")).isFalse();
    }

    @Test
    void score_는_대상이면_배치_작업만_시작하고_아니면_바로_채점한다() {
        @SuppressWarnings("unchecked")
        org.springframework.beans.factory.ObjectProvider<ScoringBatchService> provider = mock(org.springframework.beans.factory.ObjectProvider.class);
        ScoringBatchService batchSvc = mock(ScoringBatchService.class);
        when(provider.getIfAvailable()).thenReturn(batchSvc);
        ScoringService real = mock(ScoringService.class, CALLS_REAL_METHODS);
        ReflectionTestUtils.setField(real, "liveBatches", provider);

        when(batchSvc.accepts("1")).thenReturn(true);
        real.score("1");
        verify(batchSvc).start("1"); // 바로 채점(scoreNow)은 필드가 비어 있어 불렀다면 NPE 가 났을 것

        when(batchSvc.accepts("2")).thenReturn(false);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> real.score("2")).isInstanceOf(NullPointerException.class);
        verify(batchSvc, never()).start("2");
    }

    @Test
    void 꺼져_있으면_바로_채점한다() {
        @SuppressWarnings("unchecked")
        org.springframework.beans.factory.ObjectProvider<ScoringBatchService> provider = mock(org.springframework.beans.factory.ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(null);
        ScoringService real = mock(ScoringService.class, CALLS_REAL_METHODS);
        ReflectionTestUtils.setField(real, "liveBatches", provider);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> real.score("1")).isInstanceOf(NullPointerException.class);
    }

    @Test
    void 접수하면_채점_행을_열고_마감은_10분_뒤다() {
        svc.start("7");
        ArgumentCaptor<ScoringBatch> cap = ArgumentCaptor.forClass(ScoringBatch.class);
        verify(jobs).save(cap.capture());
        ScoringBatch j = cap.getValue();
        assertThat(j.getAttemptId()).isEqualTo(7L);
        assertThat(j.getScoringId()).isEqualTo(5L);
        assertThat(j.getStatus()).isEqualTo("WAITING");
        assertThat(j.getDeadlineAt()).isEqualTo(T0.plus(Duration.ofMinutes(10)));
    }

    @Test
    void 같은_응시에_열린_작업이_있으면_새로_만들지_않는다() {
        when(jobs.existsByAttemptIdAndStatus(7L, "WAITING")).thenReturn(true);
        svc.start("7");
        verify(records, never()).start(anyLong(), any());
        verify(jobs, never()).save(any());
    }

    @Test
    void 동시에_접수돼_저장이_겹치면_방금_연_채점_행을_실패로_닫는다() {
        when(jobs.save(any())).thenThrow(new DataIntegrityViolationException("dup"));
        svc.start("7");
        verify(records).fail(eq(5L), anyString());
    }

    @Test
    void 첫_진행은_요청을_대기열에_두고_배치는_바로_만들지_않는다() {
        collectsOneRequest();
        ScoringBatch j = job();
        svc.advance(j);
        assertThat(j.getRound()).isEqualTo(1);
        assertThat(j.getOutbox()).contains("u0-claude-1");
        assertThat(j.getOutboxAt()).isEqualTo(T0);
        assertThat(j.getBatches()).isEqualTo("{}");
        verify(batch, never()).anthropicCreate(anyList());
    }

    @Test
    void 대기열이_모이는_중이면_진행은_아무것도_하지_않는다() {
        ScoringBatch j = job();
        j.queued(1, "[]", T0);
        svc.advance(j);
        verify(scoring, never()).evaluate(any(), anyString(), any(), any(ScoringService.Calls.class));
        assertThat(j.getOutbox()).isNotNull();
    }

    @Test
    void 모으는_시간이_지나면_여러_응시의_요청을_배치_하나로_보내고_작업번호를_붙인다() {
        collects("7");
        collects("8");
        ScoringBatch a = job(7L);
        ScoringBatch b = job(8L);
        svc.advance(a);
        svc.advance(b);
        when(jobs.queued(any())).thenReturn(java.util.List.of(a, b));
        when(jobs.claim(anyLong(), any(), any())).thenReturn(1);
        when(batch.anthropicCreate(anyList())).thenReturn("msgbatch_1");

        svc.collectSeconds = 60;
        setNow(T0.plusSeconds(30));
        svc.flushOutboxes();
        verify(batch, never()).anthropicCreate(anyList()); // 아직 더 모은다

        setNow(T0.plusSeconds(60));
        svc.flushOutboxes();
        @SuppressWarnings("unchecked")
        ArgumentCaptor<java.util.List<BatchClient.Req>> cap = ArgumentCaptor.forClass(java.util.List.class);
        verify(batch).anthropicCreate(cap.capture()); // 응시가 둘이어도 배치는 하나
        assertThat(cap.getValue()).extracting(BatchClient.Req::customId).containsExactly("j7_u0-claude-1", "j8_u0-claude-1");
        assertThat(a.getBatches()).contains("msgbatch_1");
        assertThat(b.getBatches()).contains("msgbatch_1");
        assertThat(a.getOutbox()).isNull();
        verify(jobs, org.mockito.Mockito.times(2)).save(any());
    }

    @Test
    void 요청이_max_requests_에_이르면_시간을_기다리지_않고_보낸다() {
        collectsOneRequest();
        ScoringBatch a = job(7L);
        svc.advance(a);
        when(jobs.queued(any())).thenReturn(java.util.List.of(a));
        when(jobs.claim(anyLong(), any(), any())).thenReturn(1);
        when(batch.anthropicCreate(anyList())).thenReturn("b1");
        svc.maxRequests = 1;
        svc.flushOutboxes();
        verify(batch).anthropicCreate(anyList());
    }

    @Test
    void 합친_배치의_결과는_작업번호로_나눠_각자의_known_에_넣는다() {
        ScoringBatch a = job(7L);
        ScoringBatch b = job(8L);
        a.sent(1, "{\"claude\":\"b1\"}");
        b.sent(1, "{\"claude\":\"b1\"}");
        when(batch.anthropicStatus("b1")).thenReturn(status(true));
        when(batch.anthropicResults("url")).thenReturn(Map.of(
                "j7_u0-claude-1", new com.fasterxml.jackson.databind.ObjectMapper().createObjectNode(),
                "j8_u0-claude-1", new com.fasterxml.jackson.databind.ObjectMapper().createObjectNode()));
        when(scoring.evaluate(any(), anyString(), any(), any(ScoringService.Calls.class))).thenReturn(Map.of());
        ScoringBatchService.Round round = new ScoringBatchService.Round();
        svc.advance(a, round);
        svc.advance(b, round);
        verify(batch).anthropicStatus("b1"); // 같은 배치의 상태와 결과는 한 번만 받는다
        verify(batch).anthropicResults("url");
        assertThat(a.getStatus()).isEqualTo("DONE");
        assertThat(b.getStatus()).isEqualTo("DONE");
    }

    @Test
    void 다른_작업이_같이_기다리는_배치는_마감이_지나도_취소하지_않는다() {
        ScoringBatch a = job(7L);
        ScoringBatch b = job(8L);
        a.sent(1, "{\"claude\":\"b1\"}");
        b.sent(1, "{\"claude\":\"b1\"}");
        when(jobs.open()).thenReturn(java.util.List.of(a, b));
        when(batch.anthropicStatus("b1")).thenReturn(status(false));
        setNow(T0.plus(Duration.ofMinutes(10)));
        svc.advance(a);
        verify(batch, never()).anthropicCancel(anyString());
        assertThat(a.getStatus()).isEqualTo("DONE");
    }

    @Test
    void 배치가_아직_안_끝났으면_기다린다() {
        ScoringBatch j = job();
        j.sent(1, "{\"claude\":\"b1\"}");
        when(batch.anthropicStatus("b1")).thenReturn(status(false));
        svc.advance(j);
        assertThat(j.getStatus()).isEqualTo("WAITING");
        assertThat(j.getRound()).isEqualTo(1);
        verify(batch, never()).anthropicCancel(anyString());
    }

    @Test
    void 결과를_받고_더_모을_요청이_없으면_batch_로_저장하고_끝낸다() {
        ScoringBatch j = job();
        j.sent(1, "{\"claude\":\"b1\"}");
        when(batch.anthropicStatus("b1")).thenReturn(status(true));
        when(batch.anthropicResults("url")).thenReturn(Map.of());
        when(scoring.evaluate(any(), eq("7"), any(), any(ScoringService.Calls.class))).thenReturn(Map.of());
        svc.advance(j);
        verify(scoring).scoreWith(eq(5L), eq("7"), any(BatchCallService.class), eq("batch"), any());
        assertThat(j.getStatus()).isEqualTo("DONE");
        assertThat(j.isFallback()).isFalse();
        assertThat(outcomes()).containsExactly(java.util.Map.entry("batch", 1.0));
    }

    /** pair_scoring_batch_total 의 outcome 별 개수. 같은 outcome 의 pair_scoring_batch_seconds 도 같은 횟수 쟀는지 함께 본다 */
    private Map<String, Double> outcomes() {
        Map<String, Double> out = new java.util.TreeMap<>();
        registry.find("pair_scoring_batch_total").counters().forEach(c -> {
            String outcome = c.getId().getTag("outcome");
            out.put(outcome, c.count());
            assertThat(registry.get("pair_scoring_batch_seconds").tag("outcome", outcome).timer().count()).isEqualTo((long) c.count());
        });
        return out;
    }

    @Test
    void 결과를_받고_요청이_더_있으면_다음_단계를_보낸다() {
        ScoringBatch j = job();
        j.sent(1, "{\"claude\":\"b1\"}");
        when(batch.anthropicStatus("b1")).thenReturn(status(true));
        when(batch.anthropicResults("url")).thenReturn(Map.of());
        collectsOneRequest();
        svc.advance(j);
        assertThat(j.getRound()).isEqualTo(2);
        assertThat(j.getOutbox()).isNotNull();
        assertThat(j.getBatches()).isEqualTo("{}");
        assertThat(j.getStatus()).isEqualTo("WAITING");
    }

    @Test
    void 마감이_지나면_안_끝난_배치를_취소하고_남은_호출은_바로_호출로_끝낸다() {
        ScoringBatch j = job();
        j.sent(1, "{\"claude\":\"b1\"}");
        when(batch.anthropicStatus("b1")).thenReturn(status(false));
        setNow(T0.plus(Duration.ofMinutes(10)));
        svc.advance(j);
        verify(batch).anthropicCancel("b1");
        verify(scoring).scoreWith(eq(5L), eq("7"), any(BatchCallService.class), eq("batch+fallback"), any());
        assertThat(j.isFallback()).isTrue();
        assertThat(j.getStatus()).isEqualTo("DONE");
        assertThat(outcomes()).containsExactly(java.util.Map.entry("fallback", 1.0));
        assertThat(registry.get("pair_scoring_batch_seconds").tag("outcome", "fallback").timer().totalTime(java.util.concurrent.TimeUnit.MINUTES)).isEqualTo(10.0);
    }

    @Test
    void 마감은_단계마다가_아니라_처음_접수_시각_기준이다() {
        ScoringBatch j = job();
        j.sent(1, "{\"claude\":\"b1\"}");
        when(batch.anthropicStatus("b1")).thenReturn(status(true));
        when(batch.anthropicResults("url")).thenReturn(Map.of());
        setNow(T0.plus(Duration.ofMinutes(11)));
        svc.advance(j);
        verify(batch, never()).anthropicCreate(anyList());
        verify(scoring).scoreWith(eq(5L), eq("7"), any(BatchCallService.class), eq("batch+fallback"), any());
    }

    @Test
    void 배치_생성이_계속_실패하면_바로_채점한다() {
        collectsOneRequest();
        when(batch.anthropicCreate(anyList())).thenThrow(new IllegalStateException("429"));
        ScoringBatch j = job();
        svc.advance(j);
        when(jobs.queued(any())).thenReturn(java.util.List.of(j));
        when(jobs.claim(anyLong(), any(), any())).thenReturn(1);
        svc.collectSeconds = 0;
        svc.flushOutboxes();
        svc.flushOutboxes();
        assertThat(j.getStatus()).isEqualTo("WAITING");
        verify(scoring, never()).scoreWith(anyLong(), anyString(), any(), any(), any());
        svc.flushOutboxes();
        verify(scoring).scoreWith(eq(5L), eq("7"), eq(liveCalls), eq("live"), any());
        assertThat(j.getStatus()).isEqualTo("DONE");
        assertThat(outcomes()).containsExactly(java.util.Map.entry("live", 1.0));
    }

    @Test
    void 바로_채점도_실패하면_응시를_ERROR_로_둔다() {
        collectsOneRequest();
        when(batch.anthropicCreate(anyList())).thenThrow(new IllegalStateException("429"));
        doThrow(new IllegalStateException("모델 실패")).when(scoring).scoreWith(anyLong(), anyString(), any(), any(), any());
        ScoringBatch j = job();
        svc.advance(j);
        when(jobs.queued(any())).thenReturn(java.util.List.of(j));
        when(jobs.claim(anyLong(), any(), any())).thenReturn(1);
        svc.collectSeconds = 0;
        svc.flushOutboxes();
        svc.flushOutboxes();
        svc.flushOutboxes();
        assertThat(j.getStatus()).isEqualTo("FAILED");
        verify(scoring).markFailed(eq("7"), any());
        assertThat(outcomes()).containsExactly(java.util.Map.entry("failed", 1.0));
    }

    @Test
    void 다른_서버가_잡은_작업은_건너뛴다() {
        when(jobs.claim(eq(9L), any(), any())).thenReturn(0);
        svc.process(9L, new ScoringBatchService.Round());
        verify(jobs, never()).findById(anyLong());
        verify(batch, never()).anthropicStatus(anyString());
    }

    @Test
    void 임대로_잡은_작업만_진행하고_끝나면_임대를_풀어_저장한다() {
        ScoringBatch j = job(9L);
        j.sent(1, "{\"claude\":\"b1\"}");
        when(jobs.claim(eq(9L), any(), any())).thenReturn(1);
        when(jobs.findById(9L)).thenReturn(Optional.of(j));
        when(batch.anthropicStatus("b1")).thenReturn(status(false));
        svc.process(9L, new ScoringBatchService.Round());
        verify(batch).anthropicStatus("b1");
        assertThat(j.getLeaseUntil()).isNull();
        verify(jobs).save(j);
    }

    @Test
    void 임대를_잡은_뒤_작업이_이미_끝났으면_진행하지_않고_임대만_푼다() {
        ScoringBatch j = job(9L);
        j.done(T0);
        when(jobs.claim(eq(9L), any(), any())).thenReturn(1);
        when(jobs.findById(9L)).thenReturn(Optional.of(j));
        svc.process(9L, new ScoringBatchService.Round());
        verify(jobs).release(9L);
        verify(batch, never()).anthropicStatus(anyString());
    }

    @Test
    void 배치로_받은_호출만_batched_로_표시한다() {
        Judge claude = new Judge() {
            public String name() { return "claude"; }
            public String model() { return "m"; }
            public <T> Result<T> judge(String s, String p, String u, Class<T> t) { return null; }
        };
        BatchCallService calls = new BatchCallService("u0", Map.of("u0-claude-1", new BatchClient.Answer(true, "{}", 1, 1, 0, "end", null)),
                new java.util.ArrayList<>(), true, batch, scoring, liveCalls);
        assertThat(calls.batched(claude, 1)).isTrue();
        assertThat(calls.batched(claude, 2)).isFalse();
    }

    @Test
    void 배치_토큰은_절반_가격으로_센다() {
        var pricing = Map.of("m", new com.pair.global.config.PairProperties.Price(1.0, 2.0));
        var props = mock(com.pair.global.config.PairProperties.class);
        when(props.pricing()).thenReturn(pricing);
        var cost = new com.pair.domain.exam.service.SessionAiCostService(null, null, null, props);
        var plain = cost.priced("m", 2, 2_000_000, 1_000_000, 0, new java.util.TreeSet<>());
        var half = cost.priced("m", 2, 2_000_000, 1_000_000, 0, 1_000_000, 500_000, new java.util.TreeSet<>());
        assertThat(plain.usd()).isEqualTo(4.0);
        assertThat(half.usd()).isEqualTo(3.0); // 배치분(입력 100만 × 1 + 출력 50만 × 2 = 2달러)이 반값이라 4 - 1
    }
}
