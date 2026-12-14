package com.pair.domain.taskgen.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pair.domain.taskgen.dto.GenCheckResultDto;
import com.pair.domain.taskgen.dto.ReviewResultDto;
import com.pair.domain.taskgen.dto.TaskGenRequest;
import com.pair.domain.taskgen.repository.TaskGenCallRepository;
import com.pair.domain.taskgen.repository.TaskGenJobRepository;
import com.pair.domain.taskgen.service.TaskGenJobService.State;
import com.pair.domain.taskgen.service.TaskPipelineService.Stage;
import com.pair.global.config.ExamIntegrationTest;
import com.pair.global.config.TaskGenProperties;
import com.pair.global.error.ConflictException;
import com.pair.infra.storage.TaskFileStorageGuard;
import java.util.List;
import com.pair.domain.taskgen.exception.TaskGenJobNotFoundException;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 생성 작업 대기열·워커·이어 가기. 공유 스프링 컨텍스트(진짜 H2 테이블)에 가짜 생성기를 끼운 서비스를 직접 만들어 쓴다.
 * 테스트마다 다른 env 이름을 써서 다른 테스트의 작업과 섞이지 않는다.
 */
class TaskGenQueueTest extends ExamIntegrationTest {

    private static final TaskGenProperties PROPS = new TaskGenProperties(null, null, null, null, null);
    private static final TaskFileStorageGuard SAFE = new TaskFileStorageGuard("s3", "jdbc:h2:mem:x");

    @Autowired TaskGenJobRepository jobRepo;
    @Autowired TaskGenCallRepository callRepo;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;

    private static String uniqueEnv() {
        return "test-" + UUID.randomUUID();
    }

    private TaskGenJobService service(DevTaskGeneratorService dev, String env, int max, boolean worker) {
        return new TaskGenJobService(dev, mock(BizTaskGeneratorService.class), SAFE, jobRepo, callRepo, json, env, max, worker);
    }

    private static TaskGenRequest form(String topic) {
        return new TaskGenRequest("DEV", topic, "경계 함정", "SELF", 60, List.of("usage"));
    }

    private static TaskGeneratorService.Outcome outcome(String code) {
        return new TaskGeneratorService.Outcome(code, true, 1, List.of(new GenCheckResultDto("컴파일", true, "ok")));
    }

    private static void await(BooleanSupplier ok) throws InterruptedException {
        for (int i = 0; i < 200; i++) {
            if (ok.getAsBoolean()) return;
            Thread.sleep(50);
        }
        throw new AssertionError("기다린 조건이 되지 않았습니다");
    }

    @Test
    @DisplayName("배치 작업 응답: 배치에 맡긴 호출을 기다리는 중이면 waitingBatch=true, deadlineAt 이 나간다(바로 생성 작업은 항상 false)")
    @SuppressWarnings("ResultOfMethodCallIgnored") // 풀어 줄 때까지만 기다리고 시간 초과 결과는 쓰지 않는다
    void waitingBatchInStatus() throws Exception {
        CountDownLatch gate = new CountDownLatch(1);
        DevTaskGeneratorService dev = mock(DevTaskGeneratorService.class);
        when(dev.generate(any(), anyLong(), any())).thenAnswer(inv -> {
            gate.await(10, TimeUnit.SECONDS);
            return outcome("w-" + UUID.randomUUID().toString().substring(0, 8));
        });
        TaskGenJobService s = service(dev, uniqueEnv(), 5, true);
        String batch = s.start(form("batch"), 1L, "BATCH", 3, null);
        String now = s.start(form("now"), 1L);
        s.tick();
        await(() -> s.status(batch).status() == State.RUNNING && s.status(now).status() == State.RUNNING);
        assertThat(s.status(batch).waitingBatch()).isFalse();
        assertThat(s.status(batch).deadlineAt()).isNotNull();
        callRepo.save(com.pair.domain.taskgen.entity.TaskGenCall.pendingBatch(UUID.randomUUID().toString(), batch, "h", 0, "REVIEW", null, "openai", "batch_1",
                java.time.Instant.now()));
        callRepo.save(com.pair.domain.taskgen.entity.TaskGenCall.pendingBatch(UUID.randomUUID().toString(), now, "h", 0, "REVIEW", null, "openai", "batch_2",
                java.time.Instant.now()));
        assertThat(s.status(batch).waitingBatch()).isTrue();
        assertThat(s.status(now).waitingBatch()).isFalse();
        gate.countDown();
        await(() -> s.status(batch).status() == State.DONE);
        assertThat(s.status(batch).waitingBatch()).isFalse();
    }

