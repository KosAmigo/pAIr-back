package com.pair.domain.exam;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import com.pair.domain.attempt.dto.AttemptStateDto;
import com.pair.domain.attempt.entity.Attempt;
import com.pair.domain.attempt.repository.AttemptStateRepository;
import com.pair.domain.attempt.service.AttemptRegistryService;
import com.pair.domain.exam.entity.ExamParticipant;
import com.pair.domain.exam.entity.ExamSession;
import com.pair.domain.exam.repository.ExamParticipantRepository;
import com.pair.domain.exam.repository.ExamSessionRepository;
import com.pair.domain.exam.service.ExamEntryService;
import com.pair.domain.exam.service.ParticipantProgressService;
import com.pair.domain.exam.service.SessionResultService;
import com.pair.domain.task.TestTasks;
import com.pair.domain.task.repository.TaskRepository;
import com.pair.global.config.BearerIntegrationTest;
import com.pair.global.security.InviteTokenService;

import jakarta.persistence.EntityManagerFactory;

/**
 * 회차 규모(응시자 수)가 커져도 회차 결과와 "모두 제출했는가" 점검이 읽는 양이 응시자 수에 비례해 늘지 않는지 고정한다.
 * 쿼리 한 번이 DB 왕복 한 번이라, 응시자마다 쿼리를 날리면 그대로 느려진다.
 */
class ReviewNExamMeasureTest extends BearerIntegrationTest {

    private static final long COMPANY = 41701L;

    @Autowired ExamSessionRepository sessions;
    @Autowired ExamParticipantRepository participants;
    @Autowired AttemptRegistryService registry;
    @Autowired AttemptStateRepository store;
    @Autowired TaskRepository tasks;
    @Autowired SessionResultService results;
    @Autowired ParticipantProgressService progress;
    @Autowired ExamEntryService entry;
    @Autowired EntityManagerFactory emf;

    private Long task1;
    private Long task2;

    @BeforeEach
    void setUp() {
        TestTasks.seed(tasks);
        task1 = tasks.findByCode(TestTasks.LIVE_DEV).orElseThrow().getId();
        task2 = tasks.findByCode(TestTasks.LIVE_BIZ).orElseThrow().getId();
    }

    private Statistics stats() {
        Statistics s = emf.unwrap(SessionFactory.class).getStatistics();
        s.clear();
        return s;
    }

    /** 응시자 n 명이 과제 2개를 모두 제출하고 채점까지 끝난(DONE) 진행 중 회차 */
    private ExamSession finishedSession(int n, boolean submittedOnly) {
        Instant now = Instant.now();
        ExamSession session = sessions.save(new ExamSession(COMPANY, "회차" + n, now.minusSeconds(600), now.plusSeconds(3600), true,
                List.of(task1, task2), 1L, now));
        for (int i = 0; i < n; i++) {
            ExamParticipant p = participants.save(new ExamParticipant(session, UUID.randomUUID() + "@example.com", "응시자" + i,
                    InviteTokenService.hash(InviteTokenService.next()), now));
            for (Long t : List.of(task1, task2)) {
                String id = registry.save(Attempt.live(p.getId(), t, "test", now.minusSeconds(500))).getId().toString();
                store.create(state(id), Map.of("src/A.java", "class A {}"));
                if (!submittedOnly) store.writeReport(id, report());
                store.save(store.load(id).withSubmitted(now).withStatus(submittedOnly ? AttemptStateDto.Status.FOLLOWUP : AttemptStateDto.Status.DONE));
            }
        }
        return session;
    }

    private static AttemptStateDto state(String id) {
        Instant now = Instant.now();
        return new AttemptStateDto(id, TestTasks.LIVE_DEV, "openai", "test", now, now, now, null, AttemptStateDto.Status.SOLVING, List.of(), null, null);
    }

    private static Map<String, Object> report() {
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("version", 2);
        r.put("total", 70);
        r.put("max", 100);
        r.put("items", List.of(Map.of("key", "control", "name", "control", "max", 20, "score", 10, "checks", List.of()),
                Map.of("key", "delivery", "name", "delivery", "max", 80, "score", 60, "checks", List.of())));
        return r;
    }

