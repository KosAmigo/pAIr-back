package com.pair.domain.exam.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import com.pair.domain.attempt.entity.Attempt;
import com.pair.domain.attempt.entity.AttemptReport;
import com.pair.domain.attempt.repository.AttemptReportRepository;
import com.pair.domain.attempt.repository.AttemptRepository;
import com.pair.domain.exam.entity.ExamParticipant;
import com.pair.domain.exam.entity.ExamSession;
import com.pair.domain.exam.repository.ExamParticipantRepository;
import com.pair.domain.exam.repository.ExamSessionRepository;
import com.pair.domain.task.TestTasks;
import com.pair.domain.task.repository.TaskRepository;
import com.pair.global.config.BearerIntegrationTest;
import com.pair.global.security.InviteTokenService;
import com.pair.infra.storage.SnapshotStorage;

/**
 * 실전 응시자 개인정보 파기: 종료(또는 취소) 뒤 보관 기간이 지난 회차의 참가자 이름·이메일을 익명으로 바꾸고,
 * 그 응시의 채팅·편집 코드·리포트 대화 기록을 비운다. 점수·응시 행·감독 이벤트 수는 남긴다.
 */
class ParticipantRecordPurgeServiceTest extends BearerIntegrationTest {

    static final String REPORT = "{\"version\":2,\"total\":70,\"max\":100,\"taskTitle\":\"과제\","
            + "\"items\":[{\"key\":\"usage\",\"name\":\"AI 활용\",\"max\":20,\"score\":14,\"checks\":[{\"code\":\"U1\",\"reason\":\"비밀 판정\"}]}],"
            + "\"transcript\":[{\"turn\":1,\"text\":\"비밀 대화\"}],\"summary\":\"비밀 요약\"}";
    static final Duration RETENTION = Duration.ofDays(365);

    @Autowired ParticipantRecordPurgeService purge;
    @Autowired ExamSessionRepository sessions;
    @Autowired ExamParticipantRepository participants;
    @Autowired AttemptRepository attempts;
    @Autowired AttemptReportRepository reports;
    @Autowired TaskRepository tasks;
    @Autowired SnapshotStorage storage;
    @Autowired JdbcTemplate jdbc;
    @Autowired com.pair.domain.exam.repository.ExamAuditLogRepository auditLogs;

    @BeforeEach
    void seed() {
        TestTasks.seed(tasks);
    }

    /** endsAt 이 now 보다 endedAgo 전인 회차 */
    private ExamSession session(Duration endedAgo) {
        Instant ends = Instant.now().minus(endedAgo);
        return sessions.saveAndFlush(new ExamSession(1L, "회차", ends.minusSeconds(3600), ends, false, List.of(1L), 1L, ends.minusSeconds(7200)));
    }

    private ExamParticipant participant(ExamSession s) {
        return participants.saveAndFlush(new ExamParticipant(s, UUID.randomUUID() + "@example.com", "김응시",
                InviteTokenService.hash(InviteTokenService.next()), Instant.now()));
    }

    /** 채팅·편집 코드·리포트가 있는 실전 응시 */
    private long attemptOf(ExamParticipant p) {
        long id = attempts.saveAndFlush(Attempt.live(p.getId(), 1L, "m", Instant.now().minusSeconds(300))).getId();
        reports.saveAndFlush(new AttemptReport(id, REPORT, Instant.now().minusSeconds(200)));
        jdbc.update("insert into chat_turns (attempt_id, turn_no, role, content, created_at) values (?, 1, 'USER', '비밀 질문', current_timestamp)", id);
        jdbc.update("insert into attempt_files (attempt_id, path, content, updated_at) values (?, 'Main.java', '비밀 코드', current_timestamp)", id);
        return id;
    }

    private String email(long participantId) {
        return jdbc.queryForObject("select email from exam_participants where participant_id = ?", String.class, participantId);
    }

    private String name(long participantId) {
        return jdbc.queryForObject("select name from exam_participants where participant_id = ?", String.class, participantId);
    }

    private String chat(long attemptId) {
        return jdbc.queryForObject("select content from chat_turns where attempt_id = ?", String.class, attemptId);
    }

    @Test
    void anonymizesDueParticipantAndBlanksContentButKeepsScores() {
        ExamSession s = session(RETENTION.plusDays(30));
        ExamParticipant p = participant(s);
        long attemptId = attemptOf(p);
        jdbc.update("update exam_participants set invite_error = 'a@b.c 로 보내지 못함' where participant_id = ?", p.getId());

        assertThat(purge.purge(Instant.now())).isEqualTo(1);

        assertThat(email(p.getId())).doesNotContain("example.com").endsWith("@purged.invalid");
        assertThat(name(p.getId())).isEqualTo("삭제됨");
        assertThat(jdbc.queryForObject("select invite_error from exam_participants where participant_id = ?", String.class, p.getId())).isNull();
        assertThat(jdbc.queryForObject("select purged_at from exam_participants where participant_id = ?", Object.class, p.getId())).isNotNull();
        assertThat(chat(attemptId)).isEmpty();
        assertThat(jdbc.queryForObject("select content from attempt_files where attempt_id = ?", String.class, attemptId)).isEmpty();
        String report = reports.findById(attemptId).orElseThrow().getReport();
        assertThat(report).contains("\"total\":70").contains("\"score\":14").doesNotContain("비밀");
        assertThat(attempts.findById(attemptId)).isPresent(); // 응시 행(점수의 근거)은 남는다
    }

