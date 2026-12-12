package com.pair.domain.taskgen.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pair.domain.taskgen.dto.StageUsageDto;
import com.pair.domain.taskgen.entity.TaskGenCall;
import com.pair.domain.taskgen.repository.TaskGenCallRepository;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.DoubleAdder;
import lombok.extern.slf4j.Slf4j;


/**
 * 생성 작업 하나가 부른 모델 호출을 저장하고 다시 꺼내 쓴다(이어 가기, 설계 7장). 작업마다 하나 만든다.
 * 같은 (입력 해시, nth)에 저장된 결과가 있으면 모델을 다시 부르지 않는다. nth 는 이 작업 안에서 해시별로 센 호출 순번이라,
 * 품질 게이트 검사처럼 동시에 도는 호출의 순서가 매번 달라도 같은 입력은 같은 자리를 찾는다.
 * 작업을 돌리는 스레드에 bind 해 두면 StageCallService 가 만들어질 때 이 객체를 집어 간다.
 */
@Slf4j
public final class JobCallService {

    private static final ThreadLocal<JobCallService> CURRENT = new ThreadLocal<>();

    private final String jobId;
    private final TaskGenCallRepository repo;
    private final ObjectMapper json;
    private final Map<String, AtomicInteger> counters = new ConcurrentHashMap<>();
    private final AtomicInteger reused = new AtomicInteger();
    private final DoubleAdder cost = new DoubleAdder();
    private final BatchCallService window;
    private final Instant deadlineAt;
    private volatile String directForRest;
    private volatile java.util.function.BooleanSupplier ownership;
    private volatile java.util.function.BooleanSupplier canceled;
    private volatile java.util.function.Predicate<String> taskClaimer;

    public JobCallService(String jobId, TaskGenCallRepository repo, ObjectMapper json) {
        this(jobId, repo, json, null, null);
    }

    /** window 가 있으면 이 작업의 모델 호출을 배치 창구에 맡긴다. deadlineAt 은 배치 작업의 마감 시각 */
    public JobCallService(String jobId, TaskGenCallRepository repo, ObjectMapper json, BatchCallService window, Instant deadlineAt) {
        this.jobId = jobId;
        this.repo = repo;
        this.json = json;
        this.window = window;
        this.deadlineAt = deadlineAt;
    }

    public String jobId() {
        return jobId;
    }

    /** 이 작업이 아직 이 워커의 것인지 보는 확인(과제를 저장하기 직전에 부른다). 정하지 않으면 항상 내 것 */
    public void ownedBy(java.util.function.BooleanSupplier stillMine) {
        this.ownership = stillMine;
    }

    /** 이 작업이 취소됐는지 보는 확인(모델 호출 직전에 부른다). 정하지 않으면 취소되지 않은 것으로 본다 */
    public void canceledWhen(java.util.function.BooleanSupplier canceled) {
        this.canceled = canceled;
    }

    /** 취소된 작업이면 JobCanceledException. 확인 자체가 실패하면 계속 진행한다 */
    void throwIfCanceled() {
        var check = canceled;
        if (check == null) return;
        boolean gone;
        try {
            gone = check.getAsBoolean();
        } catch (RuntimeException e) {
            log.warn("취소 여부를 확인하지 못했습니다(계속 진행): {}", e.getMessage());
            return;
        }
        if (gone) throw new com.pair.domain.taskgen.exception.JobCanceledException(jobId);
    }

    /** 과제를 저장하는 트랜잭션 안에서 이 작업의 task_code 를 조건부로 채우는 동작을 정한다(1행이 바뀌면 true). 정하지 않으면 항상 성공 */
    public void claimTaskWith(java.util.function.Predicate<String> claimer) {
        this.taskClaimer = claimer;
    }

    /**
     * 과제 저장과 같은 트랜잭션에서 부른다. 아직 내 작업이고 다른 저장이 없을 때만 task_code 를 채우고 true. false 면 호출한 쪽이 저장을 롤백한다.
     * 저장과 작업 기록이 따로 커밋되면 그 사이에 서버가 죽었을 때 재시도가 같은 과제를 또 저장한다
     */
    public boolean claimTask(String taskCode) {
        var claimer = taskClaimer;
        return claimer == null || claimer.test(taskCode);
    }

    /**
     * 이 스레드에 묶인 작업이 취소됐으면 JobCanceledException. StageCallService 를 거치지 않는 모델 호출(번역, AI 단독 풀이, 에이전트, 마무리 수정)이
     * 호출 직전에 부른다. 작업에 묶이지 않았으면(테스트 등) 아무것도 안 한다
     */
    public static void checkCanceled() {
        JobCallService job = current();
        if (job != null) job.throwIfCanceled();
    }

    /** StageCallService 를 거치지 않은 모델 호출의 비용을 이 스레드에 묶인 작업 비용에 더한다 */
    public static void addCurrentCost(double usd) {
        JobCallService job = current();
        if (job != null) job.addCost(usd);
    }

    /** 지금 저장해도 되는가: 아직 내 작업(같은 워커, RUNNING)이고 다른 워커가 과제를 저장하지 않았다 */
    boolean mayStore() {
        var check = ownership;
        return check == null || check.getAsBoolean();
    }

    /** 배치 창구(배치 작업이 아니면 null) */
    BatchCallService window() {
        return window;
    }

    Instant deadlineAt() {
        return deadlineAt;
    }

