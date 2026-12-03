package com.pair.domain.attempt.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pair.domain.attempt.entity.Attempt;
import com.pair.domain.attempt.entity.AttemptReport;
import com.pair.domain.attempt.repository.AttemptReportRepository;
import com.pair.domain.attempt.repository.AttemptRepository;
import com.pair.domain.auth.AuthTestSupport;
import com.pair.domain.auth.entity.AuthAccount;
import com.pair.domain.auth.repository.AuthAccountRepository;
import com.pair.domain.auth.service.AuthService;
import com.pair.domain.rating.repository.RatingEventRepository;
import com.pair.domain.rating.service.RatingService;
import com.pair.domain.stats.service.AdminStatsService;
import com.pair.domain.task.TestTasks;
import com.pair.domain.task.repository.TaskRepository;
import com.pair.global.config.BearerIntegrationTest;

/**
 * 탈퇴 회원 응시 기록 파기: 탈퇴한 지 보관 기간이 지난 회원의 응시 내용(채팅·편집 코드·리포트의 대화 기록)만 비우고,
 * 점수·MMR 기록·응시 행은 남긴다. 아직 기간이 안 된 탈퇴 회원과 일반 회원은 건드리지 않는다.
 */
class WithdrawnRecordPurgeServiceTest extends BearerIntegrationTest {

    static final String REPORT = "{\"version\":2,\"total\":80,\"max\":100,\"taskTitle\":\"과제\",\"startedAt\":\"2026-01-01T00:00:00Z\","
            + "\"items\":[{\"key\":\"usage\",\"name\":\"AI 활용\",\"max\":20,\"score\":16,\"checks\":[{\"code\":\"U1\",\"reason\":\"비밀 판정 설명\"}]}],"
            + "\"notes\":[\"비밀 메모\"],\"transcript\":[{\"turn\":1,\"text\":\"비밀 대화\"}],\"summary\":\"비밀 요약\",\"hiddenTests\":[{\"name\":\"t\"}]}";

    @Autowired AuthService auth;
    @Autowired AuthAccountRepository accounts;
    @Autowired AttemptRepository attempts;
    @Autowired AttemptReportRepository reports;
    @Autowired TaskRepository tasks;
    @Autowired RatingService ratings;
    @Autowired RatingEventRepository events;
    @Autowired WithdrawnRecordPurgeService purge;
    @Autowired AttemptContentPurgeService content;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper json;

    @BeforeEach
    void seed() {
        TestTasks.seed(tasks);
    }

    private long signup() {
        return AuthTestSupport.signup(auth, mail, "탈퇴시험", "purge-" + UUID.randomUUID() + "@example.com").user().id();
    }

    /** 채팅 한 줄과 편집 파일 하나, 대화 기록이 든 리포트가 있는 응시 */
    private long attemptWithContent(long userId) {
        long id = attempts.saveAndFlush(Attempt.self(userId, 1L, "m", Instant.now().minusSeconds(300))).getId();
        reports.saveAndFlush(new AttemptReport(id, REPORT, Instant.now().minusSeconds(200).truncatedTo(ChronoUnit.MILLIS)));
        jdbc.update("insert into chat_turns (attempt_id, turn_no, role, content, created_at) values (?, 1, 'USER', '비밀 질문', current_timestamp)", id);
        jdbc.update("insert into attempt_files (attempt_id, path, content, updated_at) values (?, 'Main.java', '비밀 코드', current_timestamp)", id);
        return id;
    }

    private void withdraw(long userId, Duration ago) {
        AuthAccount a = accounts.findById(userId).orElseThrow();
        a.withdraw("withdrawn-" + UUID.randomUUID() + "@x.test", "!", Instant.now().minus(ago));
        accounts.saveAndFlush(a);
    }

    private String chat(long attemptId) {
        return jdbc.queryForObject("select content from chat_turns where attempt_id = ?", String.class, attemptId);
    }

    private String file(long attemptId) {
        return jdbc.queryForObject("select content from attempt_files where attempt_id = ?", String.class, attemptId);
    }

