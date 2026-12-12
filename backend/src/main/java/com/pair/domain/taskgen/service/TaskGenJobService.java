package com.pair.domain.taskgen.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pair.domain.exam.service.LiveSessionGateService;
import com.pair.global.error.BadRequestException;
import com.pair.domain.taskgen.dto.GenCheckResultDto;
import com.pair.domain.taskgen.dto.GenStepDto;
import com.pair.domain.taskgen.dto.StepPlanDto;
import com.pair.domain.taskgen.dto.TaskGenRequest;
import com.pair.domain.taskgen.entity.GenStep;
import com.pair.domain.taskgen.entity.TaskGenJob;
import com.pair.domain.taskgen.repository.TaskGenCallRepository;
import com.pair.domain.taskgen.repository.TaskGenJobRepository;
import com.pair.global.config.TaskGenProperties;
import com.pair.global.error.ConflictException;
import com.pair.infra.storage.TaskFileStorageGuard;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import com.pair.domain.taskgen.exception.TaskGenJobNotFoundException;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import jakarta.annotation.PreDestroy;

/**
 * 과제 생성 작업의 대기열과 실행(설계 7장). 작업 상태는 DB(task_gen_jobs)에 있어 서버를 다시 켜도 이어 간다.
 * - 시작 요청은 QUEUED 로 저장만 하고 바로 돌려준다(상한을 넘어도 거절하지 않고 대기).
 * - 워커(5초마다)가 내 env 의 QUEUED 를 오래된 순으로 (상한 - env 전체 RUNNING 수)개 조건부 UPDATE 로 집어 가상 스레드에서 돌린다.
 * - 돌리는 서버는 30초마다 heartbeat 를 갱신하고, 5분 넘게 끊긴 RUNNING 작업은 QUEUED 로 되돌려 다시 줍는다.
 *   다시 돌 때는 StageCallService 가 저장된 모델 호출 결과를 써서 비용 없이 끊긴 지점까지 간다(JobCallService).
 * 상한은 줍는 순간 세는 값이라 서버 여러 대가 동시에 줍는 순간에는 잠깐 넘을 수 있다.
 */
@Component
@Slf4j
public class TaskGenJobService {

    /** heartbeat(30초)가 이 시간 넘게 끊겨야 대기로 되돌린다. 서버가 잠깐 느려지거나 DB 연결이 흔들린 것을 죽은 것으로 보면 같은 작업이 두 번 돈다 */
    static final Duration STALE_AFTER = Duration.ofMinutes(5);
    /** 끝났는데 확인하지 않은 작업을 목록에 남겨 두는 기간. 확인하면 바로 빠진다(이 기간은 오래된 기록이 한꺼번에 쌓이지 않게 하는 안전장치) */
    static final Duration RECENT_FINISHED = Duration.ofDays(7);
    private static final Set<String> ACTIVE = Set.of(TaskGenJob.QUEUED, TaskGenJob.RUNNING);
    private static final Set<String> ENDED = Set.of(TaskGenJob.DONE, TaskGenJob.FAILED, TaskGenJob.CANCELED);
    private static final Set<Integer> DEADLINE_HOURS = Set.of(3, 6, 12, 24);

    static final String WAITING_RESULT = "결과 기다리는 중";

    public enum State { QUEUED, RUNNING, DONE, FAILED, CANCELED }

