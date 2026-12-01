package com.pair.domain.scoring.repository;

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

/** 실제 응시 채점 결과를 채점 테이블(scorings, judge_calls, check_results, judge_verdicts)에 남긴다. */
@Component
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

    public ScoringResultRepository(ScoringCatalogService catalog, ScoringRepository scorings, JudgeCallRepository calls,
                          CheckResultRepository results, JudgeVerdictRepository verdicts, AttemptRepository attempts,
                          ScoringBatchRepository batches) {
        this.attempts = attempts;
        this.batches = batches;
        this.catalog = catalog;
        this.scorings = scorings;
        this.calls = calls;
        this.results = results;
        this.verdicts = verdicts;
    }

    /**
     * 채점을 시작했다고 남기고 scoring_id 를 돌려준다.
     * 트랜잭션을 걸지 않는다. 버전 등록(별도 트랜잭션)을 먼저 끝내고 scorings 행만 짧게 넣어, 채점 1건이 DB 연결을 둘 잡지 않게 한다.
     */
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

    /** 체크 결과와 모델별 판정을 저장하고 채점을 DONE 으로 바꾼다. */
    @Transactional
    public void finish(long scoringId, boolean dev, List<ScoringService.ItemResult> items, List<ScoringService.JudgeUsage> judgeCalls) {
        Map<String, Long> callIds = new HashMap<>();
        for (ScoringService.JudgeUsage c : judgeCalls) {
            JudgeCall rec = calls.save(new JudgeCall(scoringId, cut(c.model(), 50),
                    (int) c.input(), (int) c.output(), (int) c.cached(), c.batch()));
            callIds.put(c.judge(), rec.getId());
        }
        List<Check> applicable = RubricService.checksFor(dev);
        for (ScoringService.ItemResult item : items) {
            for (ScoringService.CheckOutcome r : item.checks()) {
                Check c = applicable.stream().filter(x -> x.code().equals(r.code())).findFirst().orElseThrow();
                long checkId = catalog.checkId(RubricService.key(c));
                CheckResult saved = results.save(new CheckResult(scoringId, checkId, r.deducted(), r.status(), r.reason()));
                for (ScoringService.JudgeView view : r.judges()) {
                    Long callId = callIds.get(view.judge());
                    if (callId == null) continue; // 호출 기록이 없는 판정은 연결할 수 없어 건너뜀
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
        scorings.findById(scoringId).orElseThrow().done(Instant.now());
    }

    /** 채점 실패를 남긴다. 바깥 트랜잭션이 롤백돼도 남도록 따로 커밋한다. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void fail(long scoringId, String error) {
        scorings.findById(scoringId).ifPresent(s -> s.fail(error == null ? "알 수 없는 오류" : error, Instant.now()));
    }

    private static String cut(String s, int max) {
        return s.length() > max ? s.substring(0, max) : s;
    }
}