    /** 마감 부족으로 이후 호출을 모두 바로 호출로 돌리기로 했는가 */
    boolean directForRest() {
        return directForRest != null;
    }

    @SuppressWarnings("SameParameterValue")
    void goDirectForRest(String reason) {
        if (directForRest == null) directForRest = reason;
    }

    /** 지금 스레드에 묶인 작업의 호출 저장소(없으면 null: 저장·재사용을 하지 않는다) */
    public static JobCallService current() {
        return CURRENT.get();
    }

    /**
     * 프롬프트 입력에 들어가는 무작위 선택(NOTES 기록 형식, 업무 자료 형태 등)용 난수. 작업에 묶여 있으면 작업 id 로 시드를 고정해
     * 다시 돌려도 같은 값이 나오게 한다(입력이 같아야 저장된 호출을 재사용한다). 작업이 없으면(테스트 등) 매번 다르다
     */
    static java.util.Random promptRandom() {
        JobCallService job = CURRENT.get();
        return job == null ? new java.util.Random() : new java.util.Random(job.jobId.hashCode());
    }

    /** 이 스레드에서 도는 동안 호출을 이 작업에 저장한다. 끝나면 반드시 unbind */
    public void bind() {
        CURRENT.set(this);
    }

    public static void unbind() {
        CURRENT.remove();
    }

    /** 입력 해시: 모델 이름, 추론 강도, 출력 한도, system, user, 결과 타입 이름의 sha-256 */
    static String hash(String model, String effort, int maxTokens, String system, String user, String typeName) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            for (String part : new String[] {model, effort, String.valueOf(maxTokens), system, user, typeName}) {
                byte[] b = String.valueOf(part).getBytes(StandardCharsets.UTF_8);
                md.update(String.valueOf(b.length).getBytes(StandardCharsets.UTF_8)); // 이어 붙여도 경계가 섞이지 않게 길이를 먼저 넣는다
                md.update((byte) ':');
                md.update(b);
            }
            return HexFormat.of().formatHex(md.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** 이 해시의 다음 호출 순번(0부터) */
    int nextNth(String hash) {
        return counters.computeIfAbsent(hash, k -> new AtomicInteger()).getAndIncrement();
    }

    /** 저장된(DONE) 호출. 없거나 읽을 수 없으면 empty */
    Optional<TaskGenCall> find(String hash, int nth) {
        try {
            return repo.findByJobIdAndInputHashAndNth(jobId, hash, nth).filter(c -> TaskGenCall.DONE.equals(c.getStatus()) && c.getResult() != null);
        } catch (RuntimeException e) {
            log.warn("저장된 호출을 찾지 못했습니다(그냥 부릅니다): {}", e.getMessage());
            return Optional.empty();
        }
    }

    /** 저장된 결과를 type 으로 읽는다. 읽을 수 없으면(타입이 바뀜 등) empty */
    <T> Optional<T> read(TaskGenCall call, Class<T> type) {
        try {
            return Optional.ofNullable(json.readValue(call.getResult(), type));
        } catch (Exception e) {
            log.warn("저장된 호출 결과를 읽지 못했습니다(다시 부릅니다): {}", e.getMessage());
            return Optional.empty();
        }
    }

    /**
     * via 가 BATCH 면 배치로 받은 결과. 같은 자리(작업, 해시, nth)에 배치 대기(PENDING) 행이 있으면 그 행을 DONE 으로 바꾼다
     * (대기 초과로 배치에서 빼고 바로 부른 결과도 같은 행에 들어간다)
     */
    void save(String hash, int nth, String stage, String label, String model, Object value, long inputTokens, long outputTokens, long cachedInputTokens, long cacheWriteTokens, String via, long waitedMs) {
        try {
            String vendor = vendorOrEmpty(model);
            String result = json.writeValueAsString(value);
            var existing = repo.findByJobIdAndInputHashAndNth(jobId, hash, nth);
            if (existing.isPresent()) {
                TaskGenCall c = existing.get();
                c.done(via, vendor, result, inputTokens, outputTokens, cachedInputTokens, cacheWriteTokens, waitedMs);
                repo.save(c);
                return;
            }
            TaskGenCall c = new TaskGenCall(UUID.randomUUID().toString(), jobId, hash, nth, stage, label, vendor, result, inputTokens, outputTokens, Instant.now());
            if (!StageUsageDto.DIRECT.equals(via) || waitedMs > 0) c.done(via, vendor, result, inputTokens, outputTokens, cachedInputTokens, cacheWriteTokens, waitedMs);
            repo.save(c);
        } catch (Exception e) {
            log.warn("호출 결과를 저장하지 못했습니다(생성은 계속): {}", e.getMessage());
        }
    }

    /** 모르는 모델이면 빈 글(ModelClient.vendorOf 는 예외를 던진다) */
    static String vendorOrEmpty(String model) {
        return model == null ? "" : model.startsWith("claude") ? "anthropic" : model.startsWith("gpt") ? "openai" : "";
    }

    void markReused() {
        reused.incrementAndGet();
    }

    void addCost(double usd) {
        cost.add(usd);
    }

    /** 저장된 결과를 다시 쓴 횟수(report 에 '저장된 결과 재사용 n번') */
    public int reusedCount() {
        return reused.get();
    }

    /** 이 작업이 StageCallService 로 부른 호출의 비용($). 재사용한 호출도 한 번만 센다 */
    public double costUsd() {
        return cost.sum();
    }
}