    @Test
    void blanksContentOfDueWithdrawnUserButKeepsScoresAndMmr() throws Exception {
        long userId = signup();
        long attemptId = attemptWithContent(userId);
        assertThat(ratings.applyScored(attemptId)).isEqualTo(RatingService.Outcome.APPLIED);
        Instant reportAt = reports.findById(attemptId).orElseThrow().getUpdatedAt();
        withdraw(userId, Duration.ofDays(400));

        assertThat(purge.purge(Instant.now())).isEqualTo(1);

        // 내용은 비었다
        assertThat(chat(attemptId)).isEmpty();
        assertThat(file(attemptId)).isEmpty();
        JsonNode report = json.readTree(reports.findById(attemptId).orElseThrow().getReport());
        assertThat(report.has("transcript")).isFalse();
        assertThat(report.has("notes")).isFalse();
        assertThat(report.has("summary")).isFalse();
        assertThat(report.has("hiddenTests")).isFalse();
        assertThat(report.path("items").get(0).has("checks")).isFalse();
        assertThat(report.path("purged").asBoolean()).isTrue();
        // 점수·메타는 남았다: MMR 다시 계산이 읽는 값 그대로
        assertThat(AdminStatsService.scoreOf(json, reports.findById(attemptId).orElseThrow().getReport())).isEqualTo(80.0);
        assertThat(report.path("items").get(0).path("score").asInt()).isEqualTo(16);
        assertThat(report.path("taskTitle").asText()).isEqualTo("과제");
        // MMR 반영 순서가 쓰는 갱신 시각과 MMR 기록, 응시 행은 그대로다
        assertThat(reports.findById(attemptId).orElseThrow().getUpdatedAt()).isEqualTo(reportAt);
        assertThat(events.existsByAttemptId(attemptId)).isTrue();
        assertThat(attempts.findById(attemptId).orElseThrow().isDeleted()).isTrue(); // 목록에서는 숨긴다
        assertThat(accounts.findById(userId).orElseThrow().getRecordsPurgedAt()).isNotNull();

        // 다시 돌려도 더 할 것이 없다
        assertThat(purge.purge(Instant.now())).isZero();
    }

    @Test
    void leavesActiveAndRecentlyWithdrawnUsersAlone() {
        long active = signup();
        long recent = signup();
        long activeAttempt = attemptWithContent(active);
        long recentAttempt = attemptWithContent(recent);
        withdraw(recent, Duration.ofDays(10)); // 보관 기간(365일)이 안 지났다

        purge.purge(Instant.now());

        for (long id : new long[] {activeAttempt, recentAttempt}) {
            assertThat(chat(id)).isEqualTo("비밀 질문");
            assertThat(file(id)).isEqualTo("비밀 코드");
            assertThat(reports.findById(id).orElseThrow().getReport()).isEqualTo(REPORT);
            assertThat(attempts.findById(id).orElseThrow().isDeleted()).isFalse();
        }
        assertThat(accounts.findById(recent).orElseThrow().getRecordsPurgedAt()).isNull();
    }

    @Test
    void reactivatingResetsThePurgeMarker() {
        long userId = signup();
        withdraw(userId, Duration.ofDays(400));
        purge.purge(Instant.now());
        AuthAccount a = accounts.findById(userId).orElseThrow();
        assertThat(a.getRecordsPurgedAt()).isNotNull();

        a.reactivate("again-" + UUID.randomUUID() + "@example.com", "다시", "hash");

        assertThat(a.getRecordsPurgedAt()).isNull(); // 다시 탈퇴하면 보관 기간을 새로 센다
    }

    @Test
    void scrubKeepsOnlyScoresAndMeta() throws Exception {
        JsonNode out = json.readTree(content.scrub(REPORT));

        assertThat(out.fieldNames()).toIterable().containsExactlyInAnyOrder("version", "total", "max", "taskTitle", "startedAt", "items", "purged");
        assertThat(content.scrub(content.scrub(REPORT))).isEqualTo(content.scrub(REPORT)); // 두 번 비워도 같다
        assertThat(content.scrub("not json")).isEqualTo("{\"purged\":true}");
    }
}