    @Test
    void 회차_결과의_쿼리_수() {
        ExamSession small = finishedSession(5, false);
        ExamSession big = finishedSession(25, false);
        Statistics a = stats();
        results.result(small.getId());
        long few = a.getPrepareStatementCount();
        Statistics b = stats();
        var res = results.result(big.getId());
        long many = b.getPrepareStatementCount();
        System.out.println("[N3] 회차 결과 statements: 응시자 5명=" + few + ", 25명=" + many + " (응시 " + 5 * 2 + "개 vs " + 25 * 2 + "개)");
        assertThat(res.rows()).hasSize(25);
        assertThat(many).as("응시자 수와 무관해야 한다").isEqualTo(few);
    }

    @Test
    void 모두_제출했는가_점검이_읽는_엔티티_수() {
        ExamSession small = finishedSession(5, true);
        ExamSession big = finishedSession(25, true);
        Statistics a = stats();
        boolean s = progress.allSubmitted(small.getId());
        long fewLoads = a.getEntityLoadCount();
        long fewStatements = a.getPrepareStatementCount();
        Statistics b = stats();
        boolean g = progress.allSubmitted(big.getId());
        long manyLoads = b.getEntityLoadCount();
        long manyStatements = b.getPrepareStatementCount();
        System.out.println("[N4] allSubmitted 엔티티 로드/쿼리: 5명=" + fewLoads + "/" + fewStatements + ", 25명=" + manyLoads + "/" + manyStatements);
        assertThat(s).isTrue();
        assertThat(g).isTrue();
        assertThat(manyLoads).as("읽는 엔티티 수가 응시자 수에 비례하지 않아야 한다").isEqualTo(fewLoads);
    }

    @Test
    void 모두_제출했는가는_하나라도_덜_냈으면_거짓이다() {
        ExamSession s = finishedSession(3, true);
        assertThat(progress.allSubmitted(s.getId())).isTrue();
        List<ExamParticipant> ps = participants.findBySessionIdOrderByIdAsc(s.getId());
        // 한 명의 응시 하나가 아직 풀이 중
        jdbc.update("update attempts set submitted_at = null, status = 'SOLVING' where attempt_id = (select min(attempt_id) from attempts where participant_id = ?)", ps.get(0).getId());
        assertThat(progress.allSubmitted(s.getId())).isFalse();
        jdbc.update("update attempts set submitted_at = ?, status = 'FOLLOWUP' where participant_id = ?", java.sql.Timestamp.from(Instant.now()), ps.get(0).getId());
        assertThat(progress.allSubmitted(s.getId())).isTrue();
        // 과제 둘 중 하나만 시작한 사람이 있으면 거짓
        jdbc.update("delete from attempts where attempt_id = (select max(attempt_id) from attempts where participant_id = ?)", ps.get(1).getId());
        assertThat(progress.allSubmitted(s.getId())).isFalse();
        // 아직 시작하지 않은 대상자가 있어도 거짓, 대상자가 없는 회차도 거짓
        ExamSession empty = sessions.save(new ExamSession(COMPANY, "빈 회차", Instant.now().minusSeconds(60), Instant.now().plusSeconds(600), true,
                List.of(task1, task2), 1L, Instant.now()));
        assertThat(progress.allSubmitted(empty.getId())).isFalse();
        participants.save(new ExamParticipant(empty, UUID.randomUUID() + "@example.com", "안 시작", InviteTokenService.hash(InviteTokenService.next()), Instant.now()));
        assertThat(progress.allSubmitted(empty.getId())).isFalse();
    }

    @Test
    void 하트비트_한_번의_쿼리_수() {
        ExamSession session = finishedSession(1, true);
        String token = InviteTokenService.next();
        ExamParticipant p = participants.findBySessionIdOrderByIdAsc(session.getId()).getFirst();
        jdbcUpdateToken(p.getId(), token);
        // 아직 제출 전 응시로 되돌린다(하트비트는 풀이 중인 응시자의 신호)
        jdbc.update("update attempts set submitted_at = null, status = 'SOLVING' where participant_id = ?", p.getId());
        Statistics s = stats();
        var hb = entry.heartbeat(token);
        System.out.println("[N5] heartbeat statements=" + s.getPrepareStatementCount() + " expired=" + hb.expired());
    }

    @Autowired org.springframework.jdbc.core.JdbcTemplate jdbc;

    private void jdbcUpdateToken(Long participantId, String token) {
        jdbc.update("update exam_participants set invite_token_hash = ? where participant_id = ?", InviteTokenService.hash(token), participantId);
    }
}