    /**
     * 작업 응답(GET /api/admin/task-gen/{jobId}, jobs 목록의 한 줄). DONE 이어도 passed 가 false 면 확인에 실패한 채 검수 전으로 저장된 것.
     * queuePosition 은 QUEUED 일 때만(내 env 의 대기 순번, 1부터). topic·track·minutes·trap·usage 는 폼에서 꺼낸 값.
     * startedAt: 작업을 집어 돌리기 시작한 시각(대기 중이면 null). lastProgressAt: 마지막으로 단계가 바뀐 시각(옛 작업은 startedAt, 대기 중이면 null). 프런트는 실행 중인데 15분 넘게 같으면 '응답 없음'을 붙인다.
     * finishedAt: 끝난 시각(목록의 '3분 전').seenAt: 관리자가 확인한 시각(확인 안 했으면 null).
     * stepKey: 지금 단계 키(steps 의 key 중 하나, 옛 작업은 null). attempt: 몇 번째 시도(1부터). stepDetail: 단계 안의 세부(예: "C++ 2/3", 배치 결과를 기다리면 "결과 기다리는 중").
     * redoKeys: 다시 만드는 중이면 다시 도는 만들기 단계 키들. steps: 이 직군의 단계 계획(실제 도는 순서, group 은 BUILD, CHECK, SAVE).
     * costCapUsd: 이 작업의 비용 상한($, 번역 허용치 포함; 폼을 읽을 수 없으면 null). 프런트가 costUsd 와 견줘 색을 정한다.
     * taskDeleted: 끝난(DONE) 작업인데 taskCode 가 비었으면 true(만든 과제를 관리자가 지움). waitingBatch: 배치 작업이 모델 호출을 배치에 맡기고 결과를 기다리는 중이면 true(프런트의 '배치 대기 중'). deadlineAt 은 배치 마감 시각
     */
    public record JobStatus(String jobId, State status, String step, String taskCode, Boolean passed,
            List<GenCheckResultDto> checks, String error, String mode, Instant deadlineAt, Integer queuePosition,
            String batchId, String topic, String track, Integer minutes, Double costUsd, Instant createdAt, Boolean waitingBatch,
            String trap, String usage, boolean taskDeleted, Instant finishedAt, Instant seenAt,
            String stepKey, Integer attempt, String stepDetail, List<String> redoKeys, List<StepPlanDto> steps,
            String waitingReason, Double costCapUsd, Instant startedAt, Instant lastProgressAt) {}

    /** 자동 생성으로 한 번에 넣은 작업들 */
    public record Batch(String batchId, List<String> jobIds) {}

    private final DevTaskGeneratorService dev;
    private final BizTaskGeneratorService biz;
    private final TaskFileStorageGuard storageGuard;
    private final TaskGenJobRepository jobs;
    private final TaskGenCallRepository calls;
    private final ObjectMapper json;
    private final BatchCallService batchWindow;
    private final String env;
    private final TaskGenCapacityService capacity;
    private final boolean workerEnabled;
    private final String workerId = UUID.randomUUID().toString();
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
    private volatile boolean stopping;
    /** 이 프로세스에서 스레드가 실제로 돌고 있는 작업 id. heartbeat 는 여기 있는 것만 갱신한다 */
    private final Set<String> activeJobs = ConcurrentHashMap.newKeySet();
    private volatile boolean generationEnabled = true;
    private volatile TaskGenProperties props = new TaskGenProperties(null, null, null, null, null);

    /** 과제 하나가 50~70분 걸리므로, 이 시간 안에 시작하는 회차가 있으면 새 작업을 미룬다 */
    static final int EXAM_PAUSE_MINUTES = 70;
    static final String WAITING_EXAM = "실전 회차 진행 중이라 끝나면 시작해요";
    private static final long EXAM_CHECK_CACHE_NANOS = java.util.concurrent.TimeUnit.SECONDS.toNanos(10);
    private volatile LiveSessionGateService examGate;
    private volatile boolean examPaused;
    private volatile long examCheckedAt;

    @Autowired
    public TaskGenJobService(DevTaskGeneratorService dev, BizTaskGeneratorService biz, TaskGenProperties props, TaskFileStorageGuard storageGuard,
            TaskGenJobRepository jobs, TaskGenCallRepository calls, ObjectMapper json, BatchCallService batchWindow,
            @Value("${pair.env-name:local-${COMPUTERNAME:${HOSTNAME:dev}}}") String env,
            @Value("${pair.taskgen.worker.enabled:true}") boolean workerEnabled,
            LiveSessionGateService examGate, @Value("${pair.run.mode:docker}") String runMode,
            @Value("${pair.taskgen.pause-during-exams:true}") boolean pauseDuringExams, TaskGenCapacityService capacity) {
        this(dev, biz, storageGuard, jobs, calls, json, batchWindow, env, capacity, workerEnabled);
        this.props = props;
        this.generationEnabled = props.generationEnabled();
        this.examGate = pauseDuringExams && "remote".equalsIgnoreCase(runMode) ? examGate : null;
    }

    /** 비용 상한 설정을 직접 끼운다(테스트용) */
    public TaskGenJobService withProps(TaskGenProperties p) {
        this.props = p;
        return this;
    }