    @Test
    @DisplayName("진행 알림이 단계 키, 시도, 세부, 다시 도는 단계로 저장되고 응답에 직군별 단계 계획이 같이 나간다. 배치 결과를 기다리면 세부가 결과 기다리는 중")
    @SuppressWarnings("ResultOfMethodCallIgnored")
    void structuredStepInStatus() throws Exception {
        CountDownLatch gate = new CountDownLatch(1);
        DevTaskGeneratorService dev = mock(DevTaskGeneratorService.class);
        when(dev.generate(any(), anyLong(), any())).thenAnswer(inv -> {
            java.util.function.Consumer<com.pair.domain.taskgen.dto.GenStepDto> onStep = inv.getArgument(2);
            onStep.accept(new com.pair.domain.taskgen.dto.GenStepDto(com.pair.domain.taskgen.entity.GenStep.TRANSLATE, "언어판 번역 중: C++ 2/3", 2, "C++ 2/3",
                    List.of(com.pair.domain.taskgen.entity.GenStep.WRITING, com.pair.domain.taskgen.entity.GenStep.ANSWER)));
            gate.await(10, TimeUnit.SECONDS);
            return outcome("s-" + UUID.randomUUID().toString().substring(0, 8));
        });
        TaskGenJobService s = service(dev, uniqueEnv(), 5, true);
        String id = s.start(form("steps"), 1L, "BATCH", 3, null);
        s.tick();
        await(() -> "TRANSLATE".equals(s.status(id).stepKey()));
        var st = s.status(id);
        assertThat(st.step()).isEqualTo("언어판 번역 중: C++ 2/3");
        assertThat(st.attempt()).isEqualTo(2);
        assertThat(st.stepDetail()).isEqualTo("C++ 2/3");
        assertThat(st.redoKeys()).containsExactly("WRITING", "ANSWER");
        assertThat(st.steps()).extracting(com.pair.domain.taskgen.dto.StepPlanDto::key)
                .containsExactly("BLUEPRINT", "WRITING", "CODE", "ANSWER", "FILLER", "CODE_CHECK", "GATE", "SOLO", "TRANSLATE", "SAVE");
        assertThat(st.steps()).extracting(com.pair.domain.taskgen.dto.StepPlanDto::group)
                .containsExactly("BUILD", "BUILD", "BUILD", "BUILD", "BUILD", "CHECK", "CHECK", "CHECK", "CHECK", "SAVE");
        callRepo.save(com.pair.domain.taskgen.entity.TaskGenCall.pendingBatch(UUID.randomUUID().toString(), id, "h", 0, "REVIEW", null, "openai", "batch_9",
                java.time.Instant.now()));
        assertThat(s.status(id).stepDetail()).isEqualTo("결과 기다리는 중");
        gate.countDown();
        await(() -> s.status(id).status() == State.DONE);
    }

