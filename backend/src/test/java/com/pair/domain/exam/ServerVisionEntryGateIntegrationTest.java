package com.pair.domain.exam;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pair.domain.exam.dto.ConsentRequest;
import com.pair.domain.exam.dto.EntryInfoResponse;
import com.pair.domain.exam.dto.ExamSessionRequest;
import com.pair.domain.exam.dto.InvitesCreatedDto;
import com.pair.domain.exam.dto.ParticipantInputDto;
import com.pair.domain.exam.dto.SessionSummaryResponse;
import com.pair.domain.exam.repository.ExamParticipantRepository;
import com.pair.domain.exam.service.ExamEntryService;
import com.pair.domain.exam.service.ExamSessionService;
import com.pair.domain.exam.service.VisionHealthService;
import com.pair.domain.exam.service.VisionSessionService;
import com.pair.global.config.ExamIntegrationTest;
import com.pair.global.error.CodedException;

import jakarta.mail.internet.MimeMessage;

/** 서버 추론 회차는 추론 서버가 준비돼야만 입장 정보가 "준비됨"이고, 동의·입장이 통과한다 (준비 안 됨이면 503 VISION_SERVER_NOT_READY) */
@RecordApplicationEvents
class ServerVisionEntryGateIntegrationTest extends ExamIntegrationTest {

    static final String TASK = com.pair.domain.task.TestTasks.LIVE_DEV;
    /** 상태 확인 연속 실패 한계(failureThreshold 기본 3)를 넘기는 횟수 */
    static final int FAILS_TO_DOWN = 3;

    @Autowired ExamSessionService sessions;
    @Autowired ExamEntryService entry;
    @Autowired VisionHealthService health;
    @Autowired ExamParticipantRepository participants;
    @Autowired ObjectMapper json;
    @Autowired ApplicationEvents appEvents;
    @Autowired com.pair.domain.task.repository.TaskRepository taskRecords;
    @Autowired com.pair.domain.task.repository.TaskFileRepository taskFiles;
    @Autowired com.pair.domain.task.repository.TaskQuestionRepository taskQuestions;

    @BeforeEach
    void setUp() {
        when(mail.createMimeMessage()).thenAnswer(inv -> new MimeMessage((jakarta.mail.Session) null));
        com.pair.domain.task.TestTasks.seed(taskRecords, taskFiles, taskQuestions);
        health.recordSend(true); // 다른 테스트가 남긴 중단 상태를 걷는다
    }

    @AfterEach
    void restoreUp() {
        health.recordSend(true);
    }

    private void serverDown() {
        for (int i = 0; i < FAILS_TO_DOWN; i++) health.recordSend(false);
        assertThat(health.isUp()).isFalse();
    }

    private String inviteTo(boolean serverVision, String email) {
        return inviteTo(serverVision, true, email);
    }

    private String inviteTo(boolean serverVision, boolean proctoring, String email) {
        Instant start = Instant.now().plus(Duration.ofHours(2));
        SessionSummaryResponse s = sessions.create(
                new ExamSessionRequest(901L, "서버 추론 회차", start, start.plus(Duration.ofHours(1)), proctoring, List.of(TASK), serverVision), 1L);
        sessions.addParticipants(s.id(), List.of(new ParticipantInputDto("응시자", email)));
        Long pid = participants.findBySessionIdOrderByIdAsc(s.id()).stream().filter(p -> p.getEmail().equals(email)).findFirst().orElseThrow().getId();
        return appEvents.stream(InvitesCreatedDto.class).flatMap(e -> e.invites().stream())
                .filter(i -> i.participantId().equals(pid)).reduce((a, b) -> b).orElseThrow().token();
    }

    private ConsentRequest consentV3() {
        return new ConsentRequest(VisionSessionService.CONSENT_VERSION, json.createObjectNode().put("camera", "pass"));
    }

    @Test
    @DisplayName("추론 서버가 정상이면 서버 추론 회차는 요구함·준비됨으로 내려가고, 동의와 입장이 통과한다")
    void readyPasses() {
        String token = inviteTo(true, "ready@test.dev");

        EntryInfoResponse info = entry.info(token);
        assertThat(info.serverVision()).isTrue();
        assertThat(info.serverVisionReady()).isTrue();
        assertThat(info.consentVersionRequired()).isEqualTo("v3");
        assertThat(entry.consent(token, consentV3()).consented()).isTrue();
        assertThat(entry.enter(token).serverVisionReady()).isTrue();
    }

    @Test
    @DisplayName("추론 서버가 내려가 있으면 요구함·준비 안 됨으로 내려가고, 동의와 입장은 503 VISION_SERVER_NOT_READY 로 거절한다")
    void notReadyRejected() {
        String token = inviteTo(true, "gate-down@test.dev");
        serverDown();

        EntryInfoResponse info = entry.info(token);
        assertThat(info.serverVision()).isTrue();
        assertThat(info.serverVisionReady()).isFalse();
        assertThat(info.consentVersionRequired()).isEqualTo("v3");
        for (Runnable call : List.<Runnable>of(() -> entry.consent(token, consentV3()), () -> entry.enter(token), () -> entry.start(token))) {
            assertThatThrownBy(call::run).isInstanceOfSatisfying(CodedException.class, e -> {
                assertThat(e.code()).isEqualTo("VISION_SERVER_NOT_READY");
                assertThat(e.status().value()).isEqualTo(503);
                assertThat(e.getMessage()).contains("감독 서버");
            });
        }
        assertThat(participants.findAll().stream().filter(p -> p.getEmail().equals("gate-down@test.dev")).findFirst().orElseThrow().getEnteredAt()).isNull();
    }

    @Test
    @DisplayName("서버가 다시 올라오면 같은 링크로 바로 통과한다")
    void recoversWhenServerReturns() {
        String token = inviteTo(true, "back@test.dev");
        serverDown();
        assertThat(entry.info(token).serverVisionReady()).isFalse();

        health.recordSend(true);

        assertThat(entry.info(token).serverVisionReady()).isTrue();
        assertThat(entry.consent(token, consentV3()).consented()).isTrue();
    }

    @Test
    @DisplayName("서버 추론을 요구하지 않는 회차는 추론 서버가 내려가 있어도 막지 않는다")
    void nonServerVisionUnaffected() {
        String token = inviteTo(false, "plain@test.dev");
        serverDown();

        EntryInfoResponse info = entry.info(token);
        assertThat(info.serverVision()).isFalse();
        assertThat(info.serverVisionReady()).isFalse();
        assertThat(info.consentVersionRequired()).isEqualTo(ExamEntryService.BROWSER_CONSENT_VERSION);
        assertThat(entry.enter(token).serverVision()).isFalse();
    }

    @Test
    @DisplayName("감독을 끈 회차는 동의 문구가 없으므로 요구 버전이 none 이다")
    void noProctoringRequiresNoConsentText() {
        String token = inviteTo(false, false, "noproctor@test.dev");

        assertThat(entry.info(token).consentVersionRequired()).isEqualTo(ExamEntryService.NO_PROCTORING_CONSENT_VERSION);
    }
}
