package com.pair.domain.scoring.repository;

import com.pair.domain.scoring.service.AdditiveRubricService;
import com.pair.domain.scoring.service.RubricService;
import com.pair.domain.scoring.service.ScoringCatalogService;
import com.pair.domain.scoring.service.ScoringService;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.pair.domain.attempt.dto.AttemptStateDto;
import com.pair.domain.attempt.entity.Attempt;
import com.pair.domain.attempt.repository.AttemptRepository;
import com.pair.domain.grader.dto.PromptVersionStateDto;
import com.pair.domain.scoring.service.RubricService.Check;
import com.pair.domain.scoring.entity.CheckResult;
import com.pair.domain.scoring.entity.JudgeCall;
import com.pair.domain.scoring.entity.JudgeVerdict;
import com.pair.domain.scoring.entity.Scoring;

@Slf4j
@Component
@RequiredArgsConstructor
public class ScoringResultRepository {

    static final int REF_MAX = 50;
    /** 생존 신호가 끊긴 채점을 닫을 때 남기는 오류 */
    public static final String STALE = "채점하던 서버의 응답이 끊겨 다시 채점합니다";

    private final ScoringCatalogService catalog;
    private final ScoringRepository scorings;
    private final JudgeCallRepository calls;
    private final CheckResultRepository results;
    private final JudgeVerdictRepository verdicts;
    private final AttemptRepository attempts;
    private final ScoringBatchRepository batches;

    /** 트랜잭션을 걸지 않는다. 버전 등록(별도 트랜잭션)을 먼저 끝내고 scorings 행만 짧게 넣어, 채점 1건이 DB 연결을 둘 잡지 않게 한다. */
    public long start(long attemptId, PromptVersionStateDto v) {
        long versionId = catalog.versionId(v);
        return scorings.save(new Scoring(attemptId, versionId, Instant.now())).getId();
    }

    /** 프롬프트 버전의 version_id (없으면 등록). 채점을 맡기(claim) 전에 따로 불러, 맡는 트랜잭션이 DB 연결을 둘 잡지 않게 한다 */
    public long versionId(PromptVersionStateDto v) {
        return catalog.versionId(v);
    }

    /**
     * 응시 채점을 이 서버(workerId)가 맡는다. 맡았으면 새 scoring_id, 못 맡으면 비어 있다.
     * 응시 행을 잠그고 확인해서, 두 서버가 같은 응시를 동시에 맡지 못한다:
     * - 응시가 SCORING 이 아니면(이미 끝남·실패·삭제) 맡지 않는다
     * - 생존 신호가 살아 있는 채점(RUNNING)이 있으면 다른 서버가 하는 중이라 맡지 않는다
     * - 생존 신호가 staleAfter 넘게 끊긴 채점은 ERROR 로 닫고 맡는다(그 서버는 죽었다)
     * - 실전 시험 배치 채점이 진행 중(scoring_batches WAITING)이면 맡지 않는다: 배치 서비스가 자기 채점 행으로 끝낸다
     */
    @Transactional
    public Optional<Long> claim(long attemptId, long versionId, String workerId, Duration staleAfter) {
        Attempt a = attempts.findForScoring(attemptId).orElse(null);
        if (a == null || a.getStatus() != AttemptStateDto.Status.SCORING) return Optional.empty();
        if (batches.existsByAttemptIdAndStatus(attemptId, com.pair.domain.scoring.entity.ScoringBatch.WAITING)) return Optional.empty();
        Instant now = Instant.now();
        Instant limit = now.minus(staleAfter);
        for (Scoring s : scorings.findByAttemptIdAndStatus(attemptId, "RUNNING")) {
            if (!s.lastBeat().isBefore(limit)) return Optional.empty();
            s.fail(STALE, now);
        }
        return Optional.of(scorings.save(new Scoring(attemptId, versionId, now, workerId)).getId());
    }

    /** 이 서버가 하는 채점의 생존 신호를 갱신한다. 갱신한 행 수 */
    public int heartbeat(String workerId) {
        return scorings.heartbeat(workerId, Instant.now());
    }

    /**
     * 채점 결과를 저장하고 DONE 으로 확정한다. 먼저 조건부로 RUNNING 인 채점만 DONE 으로 바꾸고, 못 바꾸면(끊김 처리돼 ERROR 가 됐거나
     * 이미 끝남) 아무것도 저장하지 않고 false 를 돌려준다. 같은 트랜잭션이므로 뒤 저장이 실패하면 DONE 도 같이 롤백된다.
     */
    @Transactional
    public boolean finish(long scoringId, boolean dev, List<ScoringService.ItemResult> items, List<ScoringService.JudgeUsage> judgeCalls) {
        return finish(scoringId, dev, items, judgeCalls, () -> {});
    }

    /** 위와 같고, 소유권 확인에 성공했을 때만 같은 트랜잭션에서 ifOwned 를 돌린다(리포트 파일처럼 소유자만 써야 하는 것). ifOwned 가 던지면 전체가 롤백된다 */
    @Transactional
    public boolean finish(long scoringId, boolean dev, List<ScoringService.ItemResult> items, List<ScoringService.JudgeUsage> judgeCalls, Runnable ifOwned) {
        if (scorings.markDone(scoringId, Instant.now()) == 0) {
            log.warn("채점 결과를 버립니다: scoring={} 은 더 이상 RUNNING 이 아닙니다(끊김 처리됐거나 이미 끝남)", scoringId);
            return false;
        }
        ifOwned.run();
        Map<String, Long> callIds = new HashMap<>();
        for (ScoringService.JudgeUsage c : judgeCalls) {
            JudgeCall rec = calls.save(new JudgeCall(scoringId, cut(c.model(), 50),
                    (int) c.input(), (int) c.output(), (int) c.cached(), (int) c.cacheWrite(), c.batch()));
            callIds.put(c.judge(), rec.getId());
        }
        List<Check> applicable = AdditiveRubricService.checksFor(dev);
        for (ScoringService.ItemResult item : items) {
            for (ScoringService.CheckOutcome r : item.checks()) {
                Check c = applicable.stream().filter(x -> x.code().equals(r.code())).findFirst().orElseThrow();
                long checkId = catalog.checkId(RubricService.key(c));
                CheckResult saved = results.save(new CheckResult(scoringId, checkId, r.deducted(), r.status(), r.reason()));
                for (ScoringService.JudgeView view : r.judges()) {
                    Long callId = callIds.get(view.judge());
                    if (callId == null) continue;
                    Set<String> refs = new LinkedHashSet<>();
                    if (view.evidence() != null) {
                        for (String ref : view.evidence()) {
                            if (ref != null && !ref.isBlank()) refs.add(cut(ref, REF_MAX));
                        }
                    }
                    verdicts.save(new JudgeVerdict(saved.getId(), callId, view.violated(), view.count(), view.reason(), refs));
                }
            }
        }
        return true;
    }

    /** 바깥 트랜잭션이 롤백돼도 남도록 따로 커밋한다. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void fail(long scoringId, String error) {
        scorings.findById(scoringId).ifPresent(s -> s.fail(error == null ? "알 수 없는 오류" : error, Instant.now()));
    }

    private static String cut(String s, int max) {
        return s.length() > max ? s.substring(0, max) : s;
    }
}