    @Test
    @DisplayName("응답에 startedAt 과 lastProgressAt 이 나간다: 대기 중엔 둘 다 없고, 단계가 바뀔 때마다 lastProgressAt 이 갱신되며, 옛 작업(기록 없음)은 startedAt 으로 대신한다")
    @SuppressWarnings("ResultOfMethodCallIgnored")
    void progressTimesInStatus() throws Exception {
        CountDownLatch gate = new CountDownLatch(1);
        CountDownLatch stepped = new CountDownLatch(1);
        DevTaskGeneratorService dev = mock(DevTaskGeneratorService.class);
        when(dev.generate(any(), anyLong(), any())).thenAnswer(inv -> {
            java.util.function.Consumer<com.pair.domain.taskgen.dto.GenStepDto> onStep = inv.getArgument(2);
            onStep.accept(new com.pair.domain.taskgen.dto.GenStepDto(com.pair.domain.taskgen.entity.GenStep.WRITING, "글 쓰는 중", 1, null, List.of()));
            stepped.countDown();
            gate.await(10, TimeUnit.SECONDS);
            return outcome("p-" + UUID.randomUUID().toString().substring(0, 8));
        });
        TaskGenJobService s = service(dev, uniqueEnv(), 5, true);
        String id = s.start(form("progress"), 1L);
        assertThat(s.status(id).startedAt()).isNull();
        assertThat(s.status(id).lastProgressAt()).isNull();

        s.tick();
        assertThat(stepped.await(10, TimeUnit.SECONDS)).isTrue();
        await(() -> "WRITING".equals(s.status(id).stepKey()));
        var running = s.status(id);
        assertThat(running.startedAt()).isNotNull();
        assertThat(running.lastProgressAt()).isAfterOrEqualTo(running.startedAt());

        // 진행 기록이 없는 옛 작업은 시작 시각으로 대신한다
        jdbc.update("update task_gen_jobs set progress_at = null where id = ?", id);
        assertThat(s.status(id).lastProgressAt()).isEqualTo(s.status(id).startedAt());
        gate.countDown();
        await(() -> s.status(id).status() == State.DONE);
    }

    @Test
    @DisplayName("진행 시각 갱신은 지정한 실행 중 작업만 바꾼다(대기, 끝난 작업, 지정하지 않은 작업은 그대로)")
    void touchProgressOnlyRunningAndNamed() throws Exception {
        CountDownLatch gate = new CountDownLatch(1);
        DevTaskGeneratorService dev = mock(DevTaskGeneratorService.class);
        when(dev.generate(any(), anyLong(), any())).thenAnswer(inv -> {
            gate.await(10, TimeUnit.SECONDS);
            return outcome("t-" + UUID.randomUUID().toString().substring(0, 8));
        });
        TaskGenJobService s = service(dev, uniqueEnv(), 1, true);
        String running = s.start(form("running"), 1L);
        String queued = s.start(form("queued"), 1L);
        String other = s.start(form("other"), 1L);
        s.tick();
        await(() -> s.status(running).status() == State.RUNNING);
        java.time.Instant at = java.time.Instant.parse("2030-01-01T00:00:00Z");

        assertThat(jobRepo.touchProgress(List.of(running, queued), at)).isEqualTo(1);

        assertThat(s.status(running).lastProgressAt()).isEqualTo(at);
        assertThat(s.status(queued).lastProgressAt()).isNull();
        assertThat(s.status(other).lastProgressAt()).isNull();
        gate.countDown();
        await(() -> s.status(running).status() == State.DONE);
        assertThat(jobRepo.touchProgress(List.of(running), at.plusSeconds(1))).isZero();
    }

    @Test
    @DisplayName("비개발 작업의 단계 계획은 9단계(문항 있음, 시작 코드와 번역 없음), 이름에 가운데점이 없다")
    void bizStepPlan() {
        var biz = new TaskGenRequest("BIZ", "캠페인", "지표", "SELF", 60, List.of("usage"));
        TaskGenJobService s = service(mock(DevTaskGeneratorService.class), uniqueEnv(), 5, false);
        var steps = s.status(s.start(biz, 1L)).steps();
        assertThat(steps).extracting(com.pair.domain.taskgen.dto.StepPlanDto::key)
                .containsExactly("BLUEPRINT", "FILLER", "WRITING", "QUESTIONS", "ANSWER", "CODE_CHECK", "GATE", "SOLO", "SAVE");
        assertThat(steps).extracting(com.pair.domain.taskgen.dto.StepPlanDto::name).noneMatch(n -> n.contains("\u00b7"));
    }