    /** 응시자 샌드박스를 같이 쓰는 서버(pair.run.mode=remote)에서 실전 회차 때 새 작업을 미루도록 회차 확인을 직접 끼운다(테스트용) */
    public TaskGenJobService withExamGate(LiveSessionGateService gate) {
        this.examGate = gate;
        return this;
    }

    /**
     * 실전 회차가 진행 중이거나 EXAM_PAUSE_MINUTES 안에 시작하면 true(새 작업을 집지 않는다). 이미 도는 작업은 그대로 둔다.
     * 목록을 그릴 때마다 DB 를 보지 않게 결과를 잠깐 둔다. 확인에 실패하면 미루지 않는다
     */
    private boolean pausedForExam() {
        if (examGate == null) return false;
        long now = System.nanoTime();
        if (now - examCheckedAt < EXAM_CHECK_CACHE_NANOS && examCheckedAt != 0) return examPaused;
        try {
            examPaused = examGate.gate(EXAM_PAUSE_MINUTES).blocked();
        } catch (RuntimeException e) {
            log.warn("실전 회차 확인 실패(미루지 않고 진행): {}", e.getMessage());
            examPaused = false;
        }
        examCheckedAt = now;
        return examPaused;
    }

    /** 이 서버의 과제 생성 스위치(pair.taskgen.enabled)를 직접 정한다(테스트용). 기본은 켜짐 */
    public TaskGenJobService withGenerationEnabled(boolean enabled) {
        this.generationEnabled = enabled;
        return this;
    }

    /** 환경 이름·동시 상한·워커 스위치를 직접 정한다(배치 창구 없음: BATCH 작업도 바로 호출로 돈다) */
    public TaskGenJobService(DevTaskGeneratorService dev, BizTaskGeneratorService biz, TaskFileStorageGuard storageGuard,
            TaskGenJobRepository jobs, TaskGenCallRepository calls, ObjectMapper json, String env, int maxConcurrent, boolean workerEnabled) {
        this(dev, biz, storageGuard, jobs, calls, json, null, env, maxConcurrent, workerEnabled);
    }

    /** 환경 이름·동시 상한·워커 스위치·배치 창구를 직접 정한다(테스트가 새 Spring 컨텍스트 없이 쓴다) */
    public TaskGenJobService(DevTaskGeneratorService dev, BizTaskGeneratorService biz, TaskFileStorageGuard storageGuard,
            TaskGenJobRepository jobs, TaskGenCallRepository calls, ObjectMapper json, BatchCallService batchWindow, String env, int maxConcurrent,
            boolean workerEnabled) {
        this(dev, biz, storageGuard, jobs, calls, json, batchWindow, env, new TaskGenCapacityService(maxConcurrent, 0, maxConcurrent, () -> 1.0), workerEnabled);
    }

    private TaskGenJobService(DevTaskGeneratorService dev, BizTaskGeneratorService biz, TaskFileStorageGuard storageGuard,
            TaskGenJobRepository jobs, TaskGenCallRepository calls, ObjectMapper json, BatchCallService batchWindow, String env,
            TaskGenCapacityService capacity, boolean workerEnabled) {
        this.batchWindow = batchWindow;
        this.dev = dev;
        this.biz = biz;
        this.storageGuard = storageGuard;
        this.jobs = jobs;
        this.calls = calls;
        this.json = json;
        this.env = env;
        this.capacity = capacity;
        this.workerEnabled = workerEnabled;
    }

    private static final java.util.concurrent.atomic.AtomicLong LAST_CREATED_MILLIS = new java.util.concurrent.atomic.AtomicLong();

    /** 대기 순번은 createdAt 순서로 센다. 같은 밀리초에 들어온 작업도 순서가 갈리도록 1ms 씩 늘려 준다 */
    private static Instant nextCreatedAt() {
        long now = System.currentTimeMillis();
        return Instant.ofEpochMilli(LAST_CREATED_MILLIS.updateAndGet(prev -> Math.max(now, prev + 1)));
    }

    /** 폼은 검증이 끝난 것이어야 한다. 바로 생성(NOW) 작업을 대기열에 넣고 jobId 를 돌려준다 */
    public String start(TaskGenRequest form, long adminId) {
        return start(form, adminId, TaskGenJob.NOW, null, null);
    }

