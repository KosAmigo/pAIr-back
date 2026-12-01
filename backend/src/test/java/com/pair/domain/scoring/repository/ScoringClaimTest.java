package com.pair.domain.scoring.repository;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import com.pair.domain.attempt.dto.AttemptStateDto;
import com.pair.domain.attempt.entity.Attempt;
import com.pair.domain.attempt.service.AttemptRegistryService;
import com.pair.domain.grader.dto.PromptVersionStateDto;
import com.pair.domain.scoring.entity.Scoring;
import com.pair.domain.scoring.service.ScoringService;
import com.pair.domain.scoring.service.TestPromptVersions;
import com.pair.domain.task.TestTasks;
import com.pair.domain.task.repository.TaskRepository;
import com.pair.global.config.ExamIntegrationTest;

/**
 * 채점 맡기(claim)와 생존 신호 (H2): 한 응시는 한 서버만 맡고, 생존 신호가 끊긴 채점만 다른 서버가 닫고 다시 맡는다.
 * 다른 테스트의 채점 행과 섞이지 않게 이 테스트가 만든 응시·작업자 이름만 본다.
 */
class ScoringClaimTest extends ExamIntegrationTest {

    static final Duration STALE = ScoringService.STALE_AFTER;

    @Autowired ScoringResultRepository records;
    @Autowired ScoringRepository scorings;
    @Autowired AttemptRegistryService registry;
    @Autowired TaskRepository taskRecords;
    @Autowired PromptVersionRepository promptVersions;
    @Autowired JdbcTemplate jdbc;
    @Autowired ScoringBatchRepository batchJobs;

    final Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
    final PromptVersionStateDto version = new PromptVersionStateDto("20261201-0900_claim-test", "claim", null, now, null, "규칙", Map.of());
    long versionId;

    @BeforeEach
    void setUp() {
        TestTasks.seed(taskRecords);
        TestPromptVersions.ensure(promptVersions, version);
        versionId = records.versionId(version);
    }

    long attempt(AttemptStateDto.Status status) {
        Attempt a = Attempt.self(1L, 1L, "gpt-test", now.minusSeconds(3600));
        a.sync(status, now.minusSeconds(600), now.minusSeconds(300));
        return registry.save(a).getId();
    }

    @Test
    void 채점중인_응시는_한_서버만_맡는다() {
        long id = attempt(AttemptStateDto.Status.SCORING);

        Optional<Long> a = records.claim(id, versionId, "prod:aaaa", STALE);
        Optional<Long> b = records.claim(id, versionId, "prod:bbbb", STALE);

        assertThat(a).isPresent();
        assertThat(b).isEmpty(); // a 의 생존 신호가 살아 있다
        Scoring s = scorings.findById(a.get()).orElseThrow();
        assertThat(s.getStatus()).isEqualTo("RUNNING");
        assertThat(s.getWorkerId()).isEqualTo("prod:aaaa");
        assertThat(s.getHeartbeatAt()).isNotNull();
    }

    @Test
    void 생존_신호가_끊긴_채점은_닫고_다른_서버가_맡는다() {
        long id = attempt(AttemptStateDto.Status.SCORING);
        long dead = records.claim(id, versionId, "prod:dead", STALE).orElseThrow();
        jdbc.update("update scorings set heartbeat_at = ? where scoring_id = ?", java.sql.Timestamp.from(now.minus(Duration.ofMinutes(3))), dead);

        long taken = records.claim(id, versionId, "prod:live", STALE).orElseThrow();

        assertThat(taken).isNotEqualTo(dead);
        Scoring closed = scorings.findById(dead).orElseThrow();
        assertThat(closed.getStatus()).isEqualTo("ERROR");
        assertThat(closed.getError()).isEqualTo(ScoringResultRepository.STALE);
        assertThat(scorings.findById(taken).orElseThrow().getWorkerId()).isEqualTo("prod:live");
    }

    @Test
    void 채점중이_아닌_응시는_맡지_않는다() {
        long done = attempt(AttemptStateDto.Status.DONE);
        assertThat(records.claim(done, versionId, "prod:aaaa", STALE)).isEmpty();
        assertThat(records.claim(987654321L, versionId, "prod:aaaa", STALE)).isEmpty(); // 없는 응시
    }

    @Test
    void 생존_신호는_내가_하는_RUNNING_채점만_갱신한다() {
        long id = attempt(AttemptStateDto.Status.SCORING);
        String me = "test:" + java.util.UUID.randomUUID().toString().substring(0, 8);
        long mine = records.claim(id, versionId, me, STALE).orElseThrow();
        Instant old = now.minus(Duration.ofMinutes(1));
        jdbc.update("update scorings set heartbeat_at = ? where scoring_id = ?", java.sql.Timestamp.from(old), mine);

        assertThat(records.heartbeat(me)).isEqualTo(1);
        assertThat(scorings.findById(mine).orElseThrow().getHeartbeatAt()).isAfter(old);

        records.fail(mine, "끝");
        assertThat(records.heartbeat(me)).isZero(); // 끝난 채점은 갱신하지 않는다
    }

    @Test
    void 끊긴_채점_찾기와_닫기는_한_번만_성공한다() {
        long id = attempt(AttemptStateDto.Status.SCORING);
        long sid = records.claim(id, versionId, "prod:dead", STALE).orElseThrow();
        Instant limit = now.minus(STALE);
        assertThat(scorings.findStaleRunning(limit)).extracting(Scoring::getId).doesNotContain(sid); // 아직 살아 있음

        jdbc.update("update scorings set heartbeat_at = null, started_at = ? where scoring_id = ?", // V45 전 기록: 신호 없음 → 시작 시각
                java.sql.Timestamp.from(now.minus(Duration.ofMinutes(10))), sid);
        assertThat(scorings.findStaleRunning(limit)).extracting(Scoring::getId).contains(sid);
        assertThat(scorings.closeStale(sid, limit, ScoringResultRepository.STALE, now)).isEqualTo(1);
        assertThat(scorings.closeStale(sid, limit, ScoringResultRepository.STALE, now)).isZero(); // 다른 서버가 또 닫으려 해도 0
        assertThat(scorings.findAttemptIdsStartedSince(java.util.List.of(id), now.minus(Duration.ofMinutes(5)))).isEmpty();
    }

    @Test
    void 실전_배치_채점중인_응시는_맡지_않고_끊긴_채점으로도_보지_않는다() {
        long id = attempt(AttemptStateDto.Status.SCORING);
        long batchScoring = records.start(id, version); // 배치 서비스가 만드는 채점 행(작업자·생존 신호 없음)
        batchJobs.saveAndFlush(new com.pair.domain.scoring.entity.ScoringBatch(id, batchScoring, now, now.plus(Duration.ofMinutes(10))));
        jdbc.update("update scorings set heartbeat_at = ?, started_at = ? where scoring_id = ?",
                java.sql.Timestamp.from(now.minus(Duration.ofMinutes(5))), java.sql.Timestamp.from(now.minus(Duration.ofMinutes(5))), batchScoring);
        Instant limit = now.minus(STALE);

        assertThat(records.claim(id, versionId, "prod:aaaa", STALE)).isEmpty();
        assertThat(scorings.findStaleRunning(limit)).extracting(Scoring::getId).doesNotContain(batchScoring);
        assertThat(scorings.closeStale(batchScoring, limit, ScoringResultRepository.STALE, now)).isZero();
        assertThat(batchJobs.findOpenAttemptIds(java.util.List.of(id))).containsExactly(id);
        assertThat(scorings.findById(batchScoring).orElseThrow().getStatus()).isEqualTo("RUNNING");
    }
}