    @Test
    @DisplayName("상한 2에 3개를 넣으면 2개 RUNNING, 1개 QUEUED(순번 1). 하나가 끝나면 세 번째가 시작한다")
    @SuppressWarnings("ResultOfMethodCallIgnored") // 풀어 줄 때까지만 기다리고 시간 초과 결과는 쓰지 않는다
    void queueRespectsLimit() throws Exception {
        CountDownLatch gate = new CountDownLatch(1);
        DevTaskGeneratorService dev = mock(DevTaskGeneratorService.class);
        when(dev.generate(any(), anyLong(), any())).thenAnswer(inv -> {
            gate.await(10, TimeUnit.SECONDS);
            return outcome("q-" + UUID.randomUUID().toString().substring(0, 8));
        });
        TaskGenJobService s = service(dev, uniqueEnv(), 2, true);

        String a = s.start(form("a"), 1L);
        String b = s.start(form("b"), 1L);
        String c = s.start(form("c"), 1L);
        assertThat(s.status(a).status()).isEqualTo(State.QUEUED);
        assertThat(s.status(c).queuePosition()).isEqualTo(3);

        s.tick();
        assertThat(s.status(a).status()).isEqualTo(State.RUNNING);
        assertThat(s.status(b).status()).isEqualTo(State.RUNNING);
        assertThat(s.status(c).status()).isEqualTo(State.QUEUED);
        assertThat(s.status(c).queuePosition()).isEqualTo(1);
        assertThat(s.status(c).topic()).isEqualTo("c");

        s.tick();
        assertThat(s.status(c).status()).isEqualTo(State.QUEUED);

        gate.countDown();
        await(() -> s.status(a).status() == State.DONE && s.status(b).status() == State.DONE);
        s.tick();
        await(() -> s.status(c).status() == State.DONE);
        assertThat(s.status(c).taskCode()).startsWith("q-");
        assertThat(s.status(c).checks()).hasSize(1);
        assertThat(s.status(c).passed()).isTrue();
    }

    @Test
    @DisplayName("다른 env 의 작업은 줍지 않고, 워커를 끄면 아무것도 줍지 않는다")
    void envAndWorkerSwitch() {
        DevTaskGeneratorService dev = mock(DevTaskGeneratorService.class);
        when(dev.generate(any(), anyLong(), any())).thenReturn(outcome("env-1"));
        TaskGenJobService mine = service(dev, uniqueEnv(), 5, true);
        TaskGenJobService other = service(dev, uniqueEnv(), 5, true);
        TaskGenJobService off = service(dev, "x", 5, false);

        String id = mine.start(form("x"), 1L);
        other.tick();
        assertThat(mine.status(id).status()).isEqualTo(State.QUEUED);
        assertThat(other.active()).isEmpty();

        TaskGenJobService sameEnvOff = service(dev, jobRepo.findById(id).orElseThrow().getEnv(), 5, false);
        sameEnvOff.tick();
        off.tick();
        assertThat(mine.status(id).status()).isEqualTo(State.QUEUED);

        mine.tick();
        assertThat(mine.status(id).status()).isNotEqualTo(State.QUEUED);
    }