    /** mode 는 NOW/BATCH(BATCH 는 모델 호출을 배치 창구에 맡긴다). BATCH 면 deadlineHours(3/6/12/24, 기본 3)로 마감 시각을 정한다 */
    public String start(TaskGenRequest form, long adminId, String mode, Integer deadlineHours, String batchId) {
        if (!generationEnabled) throw new com.pair.global.error.ConflictException(TaskGenProperties.DISABLED_MESSAGE);
        storageGuard.requireSafe(form.track());
        requireLanguageSupport(form);
        String m = checkedMode(mode);
        Instant now = nextCreatedAt();
        Instant deadline = null;
        if (TaskGenJob.BATCH.equals(m)) {
            int h = deadlineHours == null ? 3 : deadlineHours;
            if (!DEADLINE_HOURS.contains(h)) throw new BadRequestException("batchDeadlineHours 는 3, 6, 12, 24 중 하나여야 합니다.");
            deadline = now.plus(Duration.ofHours(h));
        }
        String id = UUID.randomUUID().toString();
        jobs.save(new TaskGenJob(id, batchId, env, m, deadline, toJson(form), adminId, now));
        return id;
    }

    /** 개발 과제는 항상 세 언어로 만들기 때문에, Python·C++ 를 실행할 수 없는 서버(local)에서는 시작하지 않는다. 비개발은 그대로 된다 */
    private void requireLanguageSupport(TaskGenRequest form) {
        if ("DEV".equals(form.track())) dev.requireLanguageSupport();
    }

    /** 폼 여러 개를 한 묶음(batchId)으로 대기열에 넣는다 */
    public Batch startAll(List<TaskGenRequest> forms, long adminId, String mode, Integer deadlineHours) {
        checkedMode(mode);
        forms.forEach(f -> storageGuard.requireSafe(f.track()));
        forms.forEach(this::requireLanguageSupport);
        String batchId = UUID.randomUUID().toString();
        List<String> ids = new ArrayList<>();
        for (TaskGenRequest f : forms) ids.add(start(f, adminId, mode, deadlineHours, batchId));
        return new Batch(batchId, ids);
    }

    public JobStatus status(String jobId) {
        return view(jobs.findById(jobId).orElseThrow(() -> new TaskGenJobNotFoundException(jobId)));
    }

    /** 내 env 의 대기·실행 중 작업과, 최근 7일 안에 끝났는데 아직 확인하지 않은 작업 */
    public List<JobStatus> active() {
        return jobs.findActive(env, ACTIVE, Instant.now().minus(RECENT_FINISHED)).stream().map(this::view).toList();
    }

    /** 끝난 작업을 확인으로(목록에서 빠진다). 이미 확인했으면 그대로(멱등). 아직 안 끝났으면 ConflictException(409), 없으면 404 */
    public JobStatus markSeen(String jobId) {
        TaskGenJob j = jobs.findById(jobId).orElseThrow(() -> new TaskGenJobNotFoundException(jobId));
        if (!ENDED.contains(j.getStatus())) throw new ConflictException("끝난 작업만 확인할 수 있습니다(지금 상태: " + j.getStatus() + ").");
        jobs.markSeen(jobId, ENDED, Instant.now());
        return status(jobId);
    }

    /** 내 env 의 끝난 작업을 모두 확인으로. 바꾼 개수 */
    public int markAllSeen() {
        return jobs.markAllSeen(env, ENDED, Instant.now());
    }

    public List<JobStatus> batch(String batchId) {
        return jobs.findByBatchIdOrderByCreatedAtAsc(batchId).stream().map(this::view).toList();
    }

    /**
     * 대기(QUEUED)·실행(RUNNING) 작업을 취소한다. 상태를 CANCELED 로 바꾸면 돌던 스레드는 다음 모델 호출 전에 멈추고(StageCallService),
     * 배치 창구는 기다리던 요청을 풀고 남은 요청이 없는 공급사 배치를 취소한다(BatchCallService). 이미 취소된 작업은 그대로(멱등).
     * 성공·실패로 끝났거나 과제가 이미 저장됐으면 ConflictException(409), 없으면 404
     */
    public JobStatus cancel(String jobId) {
        TaskGenJob j = jobs.findById(jobId).orElseThrow(() -> new TaskGenJobNotFoundException(jobId));
        if (TaskGenJob.CANCELED.equals(j.getStatus())) return view(j);
        if (jobs.cancel(jobId, Instant.now()) != 1) {
            TaskGenJob now = jobs.findById(jobId).orElseThrow(() -> new TaskGenJobNotFoundException(jobId));
            if (TaskGenJob.CANCELED.equals(now.getStatus())) return view(now);
            throw new ConflictException("대기 중이거나 실행 중인 작업만 취소할 수 있습니다(지금 상태: " + now.getStatus() + ").");
        }
        try {
            calls.deletePending(jobId);
        } catch (RuntimeException e) {
            log.warn("취소한 작업의 결과 대기 기록을 지우지 못했습니다(작업은 취소됨): {}", e.getMessage());
        }
        return status(jobId);
    }

