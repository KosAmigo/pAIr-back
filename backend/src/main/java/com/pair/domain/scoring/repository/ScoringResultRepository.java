package com.pair.domain.scoring.repository;

import com.pair.domain.scoring.service.RubricService;
import com.pair.domain.scoring.service.ScoringCatalogService;
import com.pair.domain.scoring.service.ScoringService;
import java.time.Instant;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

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

    private final ScoringCatalogService catalog;
    private final ScoringRepository scorings;
    private final JudgeCallRepository calls;
    private final CheckResultRepository results;
    private final JudgeVerdictRepository verdicts;

    public ScoringResultRepository(ScoringCatalogService catalog, ScoringRepository scorings, JudgeCallRepository calls,
                          CheckResultRepository results, JudgeVerdictRepository verdicts) {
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