    @Test
    @DisplayName("heartbeat 가 오래 끊긴 RUNNING 작업은 QUEUED 로 돌아와 다시 실행되고, 저장된 모델 호출은 다시 부르지 않는다")
    @SuppressWarnings("ResultOfMethodCallIgnored") // 풀어 줄 때까지만 기다리고 시간 초과 결과는 쓰지 않는다
    void staleJobResumesWithoutCallingModelAgain() throws Exception {
        String env = uniqueEnv();
        var ai = new TaskPipelineServiceTest.StageAi().add(ReviewResultDto.class, new ReviewResultDto(List.of()));
        CountDownLatch stuck = new CountDownLatch(1);
        // 첫 서버: 모델을 한 번 부르고(저장됨) 멈춘다(서버가 꺼진 것처럼). 둘째 서버: 같은 호출을 하고 끝낸다
        DevTaskGeneratorService dev1 = mock(DevTaskGeneratorService.class);
        when(dev1.generate(any(), anyLong(), any())).thenAnswer(inv -> {
            new StageCallService(ai, PROPS, true).call(Stage.BLUEPRINT, "system", "user", ReviewResultDto.class);
            stuck.await(10, TimeUnit.SECONDS);
            throw new IllegalStateException("꺼진 서버라 이 결과는 쓰이지 않는다");
        });
        DevTaskGeneratorService dev2 = mock(DevTaskGeneratorService.class);
        when(dev2.generate(any(), anyLong(), any())).thenAnswer(inv -> {
            var calls = new StageCallService(ai, PROPS, true);
            calls.call(Stage.BLUEPRINT, "system", "user", ReviewResultDto.class);
            assertThat(JobCallService.current().reusedCount()).isEqualTo(1);
            return outcome("resumed-1");
        });
        TaskGenJobService first = service(dev1, env, 1, true);
        TaskGenJobService second = service(dev2, env, 1, true);

        String id = first.start(form("resume"), 1L);
        first.tick();
        await(() -> !callRepo.findByJobId(id).isEmpty());
        assertThat(ai.models).hasSize(1);

        second.tick();
        assertThat(first.status(id).status()).isEqualTo(State.RUNNING);

        jdbc.update("update task_gen_jobs set heartbeat_at = ? where id = ?",
                java.sql.Timestamp.from(java.time.Instant.now().minus(TaskGenJobService.STALE_AFTER).minusSeconds(60)), id);
        second.tick();
        await(() -> second.status(id).status() == State.DONE);

        assertThat(second.status(id).taskCode()).isEqualTo("resumed-1");
        assertThat(ai.models).as("저장된 호출을 써서 모델을 다시 부르지 않음").hasSize(1);
        verify(dev1, times(1)).generate(any(), anyLong(), any());
        verify(dev2, times(1)).generate(any(), anyLong(), any());
        stuck.countDown(); // 꺼졌던 서버의 스레드가 늦게 끝나도 결과를 덮어쓰지 못한다
        Thread.sleep(300);
        assertThat(second.status(id).status()).isEqualTo(State.DONE);
        assertThat(second.status(id).error()).isNull();
    }

    @Test
    @DisplayName("heartbeat 가 끊겨 다른 워커가 이어 받으면 옛 워커는 저장하지 않아 과제가 한 번만 저장된다")
    void twoWorkersSaveOnce() throws Exception {
        String env = uniqueEnv();
        CountDownLatch gate = new CountDownLatch(1);
        java.util.concurrent.atomic.AtomicInteger saved = new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.atomic.AtomicInteger lost = new java.util.concurrent.atomic.AtomicInteger();
        // 저장 직전의 확인(TaskGeneratorService 가 하는 것)을 흉내 낸다
        org.mockito.stubbing.Answer<TaskGeneratorService.Outcome> answer = inv -> {
            gate.await(10, TimeUnit.SECONDS);
            if (!JobCallService.current().mayStore()) {
                lost.incrementAndGet();
                throw new com.pair.domain.taskgen.exception.JobLostException("넘어감");
            }
            return outcome("once-" + saved.incrementAndGet());
        };
        DevTaskGeneratorService dev1 = mock(DevTaskGeneratorService.class);
        DevTaskGeneratorService dev2 = mock(DevTaskGeneratorService.class);
        when(dev1.generate(any(), anyLong(), any())).thenAnswer(answer);
        when(dev2.generate(any(), anyLong(), any())).thenAnswer(answer);
        TaskGenJobService first = service(dev1, env, 1, true);
        TaskGenJobService second = service(dev2, env, 1, true);

        String id = first.start(form("twice"), 1L);
        first.tick();
        await(() -> first.status(id).status() == State.RUNNING);
        jdbc.update("update task_gen_jobs set heartbeat_at = ? where id = ?", java.sql.Timestamp.from(java.time.Instant.now().minus(TaskGenJobService.STALE_AFTER).minusSeconds(60)), id);
        second.tick();
        await(() -> second.status(id).status() == State.RUNNING);
        gate.countDown();
        await(() -> second.status(id).status() == State.DONE);
        await(() -> lost.get() == 1);

        assertThat(saved.get()).as("과제는 한 번만 저장").isEqualTo(1);
        assertThat(second.status(id).taskCode()).isEqualTo("once-1");
        assertThat(second.status(id).error()).isNull();
    }