    /** 자동 생성 묶음의 대기·실행 중 작업을 모두 취소한다. 취소한 작업 수. 묶음이 없으면 404 */
    public int cancelBatch(String batchId) {
        List<TaskGenJob> all = jobs.findByBatchIdOrderByCreatedAtAsc(batchId);
        if (all.isEmpty()) throw new TaskGenJobNotFoundException(batchId);
        int n = 0;
        for (TaskGenJob j : all) {
            if (!ACTIVE.contains(j.getStatus())) continue;
            try {
                cancel(j.getId());
                n++;
            } catch (ConflictException e) {
                log.info("묶음 취소 중 이미 끝난 작업은 그대로 둡니다: {}", j.getId());
            }
        }
        return n;
    }

    /** 실패(FAILED)·취소(CANCELED)된 작업을 같은 작업 id 로 다시 대기시킨다. 저장된 호출은 그대로 재사용한다. 다른 상태면 409, 없으면 404 */
    public JobStatus retry(String jobId) {
        TaskGenJob j = jobs.findById(jobId).orElseThrow(() -> new TaskGenJobNotFoundException(jobId));
        if (jobs.retry(jobId) != 1) {
            throw new ConflictException("실패하거나 취소된 작업만 다시 시도할 수 있습니다(지금 상태: " + j.getStatus() + ").");
        }
        return status(jobId);
    }

    private static String checkedMode(String mode) {
        String m = mode == null || mode.isBlank() ? TaskGenJob.NOW : mode.strip().toUpperCase();
        if (!m.equals(TaskGenJob.NOW) && !m.equals(TaskGenJob.BATCH)) throw new BadRequestException("mode 는 NOW 또는 BATCH 여야 합니다.");
        return m;
    }

    /** 5초마다: 끊긴 작업을 되돌리고, 자리가 있으면 내 env 의 대기 작업을 집어 돌린다. 워커가 꺼져 있으면 아무것도 안 한다 */
    @Scheduled(fixedDelay = 5_000, initialDelay = 5_000)
    public void tick() {
        if (!workerEnabled || !generationEnabled || stopping) return;
        try {
            int requeued = jobs.requeueStale(env, Instant.now().minus(STALE_AFTER));
            if (requeued > 0) log.warn("heartbeat 가 끊긴 생성 작업 {}개를 대기로 되돌렸습니다(env={})", requeued, env);
            if (pausedForExam()) return;
            long running = jobs.countByEnvAndStatus(env, TaskGenJob.RUNNING); // 상한은 env 전체의 RUNNING 으로 센다
            long free = Math.min(capacity.max() - running, capacity.maxPickPerTick());
            if (free <= 0) return;
            for (TaskGenJob j : jobs.findByEnvAndStatusOrderByCreatedAtAsc(env, TaskGenJob.QUEUED, PageRequest.of(0, (int) free))) {
                if (!capacity.mayPickOne(running)) return; // 하나 집을 때마다 최대치와 힙 여유를 다시 본다
                if (jobs.claim(j.getId(), workerId, Instant.now()) == 1) { // 1행일 때만 내 것
                    running++;
                    String id = j.getId();
                    activeJobs.add(id); // 맡은 직후 등록해야 첫 heartbeat 전에 끊긴 작업으로 오해받지 않는다
                    try {
                        executor.submit(() -> run(id));
                    } catch (RuntimeException e) {
                        activeJobs.remove(id); // 스레드를 못 얻었다: heartbeat 가 멈춰 다음 주기에 대기로 돌아간다
                        throw e;
                    }
                }
            }
        } catch (RuntimeException e) {
            log.warn("생성 작업 줍기 실패(다음 주기에 다시): {}", e.getMessage());
        }
    }

    /** 내 env 에서 지금 돌고 있는 작업 수 */
    public long runningCount() {
        return jobs.countByEnvAndStatus(env, TaskGenJob.RUNNING);
    }