    @Test
    void leavesRecentAndLiveSessionsAlone() {
        ExamParticipant recent = participant(session(Duration.ofDays(10)));
        ExamParticipant live = participant(sessions.saveAndFlush(new ExamSession(1L, "진행", Instant.now().minusSeconds(60),
                Instant.now().plusSeconds(3600), false, List.of(1L), 1L, Instant.now().minusSeconds(7200))));
        long recentAttempt = attemptOf(recent);
        long liveAttempt = attemptOf(live);

        purge.purge(Instant.now());

        for (ExamParticipant p : List.of(recent, live)) {
            assertThat(email(p.getId())).isEqualTo(p.getEmail());
            assertThat(name(p.getId())).isEqualTo("김응시");
        }
        assertThat(chat(recentAttempt)).isEqualTo("비밀 질문");
        assertThat(chat(liveAttempt)).isEqualTo("비밀 질문");
    }

    @Test
    void canceledSessionIsCountedFromCancelTime() {
        ExamSession s = sessions.saveAndFlush(new ExamSession(1L, "취소", Instant.now().plus(Duration.ofDays(30)),
                Instant.now().plus(Duration.ofDays(30)).plusSeconds(3600), false, List.of(1L), 1L, Instant.now().minus(Duration.ofDays(500))));
        ExamParticipant p = participant(s);
        jdbc.update("update exam_sessions set canceled_at = ? where session_id = ?", java.sql.Timestamp.from(Instant.now().minus(RETENTION.plusDays(1))), s.getId());

        assertThat(purge.purge(Instant.now())).isEqualTo(1);
        assertThat(email(p.getId())).endsWith("@purged.invalid");
    }

    @Test
    void doesNotProcessAlreadyPurgedAgain() {
        ExamParticipant p = participant(session(RETENTION.plusDays(1)));

        assertThat(purge.purge(Instant.now())).isEqualTo(1);
        String first = jdbc.queryForObject("select purged_at from exam_participants where participant_id = ?", String.class, p.getId());

        assertThat(purge.purge(Instant.now())).isZero();
        assertThat(jdbc.queryForObject("select purged_at from exam_participants where participant_id = ?", String.class, p.getId())).isEqualTo(first);
    }

    @Test
    void limitsParticipantsPerRun() {
        ExamSession s = session(RETENTION.plusDays(1));
        for (int i = 0; i < ParticipantRecordPurgeService.PARTICIPANTS_PER_RUN + 3; i++) participant(s);
        long before = jdbc.queryForObject("select count(*) from exam_participants where purged_at is null and session_id = ?", Long.class, s.getId());

        assertThat(purge.purge(Instant.now())).isEqualTo(ParticipantRecordPurgeService.PARTICIPANTS_PER_RUN);
        long after = jdbc.queryForObject("select count(*) from exam_participants where purged_at is null and session_id = ?", Long.class, s.getId());
        assertThat(before - after).isEqualTo(ParticipantRecordPurgeService.PARTICIPANTS_PER_RUN);
        purge.purge(Instant.now()); // 남은 몇 명은 다음 주기에 처리된다. 다른 테스트에 남기지 않게 비운다
    }

    @Test
    void deletesUploadedCsvOnceEveryParticipantOfTheSessionIsPurged() {
        ExamSession s = session(RETENTION.plusDays(1));
        String key = SnapshotStorage.csvKeyOf(s.getId(), 1L);
        storage.put(key, "name,email\n김응시,a@example.com\n".getBytes(StandardCharsets.UTF_8));
        jdbc.update("update exam_sessions set participants_csv_key = ? where session_id = ?", key, s.getId());
        participant(s);

        purge.purge(Instant.now());

        assertThat(storage.get(key)).isEmpty();
        assertThat(jdbc.queryForObject("select participants_csv_key from exam_sessions where session_id = ?", String.class, s.getId())).isNull();
    }

    @Test
    void purgeKeepsAuditLogs() {
        ExamSession s = session(RETENTION.plusDays(30));
        ExamParticipant p = participant(s);
        auditLogs.save(new com.pair.domain.exam.entity.ExamAuditLog(1L, s.getId(), p.getId(), 1L, "MANAGER",
                com.pair.domain.exam.entity.ExamAuditLog.Action.PARTICIPANT_REMOVED, "{}", Instant.now()));

        assertThat(purge.purge(Instant.now())).isGreaterThanOrEqualTo(1);

        assertThat(auditLogs.findBySessionIdOrderByIdAsc(s.getId())).hasSize(1);
    }
}