    @Test
    @DisplayName("이미 과제가 저장된 작업(task_code 있음)은 다시 저장하지 않는다")
    void doesNotStoreAgainWhenTaskCodeExists() throws Exception {
        DevTaskGeneratorService dev = mock(DevTaskGeneratorService.class);
        java.util.concurrent.atomic.AtomicBoolean mayStore = new java.util.concurrent.atomic.AtomicBoolean(true);
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch gate = new CountDownLatch(1);
        when(dev.generate(any(), anyLong(), any())).thenAnswer(inv -> {
            entered.countDown();
            gate.await(10, TimeUnit.SECONDS);
            mayStore.set(JobCallService.current().mayStore());
            return outcome("x-" + UUID.randomUUID().toString().substring(0, 8));
        });
        TaskGenJobService s = service(dev, uniqueEnv(), 1, true);
        String id = s.start(form("coded"), 1L);
        s.tick();
        // 생성이 시작된 뒤에 과제 코드를 넣는다. RUNNING만 보고 넣으면 작업이 시작하자마자 "이미 저장된 작업"으로 끝나 생성이 불리지 않는다
        assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();
        jdbc.update("update task_gen_jobs set task_code = 'already' where id = ?", id);
        gate.countDown();
        await(() -> s.status(id).status() == State.DONE || s.status(id).status() == State.FAILED);

        assertThat(mayStore.get()).isFalse();
    }

    @Test
    @DisplayName("이어 가기: 같은 입력이 두 번(품질 게이트처럼) 나오면 nth 로 구분해 저장된 결과를 순서대로 돌려주고 비용은 한 번만 센다")
    void sameInputTwiceUsesNth() {
        String jobId = UUID.randomUUID().toString();
        var first = new ReviewResultDto(List.of(new ReviewResultDto.Violation("M2", "q", "loc", "fix")));
        var second = new ReviewResultDto(List.of());
        var ai = new TaskPipelineServiceTest.StageAi().add(ReviewResultDto.class, first).add(ReviewResultDto.class, second);

        JobCallService rec1 = new JobCallService(jobId, callRepo, json);
        rec1.bind();
        List<ReviewResultDto> got1;
        double cost1;
        try {
            var calls = new StageCallService(ai, PROPS, true);
            got1 = List.of(calls.call(Stage.REVIEW, "s", "u", ReviewResultDto.class), calls.call(Stage.REVIEW, "s", "u", ReviewResultDto.class));
            cost1 = rec1.costUsd();
        } finally {
            JobCallService.unbind();
        }
        assertThat(ai.models).hasSize(2);
        assertThat(callRepo.findByJobId(jobId)).extracting("nth").containsExactlyInAnyOrder(0, 1);

        JobCallService rec2 = new JobCallService(jobId, callRepo, json);
        rec2.bind();
        try {
            var calls = new StageCallService(ai, PROPS, true);
            var again1 = calls.call(Stage.REVIEW, "s", "u", ReviewResultDto.class);
            var again2 = calls.call(Stage.REVIEW, "s", "u", ReviewResultDto.class);
            assertThat(List.of(again1, again2)).isEqualTo(got1);
            assertThat(calls.usage()).hasSize(2);
            assertThat(rec2.reusedCount()).isEqualTo(2);
            assertThat(rec2.costUsd()).isCloseTo(cost1, org.assertj.core.data.Offset.offset(1e-12));
            calls.call(Stage.REVIEW, "s", "다른 입력", ReviewResultDto.class);
        } finally {
            JobCallService.unbind();
        }
        assertThat(ai.models).hasSize(3);
    }