    /** 30초마다: 내가 돌리는 작업의 heartbeat 갱신 */
    @Scheduled(fixedDelay = 30_000, initialDelay = 30_000)
    public void heartbeat() {
        if (!workerEnabled || stopping) return;
        try {
            if (!activeJobs.isEmpty()) jobs.heartbeatJobs(workerId, List.copyOf(activeJobs), Instant.now());
        } catch (RuntimeException e) {
            log.warn("heartbeat 갱신 실패: {}", e.getMessage());
        }
    }

    private void run(String jobId) {
        JobCallService recorder = null;
        try {
            TaskGenJob job = jobs.findById(jobId).orElseThrow();
            boolean batch = TaskGenJob.BATCH.equals(job.getMode()) && batchWindow != null;
            recorder = new JobCallService(jobId, calls, json, batch ? batchWindow : null, batch ? job.getDeadlineAt() : null);
            if (job.getTaskCode() != null) { // 앞선 워커가 과제를 저장했지만 완료 기록 전에 죽었다: 다시 만들지 않고 그 과제로 끝낸다
                log.warn("이미 과제가 저장된 작업을 이어 받아 완료 처리합니다: {} -> {}", jobId, job.getTaskCode());
                jobs.finish(jobId, workerId, TaskGenJob.DONE, "완료", job.getTaskCode(), job.getPassed(), job.getChecks(), null, job.getCostUsd(), Instant.now());
                return;
            }
            recorder.ownedBy(() -> jobs.existsByIdAndStatusAndWorkerIdAndTaskCodeIsNull(jobId, TaskGenJob.RUNNING, workerId));
            recorder.claimTaskWith(code -> jobs.claimTask(jobId, workerId, code) == 1);
            recorder.canceledWhen(() -> jobs.existsByIdAndStatus(jobId, TaskGenJob.CANCELED));
            recorder.bind();
            TaskGenRequest form = json.readValue(job.getForm(), TaskGenRequest.class);
            TaskGeneratorService<?> generator = "BIZ".equals(form.track()) ? biz : dev;
            JobCallService rec = recorder;
            TaskGeneratorService.Outcome o = generator.generate(form, job.getAdminId(), step -> step(jobId, step, rec.costUsd()));
            if (o.taskCode() == null) { // 저장하지 않은 실패(세 언어 번역 실패): 만든 과제가 없다
                String why = o.checks().stream().filter(GenCheckResultDto::needsRegeneration).map(c -> c.name() + ": " + c.detail()).collect(java.util.stream.Collectors.joining(" / "));
                jobs.finish(jobId, workerId, TaskGenJob.FAILED, null, null, false, toJson(o.checks()), "저장하지 않음 - " + why, recorder.costUsd(), Instant.now());
                return;
            }
            jobs.finish(jobId, workerId, TaskGenJob.DONE, "완료", o.taskCode(), o.passed(), toJson(o.checks()), null, recorder.costUsd(), Instant.now());
        } catch (com.pair.domain.taskgen.exception.JobLostException e) {
            log.warn("과제를 저장하지 않고 끝냅니다(다른 워커가 이어 받음): {}", e.getMessage()); // 상태는 이어 받은 워커가 정한다
        } catch (com.pair.domain.taskgen.exception.JobCanceledException e) {
            log.info("작업이 취소돼 생성을 멈춥니다: {}", jobId); // 상태는 취소 API 가 이미 CANCELED 로 바꿨다
        } catch (Exception | Error e) { // OutOfMemoryError 같은 Error 도 FAILED 로 닫는다(안 그러면 RUNNING 자리를 계속 차지한다)
            if (stopping) return; // 서버가 꺼지는 중이라 끊긴 것: RUNNING 으로 두면 다음 서버가 heartbeat 규칙으로 이어 간다
            log.warn("과제 생성 실패: {}", e.toString());
            String error = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            markFailed(jobId, error, recorder == null ? 0 : recorder.costUsd());
        } finally {
            JobCallService.unbind();
            activeJobs.remove(jobId); // 끝났거나 죽은 작업은 heartbeat 를 멈춰, 못 닫았더라도 끊긴 작업으로 대기에 돌아가게 한다
        }
    }

