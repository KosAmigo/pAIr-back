package com.pair.domain.attempt.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pair.domain.attempt.dto.AttemptStateDto;
import com.pair.domain.attempt.dto.ChatTurnStateDto;
import com.pair.domain.attempt.dto.FollowUpMetaDto;
import com.pair.domain.attempt.entity.Attempt;
import com.pair.domain.attempt.repository.AttemptRepository;
import com.pair.domain.attempt.repository.AttemptStateRepository;
import com.pair.domain.task.dto.TaskDefDto;
import com.pair.domain.task.repository.TaskDefRepository;
import com.pair.infra.ai.ModelClient;

class FollowUpQuestionServiceTest {

    private static final List<String> FIXED = List.of("고정 확인 질문", "고정 결정 질문", "고정 한계 질문");
    private static final String AI_TEXT = "중복 id는 무시하고 첫 번째 값만 남기면 됩니다. 그리고 합계는 long 으로 더하세요.";

    AttemptStateRepository store = mock(AttemptStateRepository.class);
    TaskDefRepository tasks = mock(TaskDefRepository.class);
    AttemptRepository records = mock(AttemptRepository.class);
    ModelClient models = mock(ModelClient.class);
    TransactionTemplate tx = mock(TransactionTemplate.class);
    TaskDefDto task = task("dev", FIXED);

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        when(tx.execute(any())).thenAnswer(i -> ((TransactionCallback<Object>) i.getArgument(0)).doInTransaction(null));
        when(tasks.get("t1")).thenReturn(task);
        when(tasks.hiddenFiles("t1")).thenReturn(Map.of("cases/hidden_dup_sku.in", "1 2 3", "cases/hidden_dup_sku.out", "987654321\nzebra"));
        when(tasks.visibleFiles("t1")).thenReturn(Map.of("src/Main.java", "class Main {}"));
        when(store.events("1")).thenReturn(List.of());
        when(store.readFiles("1")).thenReturn(Map.of("src/Main.java", "class Main { int x; }"));
    }

    FollowUpQuestionService service(long timeoutMs) {
        return new FollowUpQuestionService(store, tasks, records, models, tx, new ObjectMapper(), "claude-haiku-5-5", "low", timeoutMs);
    }

    static TaskDefDto task(String type, List<String> followUps) {
        return new TaskDefDto("t1", type, "과제", 30, List.of("설명"), List.of("요구"), List.of(), followUps, "src/Main.java", List.of(), List.of(), null, null);
    }

    static AttemptStateDto followUpState(Instant submittedAt) {
        return new AttemptStateDto("1", "t1", "anthropic", "m", Instant.parse("2026-12-04T00:00:00Z"), submittedAt, null, null,
                AttemptStateDto.Status.FOLLOWUP, List.of(), null, null);
    }

    /** 응시자 요청 userTurns 번, 짝수 번호는 AI 답. 5번 턴은 AI_TEXT */
    List<ChatTurnStateDto> turns(int userTurns) {
        List<ChatTurnStateDto> out = new ArrayList<>();
        for (int i = 1; i <= userTurns; i++) {
            out.add(new ChatTurnStateDto(i * 2 - 1, "user", Instant.parse("2026-12-04T00:01:00Z"), "요청 " + i, null, null, null, null, null, null));
            out.add(new ChatTurnStateDto(i * 2, "ai", Instant.parse("2026-12-04T00:02:00Z"), i == 3 ? AI_TEXT : "답 " + i, null, null, null, null, null, null));
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    void modelReturns(FollowUpQuestionService.Draft... drafts) {
        var stub = when(models.json(anyString(), anyString(), anyString(), eq(FollowUpQuestionService.Draft.class), anyInt(), any()));
        for (var d : drafts) stub = stub.thenReturn(new ModelClient.Result<>(d, 1000, 200, 0, 0, false));
    }

    static FollowUpQuestionService.Draft draft(FollowUpQuestionService.Item... items) {
        return new FollowUpQuestionService.Draft(List.of(items));
    }

    static FollowUpQuestionService.Item decision(int turn, String quote, String q) {
        return new FollowUpQuestionService.Item("DECISION", turn, quote, q);
    }

    static FollowUpQuestionService.Item check(Integer turn, String quote, String q) {
        return new FollowUpQuestionService.Item("CHECK", turn, quote, q);
    }

    @Test
    void 트랜잭션_안에서_부르면_커밋_뒤에야_생성을_시작한다() throws Exception {
        when(store.load("1")).thenReturn(followUpState(Instant.now()));
        org.springframework.transaction.support.TransactionSynchronizationManager.initSynchronization();
        try {
            service(8000).startAsync("1");
            Thread.sleep(300);
            verify(store, never()).load("1"); // 아직 커밋 전: 생성 스레드가 옛 상태를 읽으면 안 된다
            for (var s : org.springframework.transaction.support.TransactionSynchronizationManager.getSynchronizations()) s.afterCommit();
        } finally {
            org.springframework.transaction.support.TransactionSynchronizationManager.clearSynchronization();
        }
        verify(store, org.mockito.Mockito.timeout(3000).atLeastOnce()).load("1");
    }

    @Test
    void 생성에_성공하면_결정과_확인은_대화에서_뽑고_한계는_고정_질문이다() {
        when(store.turns("1")).thenReturn(turns(3));
        modelReturns(draft(
                decision(6, "답 3", "x"),
                decision(6, AI_TEXT.substring(0, 20), "#T06에서 AI가 중복 id를 무시하자고 했는데 최종 코드에서는 어떻게 했나요?"),
                check(null, null, "공개 예시 말고 따로 돌려 본 입력이 있나요?")));

        var built = service(8000).build(followUpState(Instant.now()), task, System.nanoTime());

        assertThat(built.questions()).hasSize(3);
        assertThat(built.questions().get(0)).startsWith("#T06");
        assertThat(built.questions().get(1)).isEqualTo("공개 예시 말고 따로 돌려 본 입력이 있나요?");
        assertThat(built.questions().get(2)).isEqualTo("고정 한계 질문");
        assertThat(built.meta()).extracting(FollowUpMetaDto::kind).containsExactly("DECISION", "CHECK", "LIMIT");
        assertThat(built.meta().get(0).turn()).isEqualTo(6);
        assertThat(built.meta().get(0).generated()).isTrue();
        assertThat(built.meta().get(1).turn()).isNull();
        assertThat(built.meta().get(2).generated()).isFalse();
        assertThat(built.model()).isEqualTo("claude-haiku-5-5");
        assertThat(built.inputTokens()).isEqualTo(1000);
        verify(models, times(1)).json(anyString(), anyString(), anyString(), eq(FollowUpQuestionService.Draft.class), anyInt(), any());
    }

    @Test
    void 인용이_그_턴과_다르거나_없는_턴이면_검사에_실패해_고정_질문으로_대체한다() {
        when(store.turns("1")).thenReturn(turns(3));
        var bad = draft(decision(6, "AI가 하지 않은 말입니다", "#T06 질문"), decision(99, "답 3", "#T99 질문"),
                check(4, "답 2 그리고 지어낸 말", "#T04 질문"));
        modelReturns(bad, bad);

        var built = service(8000).build(followUpState(Instant.now()), task, System.nanoTime());

        assertThat(built.questions()).containsExactly("고정 확인 질문", "고정 결정 질문", "고정 한계 질문");
        assertThat(built.meta()).allMatch(m -> !m.generated());
        verify(models, times(2)).json(anyString(), anyString(), anyString(), eq(FollowUpQuestionService.Draft.class), anyInt(), any());
        assertThat(built.inputTokens()).isEqualTo(2000);
    }

    @Test
    void 숨은_사례_이름이나_정답_값이_있으면_실패하고_한_번_더_만든다() {
        when(store.turns("1")).thenReturn(turns(3));
        String quote = AI_TEXT.substring(0, 20);
        var leakName = draft(decision(6, quote, "#T06에서 hidden_dup_sku 사례를 어떻게 처리했나요?"));
        var leakValue = draft(decision(6, quote, "#T06에서 결과가 987654321 이 나온 이유를 아나요?"));
        var ok = draft(decision(6, quote, "#T06에서 AI 제안을 어떻게 반영했나요?"));
        modelReturns(leakName, ok);

        var built = service(8000).build(followUpState(Instant.now()), task, System.nanoTime());
        assertThat(built.questions().getFirst()).isEqualTo("#T06에서 AI 제안을 어떻게 반영했나요?");
        assertThat(built.meta().getFirst().generated()).isTrue();
        // 확인 질문은 못 뽑아 고정 질문
        assertThat(built.questions().get(1)).isEqualTo("고정 확인 질문");

        var secrets = service(8000).secrets(task, List.of());
        assertThat(secrets.leaks(leakValue.questions().getFirst().question())).isTrue();
        assertThat(secrets.leaks("공개 예시 말고 다른 입력도 돌려 봤나요?")).isFalse();
        // 이 응시의 대화에 이미 나온 말은 새는 것이 아니다
        var talked = List.of(new ChatTurnStateDto(1, "ai", Instant.parse("2026-12-04T00:02:00Z"), "결과 987654321 과 hidden_dup_sku", null, null, null, null, null, null));
        var knownToApplicant = service(8000).secrets(task, talked);
        assertThat(knownToApplicant.leaks(leakValue.questions().getFirst().question())).isFalse();
        assertThat(knownToApplicant.leaks("#T06에서 hidden_dup_sku 사례를 어떻게 처리했나요?")).isFalse();
    }

    @Test
    void 시간_안에_결과가_없으면_고정_질문이다() {
        when(store.turns("1")).thenReturn(turns(3));
        when(models.json(anyString(), anyString(), anyString(), eq(FollowUpQuestionService.Draft.class), anyInt(), any())).thenAnswer(i -> {
            Thread.sleep(300);
            return new ModelClient.Result<>(draft(decision(6, "답 3", "#T06 질문"), check(null, null, "확인 질문")), 10, 10, 0, 0, false);
        });

        var built = service(100).build(followUpState(Instant.now()), task, System.nanoTime());

        assertThat(built.questions()).containsExactly("고정 확인 질문", "고정 결정 질문", "고정 한계 질문");
        assertThat(built.meta()).allMatch(m -> !m.generated());
    }

    @Test
    void 빈_답안이면_모델을_부르지_않고_고정_질문이다() {
        when(store.turns("1")).thenReturn(turns(2));

        var built = service(8000).build(followUpState(Instant.now()), task, System.nanoTime());

        assertThat(built.questions()).isEqualTo(FIXED);
        assertThat(built.model()).isNull();
        verify(models, never()).json(anyString(), anyString(), anyString(), any(), anyInt(), any());
    }

    @Test
    void 기다리다_시간이_지나면_고정_질문으로_채우고_늦게_끝난_생성은_버린다() {
        Attempt attempt = Attempt.self(7L, 1L, "m", Instant.now());
        attempt.sync(AttemptStateDto.Status.FOLLOWUP, Instant.now(), null);
        when(records.findForFollowUps(1L)).thenReturn(Optional.of(attempt));
        AttemptStateDto waiting = followUpState(Instant.now().minusSeconds(60));
        when(store.load("1")).thenReturn(waiting);
        FollowUpQuestionService svc = service(50);

        AttemptStateDto after = svc.ensureQuestions(waiting);

        assertThat(attempt.getFollowupQuestions()).contains("고정 확인 질문");
        assertThat(attempt.getFollowupMeta()).contains("\"generated\":false");
        assertThat(after).isNotNull();
        // 이미 채워졌으니 늦게 끝난 생성은 아무것도 바꾸지 못한다
        assertThat(svc.fill(1L, new FollowUpQuestionService.Built(List.of("늦은 질문"), List.of(), "m", 1, 1))).isFalse();
        assertThat(attempt.getFollowupQuestions()).doesNotContain("늦은 질문");
    }

    @Test
    void 기다리는_요청은_질문이_저장되는_순간_깨어나_폴링_간격을_기다리지_않는다() throws Exception {
        Attempt attempt = Attempt.self(7L, 1L, "m", Instant.now());
        attempt.sync(AttemptStateDto.Status.FOLLOWUP, Instant.now(), null);
        when(records.findForFollowUps(1L)).thenReturn(Optional.of(attempt));
        AttemptStateDto waiting = followUpState(Instant.now());
        AttemptStateDto ready = new AttemptStateDto("1", "t1", "p", "m", waiting.startedAt(), waiting.submittedAt(), null, null,
                AttemptStateDto.Status.FOLLOWUP, List.of(), null, List.of("만든 질문"));
        when(store.load("1")).thenReturn(ready);
        FollowUpQuestionService svc = service(8000);

        var pool = java.util.concurrent.Executors.newSingleThreadExecutor();
        try {
            long start = System.nanoTime();
            var result = pool.submit(() -> svc.ensureQuestions(waiting));
            Thread.sleep(100);
            assertThat(svc.fill(1L, new FollowUpQuestionService.Built(List.of("만든 질문"), List.of(), "m", 1, 1))).isTrue();

            assertThat(result.get(5, java.util.concurrent.TimeUnit.SECONDS).followUpQuestions()).containsExactly("만든 질문");
            assertThat(java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)).isLessThan(900);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void 옛_응시와_이미_질문이_있는_응시와_다른_단계는_그대로_돌려준다() {
        FollowUpQuestionService svc = service(50);
        AttemptStateDto withQuestions = new AttemptStateDto("1", "t1", "p", "m", Instant.now(), Instant.now(), null, null,
                AttemptStateDto.Status.FOLLOWUP, List.of(), null, List.of("q1"));
        AttemptStateDto solving = new AttemptStateDto("1", "t1", "p", "m", Instant.now(), null, null, null,
                AttemptStateDto.Status.SOLVING, List.of(), null, null);

        assertThat(svc.ensureQuestions(withQuestions)).isSameAs(withQuestions);
        assertThat(svc.ensureQuestions(solving)).isSameAs(solving);
        verify(records, never()).findForFollowUps(any());
    }

    @Test
    void 실전_응시도_같은_방식으로_채운다() {
        Attempt live = Attempt.live(5L, 1L, "m", Instant.now());
        live.sync(AttemptStateDto.Status.FOLLOWUP, Instant.now(), null);
        when(records.findForFollowUps(1L)).thenReturn(Optional.of(live));

        boolean filled = service(8000).fill(1L, new FollowUpQuestionService.Built(List.of("a", "b", "c"),
                List.of(FollowUpMetaDto.fixed("CHECK"), FollowUpMetaDto.fixed("DECISION"), FollowUpMetaDto.fixed("LIMIT")), "m", 5, 6));

        assertThat(filled).isTrue();
        assertThat(live.getFollowupGenInputTokens()).isEqualTo(5);
        assertThat(live.getFollowupQuestions()).isEqualTo("[\"a\",\"b\",\"c\"]");
    }
}