    @Test
    @DisplayName("입력 해시는 모델·강도·출력 한도·system·user·타입 중 하나만 달라도 달라진다")
    void hashChangesWithAnyInput() {
        String base = JobCallService.hash("m", "medium", 1000, "s", "u", "T");
        assertThat(base).hasSize(64).isEqualTo(JobCallService.hash("m", "medium", 1000, "s", "u", "T"));
        assertThat(java.util.Set.of(base, JobCallService.hash("m2", "medium", 1000, "s", "u", "T"), JobCallService.hash("m", "low", 1000, "s", "u", "T"),
                JobCallService.hash("m", "medium", 2000, "s", "u", "T"), JobCallService.hash("m", "medium", 1000, "s2", "u", "T"),
                JobCallService.hash("m", "medium", 1000, "s", "u2", "T"), JobCallService.hash("m", "medium", 1000, "s", "u", "T2"),
                JobCallService.hash("m", "medium", 1000, "su", "", "T"))).hasSize(8);
    }

    @Test
    @DisplayName("취소: 대기·실행 중 작업은 CANCELED(이미 취소됐으면 그대로), 성공으로 끝난 작업은 409, 없으면 404. 취소된 작업은 끝나도 DONE 이 되지 않는다")
    @SuppressWarnings("ResultOfMethodCallIgnored") // 풀어 줄 때까지만 기다리고 시간 초과 결과는 쓰지 않는다
    void cancel() throws Exception {
        CountDownLatch gate = new CountDownLatch(1);
        DevTaskGeneratorService dev = mock(DevTaskGeneratorService.class);
        when(dev.generate(any(), anyLong(), any())).thenAnswer(inv -> {
            gate.await(10, TimeUnit.SECONDS);
            return outcome("cancel-1");
        });
        TaskGenJobService s = service(dev, uniqueEnv(), 1, true);
        String running = s.start(form("r"), 1L);
        String waiting = s.start(form("w"), 1L);
        s.tick();

        assertThat(s.cancel(waiting).status()).isEqualTo(State.CANCELED);
        assertThat(s.cancel(waiting).status()).isEqualTo(State.CANCELED); // 이미 취소됨: 바뀌는 것 없이 같은 응답
        assertThatThrownBy(() -> s.cancel("none")).isInstanceOf(TaskGenJobNotFoundException.class);

        assertThat(s.cancel(running).status()).isEqualTo(State.CANCELED); // 실행 중 취소
        gate.countDown();
        s.tick();
        Thread.sleep(300);
        assertThat(s.status(running).status()).isEqualTo(State.CANCELED);
        assertThat(s.status(running).taskCode()).isNull();
        assertThat(s.status(waiting).status()).isEqualTo(State.CANCELED);

        // 끝난 작업(DONE)은 취소할 수 없다
        String doneId = s.start(form("done"), 1L);
        s.tick();
        await(() -> s.status(doneId).status() == State.DONE);
        assertThatThrownBy(() -> s.cancel(doneId)).isInstanceOf(ConflictException.class);

        // 다시 시도: 취소된 작업은 대기로 돌아가고, 끝난 작업(DONE)이나 없는 작업은 거절
        assertThat(s.retry(waiting).status()).isEqualTo(State.QUEUED);
        assertThatThrownBy(() -> s.retry(waiting)).isInstanceOf(ConflictException.class);
        assertThatThrownBy(() -> s.retry(doneId)).isInstanceOf(ConflictException.class);
        assertThatThrownBy(() -> s.retry("none")).isInstanceOf(TaskGenJobNotFoundException.class);
    }

    @Test
    @DisplayName("취소: 단계 호출 직전에 취소를 보면 AI 를 부르지 않고 JobCanceledException, 배치 창구의 취소 답도 같다")
    void canceledJobStopsBeforeNextCall() {
        String jobId = UUID.randomUUID().toString();
        var ai = new TaskPipelineServiceTest.StageAi().add(ReviewResultDto.class, new ReviewResultDto(List.of()));
        java.util.concurrent.atomic.AtomicBoolean canceled = new java.util.concurrent.atomic.AtomicBoolean();
        JobCallService rec = new JobCallService(jobId, callRepo, json);
        rec.canceledWhen(canceled::get);
        rec.bind();
        try {
            var calls = new StageCallService(ai, PROPS, true);
            calls.call(Stage.REVIEW, "s", "u", ReviewResultDto.class);
            canceled.set(true);
            assertThatThrownBy(() -> calls.call(Stage.REVIEW, "s", "다른 입력", ReviewResultDto.class))
                    .isInstanceOf(com.pair.domain.taskgen.exception.JobCanceledException.class);
        } finally {
            JobCallService.unbind();
        }
        assertThat(ai.models).hasSize(1);
    }