    /** 실패 기록 자체가 DB 오류로 실패해도 스레드를 죽이지 않는다. 이 경우 heartbeat 가 멈춰 requeueStale 이 되돌린다 */
    private void markFailed(String jobId, String error, double costUsd) {
        try {
            jobs.finish(jobId, workerId, TaskGenJob.FAILED, null, null, null, null, error, costUsd, Instant.now());
        } catch (RuntimeException e) {
            log.error("과제 생성 실패를 기록하지 못했습니다(heartbeat 가 끊기면 대기로 돌아갑니다): job={} {}", jobId, e.toString());
        }
    }

    private void step(String jobId, GenStepDto step, double costUsd) {
        try {
            String redo = step.redo().isEmpty() ? null : step.redo().stream().map(Enum::name).collect(java.util.stream.Collectors.joining(","));
            jobs.updateStep(jobId, workerId, step.text(), step.key() == null ? null : step.key().name(), step.attempt(), step.detail(), redo, costUsd, Instant.now());
        } catch (RuntimeException e) {
            log.warn("단계 기록 실패: {}", e.getMessage());
        }
    }

    private JobStatus view(TaskGenJob j) {
        Integer position = TaskGenJob.QUEUED.equals(j.getStatus())
                ? (int) jobs.countByEnvAndStatusAndCreatedAtBefore(j.getEnv(), TaskGenJob.QUEUED, j.getCreatedAt()) + 1 : null;
        TaskGenRequest form = readForm(json, j.getForm());
        boolean waiting = waitingBatch(j);
        String detail = waiting ? WAITING_RESULT : j.getStepDetail();
        List<String> redo = j.getRedoKeys() == null || j.getRedoKeys().isBlank() ? List.of() : List.of(j.getRedoKeys().split(","));
        List<StepPlanDto> plan = GenStep.plan(form == null ? null : form.track(), dev.outputMode()).stream().map(StepPlanDto::of).toList();
        return new JobStatus(j.getId(), State.valueOf(j.getStatus()), j.getStep(), j.getTaskCode(), j.getPassed(), readChecks(j.getChecks()), j.getError(),
                j.getMode(), j.getDeadlineAt(), position, j.getBatchId(), form == null ? null : form.topic(), form == null ? null : form.track(),
                form == null ? null : form.minutes(), j.getCostUsd(), j.getCreatedAt(), waiting,
                form == null ? null : form.trap(), form == null ? null : form.usage(),
                TaskGenJob.DONE.equals(j.getStatus()) && j.getTaskCode() == null, j.getFinishedAt(), j.getSeenAt(),
                j.getStepKey(), j.getAttempt(), detail, redo, plan,
                TaskGenJob.QUEUED.equals(j.getStatus()) && env.equals(j.getEnv()) && pausedForExam() ? WAITING_EXAM : null,
                form == null ? null : props.maxJobCost("DEV".equals(form.track()), form.minutes(), !TaskGenJob.BATCH.equals(j.getMode())),
                j.getStartedAt(), j.getProgressAt() != null ? j.getProgressAt() : j.getStartedAt());
    }

    /** 실행 중인 배치 작업이 배치에 맡긴 호출의 결과를 기다리는 중인가(task_gen_calls 에 PENDING 이 있음) */
    private boolean waitingBatch(TaskGenJob j) {
        if (!TaskGenJob.BATCH.equals(j.getMode()) || !TaskGenJob.RUNNING.equals(j.getStatus())) return false;
        try {
            return calls.existsByJobIdAndStatus(j.getId(), com.pair.domain.taskgen.entity.TaskGenCall.PENDING);
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** 저장된 요청 글을 읽는다. 읽지 못하면 null */
    static TaskGenRequest readForm(com.fasterxml.jackson.databind.ObjectMapper json, String text) {
        try {
            return json.readValue(text, TaskGenRequest.class);
        } catch (Exception e) {
            return null;
        }
    }

    private List<GenCheckResultDto> readChecks(String text) {
        if (text == null || text.isBlank()) return List.of();
        try {
            return json.readValue(text, new TypeReference<>() {});
        } catch (Exception e) {
            return List.of();
        }
    }

    private String toJson(Object o) {
        try {
            return json.writeValueAsString(o);
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    /** 이 서버가 끊길 때: 돌던 작업을 실패로 두지 않는다(다음에 이어 간다) */
    @PreDestroy
    void shutdown() {
        stopping = true;
        executor.shutdownNow();
    }
}