    @Test
    @DisplayName("작업 응답에 비용 상한(costCapUsd)이 직군·시간·즉시/배치·번역 허용치대로 나가고, 폼을 읽을 수 없으면 null")
    void costCapInStatus() {
        var caps = java.util.Map.of("dev", 0.8, "biz-20", 0.6, "biz-40", 0.8, "biz-60", 1.0, "translate", 0.5);
        var props = new TaskGenProperties(null, null, null, null, null, null, null, null, null, null, null, null, null, null, 0.5, null, null, caps);
        TaskGenJobService s = service(mock(DevTaskGeneratorService.class), uniqueEnv(), 5, false).withProps(props);
        String devNow = s.start(form("cap-dev"), 1L);
        String devBatch = s.start(form("cap-dev-b"), 1L, "BATCH", 3, null);
        String biz20 = s.start(new TaskGenRequest("BIZ", "cap-biz", "함정", "SELF", 20, List.of("usage")), 1L);
        String biz40Batch = s.start(new TaskGenRequest("BIZ", "cap-biz", "함정", "SELF", 40, List.of("usage")), 1L, "BATCH", 3, null);

        assertThat(s.status(devNow).costCapUsd()).isCloseTo(0.8 * 2 + 0.5, org.assertj.core.data.Offset.offset(1e-9));
        assertThat(s.status(devBatch).costCapUsd()).isCloseTo(1.3, org.assertj.core.data.Offset.offset(1e-9));
        assertThat(s.status(biz20).costCapUsd()).isCloseTo(1.2, org.assertj.core.data.Offset.offset(1e-9));
        assertThat(s.status(biz40Batch).costCapUsd()).isCloseTo(0.8, org.assertj.core.data.Offset.offset(1e-9));

        jdbc.update("update task_gen_jobs set form = 'not json' where id = ?", devNow);
        assertThat(s.status(devNow).costCapUsd()).isNull();
    }

    @Test
    @DisplayName("실패한 작업은 FAILED 와 오류 글을 남기고, 목록(active)에는 최근 끝난 것까지 나온다. batchId 로 묶음을 본다")
    void failedAndLists() throws Exception {
        DevTaskGeneratorService dev = mock(DevTaskGeneratorService.class);
        when(dev.generate(any(), anyLong(), any())).thenThrow(new IllegalStateException("모델이 죽었어요"));
        TaskGenJobService s = service(dev, uniqueEnv(), 5, true);
        TaskGenJobService.Batch batch = s.startAll(List.of(form("one"), form("two")), 1L, "BATCH", 6);
        assertThat(batch.jobIds()).hasSize(2);
        String solo = s.start(form("three"), 1L);

        assertThat(s.batch(batch.batchId())).extracting(TaskGenJobService.JobStatus::mode).containsOnly("BATCH");
        assertThat(s.batch(batch.batchId()).getFirst().deadlineAt()).isNotNull();
        assertThat(s.status(solo).deadlineAt()).isNull();
        assertThat(s.status(solo).mode()).isEqualTo("NOW");

        s.tick();
        await(() -> s.status(solo).status() == State.FAILED);
        assertThat(s.status(solo).error()).contains("모델이 죽었어요");
        assertThat(s.active()).hasSize(3);
        assertThat(s.batch(batch.batchId())).hasSize(2);
        assertThatThrownBy(() -> s.start(form("x"), 1L, "BATCH", 2, null)).isInstanceOf(com.pair.global.error.BadRequestException.class);
        assertThatThrownBy(() -> s.start(form("x"), 1L, "SOON", null, null)).isInstanceOf(com.pair.global.error.BadRequestException.class);
    }
}
