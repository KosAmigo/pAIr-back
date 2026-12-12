package com.pair.domain.exam;

import org.junit.jupiter.api.Tag;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import com.pair.domain.exam.exception.ExamParticipantStateException;
import com.pair.domain.exam.exception.ExamSessionStateException;
import com.pair.global.error.BadRequestException;
import com.pair.global.error.NotFoundException;

import jakarta.mail.Address;
import jakarta.mail.Message;
import jakarta.mail.internet.MimeMessage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pair.domain.attempt.repository.AttemptStateRepository;
import com.pair.domain.exam.entity.ExamParticipant;
import com.pair.domain.exam.entity.ExamSession;
import com.pair.domain.exam.entity.ProctorEvent;
import com.pair.domain.exam.repository.ExamParticipantRepository;
import com.pair.domain.exam.service.AttemptSubmitService;
import com.pair.domain.attempt.service.AttemptDeadlineService;
import com.pair.domain.exam.service.AutoSubmitService;
import com.pair.domain.exam.service.ExamEntryService;
import com.pair.domain.exam.exception.LinkExpiredException;
import com.pair.domain.exam.service.ExamSessionService;
import com.pair.global.security.InviteTokenService;
import com.pair.domain.exam.dto.ClipFrameDto;
import com.pair.domain.exam.dto.InvitesCreatedDto;
import com.pair.domain.exam.dto.RetentionResponse;
import com.pair.domain.exam.repository.ProctorEventRepository;
import com.pair.domain.exam.service.ProctorService;
import com.pair.domain.exam.service.ReminderService;
import com.pair.domain.exam.dto.SessionNoticeDto;
import com.pair.domain.exam.service.SessionResultService;
import com.pair.infra.storage.SnapshotStorage;
import com.pair.domain.exam.dto.AddParticipantsResponse;
import com.pair.domain.exam.dto.ConsentRequest;
import com.pair.domain.exam.dto.EntryInfoResponse;
import com.pair.domain.exam.dto.ParticipantInputDto;
import com.pair.domain.exam.dto.ProctorEventRequest;
import com.pair.domain.exam.dto.ProctorEventResponse;
import com.pair.domain.exam.dto.ExamSessionRequest;
import com.pair.domain.exam.dto.SessionSummaryResponse;

/**
 * 회차 전체 흐름 통합 테스트 (H2 메모리 DB).
 * 응시(attempt) 생성·제출은 팀원 1 영역이라 AttemptSubmitService 를 가짜로 바꾸고, 메일 서버도 가짜로 둔다.
 * 서버 시각은 MutableClock 으로 움직인다.
 */
@SpringBootTest
@ActiveProfiles("examtest")
@RecordApplicationEvents
@Tag("slow")
class ExamFlowIntegrationTest {

    static final Instant T0 = Instant.parse("2026-12-01T00:00:00Z");
    /** 회차에는 기업 실전(LIVE) 과제를 건다. 내용 파일은 원본(order-deadlock, pricing-plan) 것을 쓴다 */
    static final String TASK = com.pair.domain.task.TestTasks.LIVE_DEV;
    static final String TASK2 = com.pair.domain.task.TestTasks.LIVE_BIZ;
    /** 최소한의 JPEG (FF D8 FF 로 시작) */
    static final byte[] JPEG = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0, 16, 'J', 'F', 'I', 'F'};

    @TempDir
    static Path dataDir;

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("pair.data-dir", () -> dataDir.toString());
    }

    @TestConfiguration
    static class ClockConfig {
        @Bean
        @Primary
        MutableClock testClock() {
            return new MutableClock(T0);
        }
    }

    @Autowired MutableClock clock;
    @Autowired ExamSessionService sessions;
    @Autowired ExamEntryService entry;
    @Autowired com.pair.domain.company.repository.CompanyRepository companies;
    @Autowired AutoSubmitService autoSubmit;
    @Autowired ProctorService proctor;
    @Autowired ProctorEventRepository eventRepo;
    @Autowired com.pair.domain.exam.service.ConnectionGraceService grace;
    @Autowired SessionResultService results;
    @Autowired ExamParticipantRepository participants;
    @Autowired AttemptStateRepository attemptStore;
    @Autowired ObjectMapper json;
    @Autowired ReminderService reminders;
    @Autowired SnapshotStorage storage;
    @Autowired ApplicationEvents appEvents;

    @MockitoBean AttemptSubmitService attempts;
    @MockitoBean JavaMailSender mail;

    @Autowired com.pair.domain.task.repository.TaskRepository taskRecords;
    @Autowired com.pair.domain.task.repository.TaskFileRepository taskFiles;
    @Autowired com.pair.domain.task.repository.TaskQuestionRepository taskQuestions;

    @BeforeEach
    void setUp() {
        clock.set(T0);
        grace.markServerStarted(); // 컨텍스트를 공유하므로 앞선 테스트가 옮긴 "서버가 켜진 시각"을 되돌린다
        // 메일은 HTML 본문을 담는 MimeMessage 로 보낸다. 세션 없이도 만들어진다
        when(mail.createMimeMessage()).thenAnswer(inv -> new MimeMessage((jakarta.mail.Session) null));
        // 테스트 DB 는 Flyway 를 안 돌리므로 V3 시드와 같은 과제 행을 넣는다
        com.pair.domain.task.TestTasks.seed(taskRecords, taskFiles, taskQuestions);
        when(attempts.submitAll(anyCollection())).thenAnswer(inv -> new java.util.ArrayList<String>(inv.getArgument(0)));
        when(attempts.submitOne(anyString())).thenReturn(true);
    }

    // ── 회차 ──

    @Test
    @DisplayName("회차를 만들고 목록에서 인원 수를 함께 본다")
    void createAndList() {
        Long company = 101L;
        SessionSummaryResponse s = createSession(company, true);
        sessions.addParticipants(s.id(), List.of(new ParticipantInputDto("김응시", "a@test.dev")));

        List<SessionSummaryResponse> list = sessions.list(company);

        assertThat(list).hasSize(1);
        assertThat(list.getFirst().participants()).isEqualTo(1);
        assertThat(list.getFirst().phase()).isEqualTo(ExamSession.Phase.UPCOMING);
    }

    @Test
    @DisplayName("시작 시각이 지난 회차는 수정·취소할 수 없다")
    void cannotEditAfterStart() {
        SessionSummaryResponse s = createSession(102L, true);
        clock.set(s.startsAt().plusSeconds(1));

        assertThatThrownBy(() -> sessions.cancel(s.id())).isInstanceOf(ExamSessionStateException.class)
                .satisfies(e -> assertThat(((ExamSessionStateException) e).code()).isEqualTo("EXAM_SESSION_STATE_INVALID"));
        assertThatThrownBy(() -> sessions.update(s.id(), request(102L, true))).isInstanceOf(ExamSessionStateException.class);
    }

    @Test
    @DisplayName("취소: 지우지 않고 canceled_at 을 남기고, 입장·시작·자동 제출 대상에서 빠지며 대상자에게 안내 메일을 보낸다")
    void cancelKeepsRecordAndNotifies() {
        SessionSummaryResponse s = createSession(114L, false);
        String token = invite(s.id(), "cancel@test.dev");

        SessionSummaryResponse canceled = sessions.cancel(s.id());

        assertThat(canceled.phase()).isEqualTo(ExamSession.Phase.CANCELED);
        assertThat(canceled.canceledAt()).isEqualTo(T0);
        assertThat(sessions.list(114L)).singleElement().extracting(SessionSummaryResponse::phase).isEqualTo(ExamSession.Phase.CANCELED);
        assertThat(appEvents.stream(SessionNoticeDto.class))
                .anySatisfy(n -> assertThat(n.kind()).isEqualTo(SessionNoticeDto.Kind.CANCELED));
        verify(mail, timeout(3000).atLeastOnce()).send(org.mockito.ArgumentMatchers.<MimeMessage>argThat(
                m -> subjectOf(m).contains("취소")));

        assertThatThrownBy(() -> entry.enter(token)).hasMessageContaining("취소");
        assertThatThrownBy(() -> sessions.cancel(s.id())).hasMessageContaining("취소한 회차");
        clock.set(s.startsAt());
        assertThatThrownBy(() -> entry.start(token)).hasMessageContaining("취소");
        clock.set(s.endsAt().plusSeconds(1));
        assertThat(autoSubmit.dueSessionIds()).doesNotContain(s.id());
    }

    @Test
    @DisplayName("시작 전 수정: 일시가 바뀌면 초대 메일을 새 링크로 다시 보내고, 이름만 바뀌면 변경 안내, 같으면 아무것도 안 보낸다")
    void updateNotifiesOnlyWhenChanged() {
        SessionSummaryResponse s = createSession(115L, true);
        String oldToken = invite(s.id(), "change@test.dev");
        ExamSessionRequest same = new ExamSessionRequest(115L, s.title(), s.startsAt(), s.endsAt(), true, List.of(TASK));

        sessions.update(s.id(), same);
        assertThat(appEvents.stream(SessionNoticeDto.class)).isEmpty();

        sessions.update(s.id(), new ExamSessionRequest(115L, s.title() + " 수정", s.startsAt(), s.endsAt(), true, List.of(TASK)));
        assertThat(appEvents.stream(SessionNoticeDto.class)).singleElement()
                .satisfies(n -> assertThat(n.kind()).isEqualTo(SessionNoticeDto.Kind.CHANGED));

        sessions.update(s.id(), new ExamSessionRequest(115L, s.title() + " 수정", s.startsAt().plusSeconds(60), s.endsAt(), true, List.of(TASK)));
        String newToken = lastToken(participant(s.id(), "change@test.dev").getId());
        assertThat(newToken).isNotEqualTo(oldToken);
        assertThat(appEvents.stream(SessionNoticeDto.class)).hasSize(1);
    }

    @Test
    @DisplayName("엑셀 양식: 내려받은 양식을 그대로 읽을 수 있고, 결과 엑셀이 만들어진다")
    void xlsxRoundTrip() {
        byte[] template = com.pair.domain.exam.service.ParticipantWorkbookService.participantsTemplate();
        var rows = com.pair.domain.exam.service.ParticipantCsvService.parse(template, 1000);
        assertThat(rows).as("지우지 않은 예시 행은 등록하지 않는다").isEmpty();

        SessionSummaryResponse s = createSession(116L, true);
        invite(s.id(), "x@test.dev");
        byte[] xlsx = results.xlsx(s.id());
        assertThat(com.pair.domain.exam.service.ParticipantWorkbookService.isXlsx(xlsx)).isTrue();
        // 눈으로 확인하려고 파일로 남긴다 (build/xlsx-samples)
        try {
            java.nio.file.Path dir = java.nio.file.Path.of("build", "xlsx-samples");
            java.nio.file.Files.createDirectories(dir);
            java.nio.file.Files.write(dir.resolve("대상자_양식.xlsx"), template);
            java.nio.file.Files.write(dir.resolve("회차_결과.xlsx"), xlsx);
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    @DisplayName("명단에서 빼기: 시작 전·입장 전만, 다른 회차 번호로는 못 뺀다")
    void removeParticipant() {
        SessionSummaryResponse s = createSession(121L, false);
        String entered = invite(s.id(), "in@test.dev");
        invite(s.id(), "out@test.dev");
        entry.enter(entered);
        Long out = participant(s.id(), "out@test.dev").getId();
        Long in = participant(s.id(), "in@test.dev").getId();

        assertThatThrownBy(() -> sessions.removeParticipant(s.id() + 999, out)).isInstanceOf(NotFoundException.class)
                .satisfies(e -> assertThat(((NotFoundException) e).code()).isEqualTo("EXAM_PARTICIPANT_NOT_FOUND"));
        assertThatThrownBy(() -> sessions.removeParticipant(s.id(), in)).hasMessageContaining("입장한");
        sessions.removeParticipant(s.id(), out);

        assertThat(participants.findBySessionIdOrderByIdAsc(s.id())).extracting(ExamParticipant::getEmail).containsExactly("in@test.dev");
    }

    @Test
    @DisplayName("없는 과제로는 회차를 만들 수 없다")
    void rejectsUnknownTask() {
        ExamSessionRequest req = new ExamSessionRequest(103L, "t", T0.plusSeconds(60), T0.plusSeconds(3600), true, List.of("no-such-task"));
        assertThatThrownBy(() -> sessions.create(req, 1L)).isInstanceOf(com.pair.domain.task.exception.TaskNotFoundException.class);
    }

    // ── 대상자 ──

    @Test
    @DisplayName("대상자 추가: 형식 오류·목록 안 중복·이미 등록된 이메일은 이유와 함께 건너뛴다")
    void addParticipantsRejectsBadRows() {
        SessionSummaryResponse s = createSession(104L, true);
        sessions.addParticipants(s.id(), List.of(new ParticipantInputDto("기존", "old@test.dev")));

        AddParticipantsResponse r = sessions.addParticipants(s.id(), List.of(
                new ParticipantInputDto("정상", "Ok@Test.dev"),
                new ParticipantInputDto("형식오류", "not-an-email"),
                new ParticipantInputDto("중복", "ok@test.dev"),
                new ParticipantInputDto("기존", "OLD@test.dev")));

        assertThat(r.added()).isEqualTo(1);
        assertThat(r.rejected()).extracting(x -> x.line() + ":" + x.reason())
                .containsExactly("2:이메일 형식이 아닙니다.", "3:목록 안에서 이메일이 중복됩니다.", "4:이미 등록된 대상자입니다.");
    }

    @Test
    @DisplayName("CSV 업로드: 헤더 순서가 달라도 읽고, 거절 사유는 CSV 줄 번호로, 원본은 저장소에 남긴다")
    void importCsv() {
        SessionSummaryResponse s = createSession(105L, true);
        byte[] csv = "\uFEFF이메일,이름\r\nx1@test.dev,일번\r\n,\r\nbad,\"이, 번\"\r\n".getBytes(StandardCharsets.UTF_8);

        AddParticipantsResponse r = sessions.importCsv(s.id(), csv, false);

        assertThat(r.added()).isEqualTo(1);
        assertThat(r.rejected()).singleElement().satisfies(x -> {
            assertThat(x.line()).isEqualTo(4);
            assertThat(x.name()).isEqualTo("이, 번");
        });
        String key = sessionsRepo().findById(s.id()).orElseThrow().getParticipantsCsvKey();
        assertThat(key).startsWith("participant-csv/" + s.id() + "/");
        assertThat(storage.get(key)).contains(csv);
    }

    @Test
    @DisplayName("CSV 미리 보기: 저장하지 않고 들어갈 인원과 거절 사유만 돌려준다. 엑셀 한글판(MS949) CSV 도 읽는다")
    void previewCsv() {
        SessionSummaryResponse s = createSession(116L, true);
        invite(s.id(), "dup@test.dev");
        byte[] csv = "이름,이메일\r\n새사람,new@test.dev\r\n기존,dup@test.dev\r\n".getBytes(java.nio.charset.Charset.forName("MS949"));

        AddParticipantsResponse r = sessions.importCsv(s.id(), csv, true);

        assertThat(r.added()).isEqualTo(1);
        assertThat(r.rejected()).singleElement().satisfies(x -> {
            assertThat(x.line()).isEqualTo(3);
            assertThat(x.reason()).contains("이미 등록");
        });
        assertThat(participants.findBySessionIdOrderByIdAsc(s.id())).hasSize(1); // 저장 안 함
        assertThat(sessionsRepo().findById(s.id()).orElseThrow().getParticipantsCsvKey()).isNull();
    }

    @Test
    @DisplayName("입장 정보에는 회차를 연 회사 이름이 담긴다 (입장권·대기실의 회사 칸)")
    void entryInfoHasCompanyName() {
        var company = companies.saveAndFlush(new com.pair.domain.company.entity.Company("아미고테크", null, null, T0));
        SessionSummaryResponse s = createSession(company.getId(), true);
        String token = invite(s.id(), "company-name@test.dev");

        assertThat(entry.info(token).companyName()).isEqualTo("아미고테크");
        // 콘솔 회차 응답에도 회사 번호 대신 보여 줄 회사 이름이 온다(목록·상세·만들기 응답)
        assertThat(s.companyName()).isEqualTo("아미고테크");
        assertThat(sessions.detail(s.id()).session().companyName()).isEqualTo("아미고테크");
        assertThat(sessions.listAll()).filteredOn(x -> x.id().equals(s.id())).singleElement()
                .satisfies(x -> assertThat(x.companyName()).isEqualTo("아미고테크"));
    }

    @Test
    @DisplayName("입장 토큰: DB 에는 SHA-256 해시만 있고, 다시 보내면 새 토큰이 나와 이전 링크는 막힌다")
    void tokenHashAndReissue() {
        SessionSummaryResponse s = createSession(117L, true);
        String first = invite(s.id(), "token@test.dev");
        ExamParticipant p = participant(s.id(), "token@test.dev");
        assertThat(p.getInviteTokenHash()).hasSize(64).isEqualTo(InviteTokenService.hash(first)).isNotEqualTo(first);

        clock.advance(Duration.ofMinutes(1));
        sessions.resendInvite(s.id(), p.getId());
        String second = lastToken(p.getId());

        assertThat(second).isNotEqualTo(first);
        assertThat(entry.info(second).email()).isEqualTo("token@test.dev");
        assertThatThrownBy(() -> entry.info(first)).isInstanceOf(NotFoundException.class);
        assertThat(participant(s.id(), "token@test.dev").getInvitedAt()).isEqualTo(T0.plus(Duration.ofMinutes(1)));
    }

    @Test
    @DisplayName("하루 전 알림: 시작 24시간 안에 들어오면 한 번만 보내고, 24시간 안에 초대된 사람은 건너뛴다")
    void reminderOncePerParticipant() throws InterruptedException {
        ExamSessionRequest req = new ExamSessionRequest(118L, "알림 회차", T0.plus(Duration.ofDays(3)), T0.plus(Duration.ofDays(3)).plusSeconds(3600),
                false, List.of(TASK));
        SessionSummaryResponse s = sessions.create(req, 1L);
        invite(s.id(), "early@test.dev");
        awaitInviteStatus(s.id(), "early@test.dev", ExamParticipant.InviteStatus.SENT);

        clock.set(s.startsAt().minus(Duration.ofHours(25)));
        assertThat(reminders.claimDue()).isEmpty(); // 아직 24시간 전이 아님

        clock.set(s.startsAt().minus(Duration.ofHours(23)));
        invite(s.id(), "late@test.dev"); // 24시간 안에 초대됨
        awaitInviteStatus(s.id(), "late@test.dev", ExamParticipant.InviteStatus.SENT);
        List<Long> due = reminders.claimDue();

        assertThat(due).containsExactly(participant(s.id(), "early@test.dev").getId());
        assertThat(participant(s.id(), "early@test.dev").getRemindedAt()).isEqualTo(clock.instant());
        assertThat(reminders.claimDue()).isEmpty(); // 두 번 보내지 않음
    }

    @Test
    @DisplayName("초대 메일: 등록이 커밋된 뒤 비동기로 보내고 성공·실패를 기록한다")
    void inviteMailAsync() throws InterruptedException {
        SessionSummaryResponse s = createSession(106L, true);
        doThrowForFailAddress();

        sessions.addParticipants(s.id(), List.of(new ParticipantInputDto("성공", "ok@test.dev"),
                new ParticipantInputDto("실패", "fail@test.dev")));

        verify(mail, timeout(3000).times(2)).send(any(MimeMessage.class));
        awaitInviteStatus(s.id(), "ok@test.dev", ExamParticipant.InviteStatus.SENT);
        awaitInviteStatus(s.id(), "fail@test.dev", ExamParticipant.InviteStatus.FAILED);
    }

    // ── 입장·시작 ──

    @Test
    @DisplayName("서버 시각 기준: 시작 전에는 대기만, 시작 시각이 되면 시작, 감독 회차는 동의가 먼저")
    void startOnlyByServerClock() {
        SessionSummaryResponse s = createSession(107L, true);
        String token = invite(s.id(), "start@test.dev");

        EntryInfoResponse waiting = entry.enter(token);
        assertThat(waiting.phase()).isEqualTo(ExamSession.Phase.UPCOMING);
        assertThatThrownBy(() -> entry.start(token)).hasMessageContaining("아직 시작 시각이 아닙니다");

        clock.set(s.startsAt());
        assertThatThrownBy(() -> entry.start(token)).hasMessageContaining("감독 동의");

        entry.consent(token, consent());
        EntryInfoResponse started = entry.start(token);
        EntryInfoResponse again = entry.start(token);

        assertThat(started.attempts()).containsOnlyKeys(TASK);
        assertThat(started.tasks()).singleElement().satisfies(t -> assertThat(t.submitted()).isFalse());
        assertThat(again.attempts()).isEqualTo(started.attempts());
        verify(attempts, times(1)).prepare(any(), eq(com.pair.domain.task.TestTasks.SELF_DEV)); // 두 번 눌러도 응시는 하나 (내용은 원본 과제)
    }

    @Test
    @DisplayName("시작 시각이 지나도 종료 전이면 처음 입장해 점검·동의 뒤 시작할 수 있다 (입장 마감 없음)")
    void lateEntryAfterStartIsAllowed() {
        SessionSummaryResponse s = createSession(143L, true);
        String token = invite(s.id(), "latecomer@test.dev");

        clock.set(s.startsAt().plus(Duration.ofMinutes(25))); // 시작 25분 뒤, 종료 전

        EntryInfoResponse entered = entry.enter(token);
        assertThat(entered.phase()).isEqualTo(ExamSession.Phase.LIVE);
        entry.consent(token, consent());
        EntryInfoResponse started = entry.start(token);
        assertThat(started.attempts()).containsOnlyKeys(TASK);

        clock.set(s.endsAt()); // 종료 시각이 되면 그때는 막힌다
        assertThatThrownBy(() -> entry.enter(token)).hasMessageContaining("끝난 시험");
    }

    @Test
    @DisplayName("연결 유예: 90초 넘게 끊겼다 돌아오면 끊김 기록, 5분 안이면 재입장도 된다")
    void reconnectWithinGrace() {
        String token = startedParticipant(118L, "grace@test.dev");
        Long id = participant(sessionIdOf(token), "grace@test.dev").getId();

        clock.advance(java.time.Duration.ofSeconds(10));
        assertThat(entry.heartbeat(token).expired()).isFalse();
        assertThat(lostEvents(id)).isEmpty(); // 평소 신호는 기록하지 않는다

        clock.advance(java.time.Duration.ofMinutes(3)); // 창을 닫았다가 3분 뒤 같은 링크로
        entry.enter(token);
        assertThat(entry.start(token).attempts()).containsOnlyKeys(TASK);

        assertThat(lostEvents(id)).singleElement().satisfies(e -> {
            assertThat(e.getType()).isEqualTo(ProctorEvent.Type.CONNECTION_LOST);
            assertThat(e.getDurationMs()).isEqualTo(180_000);
        });
    }

    @Test
    @DisplayName("연결 유예: 5분을 넘겨 돌아오면 링크가 만료되고 만료 기록이 남는다")
    void linkExpiresAfterGrace() {
        String token = startedParticipant(119L, "late@test.dev");
        Long id = participant(sessionIdOf(token), "late@test.dev").getId();

        clock.advance(java.time.Duration.ofMinutes(6));
        assertThat(entry.info(token).linkExpired()).isTrue();
        assertThatThrownBy(() -> entry.enter(token)).isInstanceOf(LinkExpiredException.class).hasMessageContaining("만료");

        assertThat(lostEvents(id)).singleElement().satisfies(e -> assertThat(e.getType()).isEqualTo(ProctorEvent.Type.LINK_EXPIRED));
        // 만료된 뒤에는 신호도 받지 않고, 몇 번을 불러도 기록은 한 번만 남는다
        assertThat(entry.heartbeat(token).expired()).isTrue();
        assertThatThrownBy(() -> entry.start(token)).isInstanceOf(LinkExpiredException.class);
        assertThat(lostEvents(id)).hasSize(1);
    }

    @Test
    @DisplayName("연결 유예: 돌아오지 않아도 주기 점검이 만료 기록을 한 번만 남긴다")
    void sweepExpiresAbsentParticipants() {
        String token = startedParticipant(120L, "gone@test.dev");
        Long id = participant(sessionIdOf(token), "gone@test.dev").getId();

        clock.advance(java.time.Duration.ofMinutes(4));
        grace.expireAbsent();
        assertThat(lostEvents(id)).isEmpty(); // 아직 유예 안

        clock.advance(java.time.Duration.ofMinutes(2));
        grace.expireAbsent();
        grace.expireAbsent(); // 다시 점검해도 기록은 한 번만
        assertThat(lostEvents(id)).singleElement().satisfies(e -> assertThat(e.getType()).isEqualTo(ProctorEvent.Type.LINK_EXPIRED));
    }

    @Test
    @DisplayName("연결 유예: 주기 점검이 읽은 뒤 신호가 들어오면 만료시키지도, 신호를 덮어쓰지도 않는다")
    void sweepKeepsHeartbeatThatArrivedAfterRead() {
        String token = startedParticipant(124L, "beat@test.dev");
        Long id = participant(sessionIdOf(token), "beat@test.dev").getId();
        clock.advance(java.time.Duration.ofMinutes(4));
        // 점검이 이 대상자를 "마지막 신호가 오래됨"으로 읽어 둔 뒤, 하트비트가 새 신호를 남겼다
        entry.heartbeat(token);
        java.time.Instant cutoff = clock.instant().minus(java.time.Duration.ofMinutes(1)); // 점검이 읽을 때 정한 기준

        assertThat(participants.expireIfAbsent(id, cutoff, clock.instant())).isZero();
        ExamParticipant fresh = participants.findById(id).orElseThrow();
        assertThat(fresh.getLinkExpiredAt()).isNull();
        assertThat(fresh.getLastSeenAt()).isEqualTo(clock.instant());
    }

    @Test
    @DisplayName("연결 신호와 연결 끊김 기록은 응시자 화면이 보내는 이벤트로는 받지 않는다")
    void serverOnlyEventTypes() {
        String token = startedParticipant(121L, "forge@test.dev");
        assertThatThrownBy(() -> proctor.record(token, new ProctorEventRequest(ProctorEvent.Type.LINK_EXPIRED, ProctorEvent.Source.BROWSER,
                clock.instant(), 0, null, null, null))).isInstanceOf(BadRequestException.class);
    }

    @Test
    @DisplayName("링크 복구: 만료된 응시자를 되살리면 같은 링크로 이어서 들어가고, 복구 기록이 따로 남는다")
    void restoreExpiredLink() {
        String token = startedParticipant(122L, "restore@test.dev");
        Long sessionId = sessionIdOf(token);
        Long id = participant(sessionId, "restore@test.dev").getId();

        clock.advance(java.time.Duration.ofMinutes(6));
        assertThatThrownBy(() -> entry.enter(token)).isInstanceOf(LinkExpiredException.class);
        assertThat(sessions.detail(sessionId).participants()).singleElement().satisfies(v -> assertThat(v.linkExpired()).isTrue());

        clock.advance(java.time.Duration.ofMinutes(1)); // 만료된 채로 1분 뒤 담당자가 되살린다
        var restored = grace.restore(sessionId, id, 7L);

        assertThat(restored.linkExpired()).isFalse();
        assertThat(entry.info(token).linkExpired()).isFalse();
        entry.enter(token);
        assertThat(entry.heartbeat(token).expired()).isFalse();
        assertThat(entry.start(token).attempts()).containsOnlyKeys(TASK);

        // 만료 기록은 그대로 두고 복구 기록을 따로 남긴다 (누가 되살렸는지 포함)
        var events = eventRepo.findByParticipantIdOrderByStartedAtAsc(id);
        assertThat(events).extracting(ProctorEvent::getType).containsExactly(ProctorEvent.Type.LINK_EXPIRED, ProctorEvent.Type.LINK_RESTORED);
        assertThat(events.get(1).getDetail()).contains("\"restoredBy\":7");
        assertThat(events.get(1).getDurationMs()).isEqualTo(60_000); // 만료되어 있던 시간
    }

    @Test
    @DisplayName("링크 복구: 되살린 뒤 다시 5분을 넘겨 끊기면 또 만료되고, 다시 되살릴 수 있다")
    void restoredLinkCanExpireAgain() {
        String token = startedParticipant(122L, "again@test.dev");
        Long sessionId = sessionIdOf(token);
        Long id = participant(sessionId, "again@test.dev").getId();

        clock.advance(java.time.Duration.ofMinutes(6));
        grace.expireAbsent();
        grace.restore(sessionId, id, 7L);
        clock.advance(java.time.Duration.ofMinutes(4)); // 마지막 연결(복구 시각) 기준 유예 안
        grace.expireAbsent();
        assertThat(entry.info(token).linkExpired()).isFalse();

        clock.advance(java.time.Duration.ofMinutes(2));
        grace.expireAbsent();
        assertThat(entry.info(token).linkExpired()).isTrue();
        assertThat(grace.restore(sessionId, id, 8L).linkExpired()).isFalse();
    }

    @Test
    @DisplayName("링크 복구: 만료되지 않았거나, 끝난 시험이거나, 이미 제출했거나, 다른 회차 대상자면 거절한다")
    void restoreRejected() {
        String token = startedParticipant(123L, "norestore@test.dev");
        Long sessionId = sessionIdOf(token);
        Long id = participant(sessionId, "norestore@test.dev").getId();

        assertThatThrownBy(() -> grace.restore(sessionId, id, 7L)).isInstanceOf(ExamParticipantStateException.class).hasMessageContaining("만료되지 않은");
        assertThatThrownBy(() -> grace.restore(sessionId + 999, id, 7L)).isInstanceOf(NotFoundException.class);

        clock.advance(java.time.Duration.ofMinutes(6));
        grace.expireAbsent();
        entry.submit(token); // 만료된 뒤에도 제출은 막지 않는다. 제출한 사람은 되살릴 필요가 없다
        assertThatThrownBy(() -> grace.restore(sessionId, id, 7L)).hasMessageContaining("이미 제출");

        clock.set(sessions.detail(sessionId).session().endsAt());
        assertThatThrownBy(() -> grace.restore(sessionId, id, 7L)).hasMessageContaining("진행 중인 시험");
        assertThat(eventRepo.findByParticipantIdOrderByStartedAtAsc(id)).extracting(ProctorEvent::getType)
                .doesNotContain(ProctorEvent.Type.LINK_RESTORED);
    }

    @Test
    @DisplayName("복구 기록은 서버만 남긴다: 응시자 화면이 보내는 이벤트로는 받지 않는다")
    void restoredEventIsServerOnly() {
        String token = startedParticipant(124L, "forge2@test.dev");
        assertThatThrownBy(() -> proctor.record(token, new ProctorEventRequest(ProctorEvent.Type.LINK_RESTORED, ProctorEvent.Source.BROWSER,
                clock.instant(), 0, null, null, null))).isInstanceOf(BadRequestException.class);
    }

    @Test
    @DisplayName("서버 재시작: 서버가 6분 꺼졌다 켜져도 그동안은 유예에 넣지 않아 링크가 만료되지 않는다")
    void serverDowntimeIsNotCountedAgainstGrace() {
        String token = startedParticipant(125L, "down@test.dev");
        Long id = participant(sessionIdOf(token), "down@test.dev").getId();

        clock.advance(java.time.Duration.ofMinutes(6)); // 서버가 꺼져 있는 동안 신호를 못 받았다
        grace.markServerStarted();

        grace.expireAbsent(); // 컨텍스트를 공유해 다른 테스트의 응시자도 점검 대상이므로, 이 응시자만 본다
        assertThat(entry.info(token).linkExpired()).isFalse();
        assertThat(entry.heartbeat(token).expired()).isFalse();
        assertThat(entry.enter(token)).isNotNull();
        assertThat(lostEvents(id)).isEmpty();
    }

    @Test
    @DisplayName("서버 재시작: 켜진 뒤 5분이 넘게 신호가 없으면 만료된다 (주기 점검과 다시 들어올 때 모두)")
    void expiresWhenSilentAfterServerStarted() {
        String token = startedParticipant(126L, "afterboot@test.dev");
        Long id = participant(sessionIdOf(token), "afterboot@test.dev").getId();
        clock.advance(java.time.Duration.ofMinutes(6));
        grace.markServerStarted();

        clock.advance(java.time.Duration.ofMinutes(4));
        grace.expireAbsent();
        assertThat(lostEvents(id)).isEmpty(); // 켜진 뒤 4분: 유예 안

        clock.advance(java.time.Duration.ofMinutes(2));
        grace.expireAbsent();
        assertThat(lostEvents(id)).singleElement().satisfies(e -> assertThat(e.getType()).isEqualTo(ProctorEvent.Type.LINK_EXPIRED));

        // 다시 들어올 때의 판단도 같은 기준이다
        String other = startedParticipant(127L, "afterboot2@test.dev");
        clock.advance(java.time.Duration.ofMinutes(6));
        grace.markServerStarted();
        clock.advance(java.time.Duration.ofMinutes(6));
        assertThatThrownBy(() -> entry.enter(other)).isInstanceOf(LinkExpiredException.class);
    }

    @Test
    @DisplayName("서버 재시작: 켜지기 전 마지막 신호가 아니라 켜진 시각부터 유예를 센다 (켜진 뒤 받은 신호가 더 최근이면 그것을 쓴다)")
    void graceStartsFromLatestOfLastSeenAndServerStart() {
        String token = startedParticipant(128L, "latest@test.dev");
        clock.advance(java.time.Duration.ofMinutes(6));
        grace.markServerStarted();
        clock.advance(java.time.Duration.ofMinutes(3));
        entry.heartbeat(token); // 켜진 뒤 3분에 신호
        clock.advance(java.time.Duration.ofMinutes(4)); // 켜진 뒤 7분, 마지막 신호 뒤 4분

        grace.expireAbsent();
        assertThat(entry.info(token).linkExpired()).isFalse();
    }

    @Test
    @DisplayName("일괄 복구: 진행 중 회차에서 만료됐고 아직 제출하지 않은 응시자만 모두 되살리고, 사람마다 복구 기록을 남긴다")
    void restoreAllExpiredLinks() {
        SessionSummaryResponse s = createSession(129L, true);
        String a = invite(s.id(), "all-a@test.dev");
        String b = invite(s.id(), "all-b@test.dev");
        String alive = invite(s.id(), "all-alive@test.dev");
        String done = invite(s.id(), "all-done@test.dev");
        String idle = invite(s.id(), "all-idle@test.dev"); // 시작하지 않은 사람
        clock.set(s.startsAt());
        for (String t : List.of(a, b, alive, done)) {
            entry.consent(t, consent());
            entry.start(t);
        }
        clock.advance(java.time.Duration.ofMinutes(3));
        entry.heartbeat(alive);
        clock.advance(java.time.Duration.ofMinutes(3));
        grace.expireAbsent(); // a, b, done 만료. alive 는 3분 전 신호라 유예 안
        entry.submit(done); // 만료된 뒤에도 제출은 막지 않는다
        clock.advance(java.time.Duration.ofMinutes(1));

        var result = grace.restoreAllExpired(s.id(), 7L);

        assertThat(result.restored()).isEqualTo(2);
        assertThat(entry.info(a).linkExpired()).isFalse();
        assertThat(entry.info(b).linkExpired()).isFalse();
        // 제출을 마친 사람은 만료 표시 그대로 두고, 나머지는 만료 표시가 모두 사라진다
        assertThat(sessions.detail(s.id()).participants()).filteredOn(v -> v.linkExpired()).extracting(v -> v.email()).containsExactly("all-done@test.dev");
        for (String email : List.of("all-a@test.dev", "all-b@test.dev")) {
            var events = eventRepo.findByParticipantIdOrderByStartedAtAsc(participant(s.id(), email).getId());
            assertThat(events).extracting(ProctorEvent::getType).containsExactly(ProctorEvent.Type.LINK_EXPIRED, ProctorEvent.Type.LINK_RESTORED);
            assertThat(events.get(1).getDetail()).contains("\"restoredBy\":7");
        }
        for (String email : List.of("all-alive@test.dev", "all-done@test.dev", "all-idle@test.dev")) {
            assertThat(eventRepo.findByParticipantIdOrderByStartedAtAsc(participant(s.id(), email).getId()))
                    .extracting(ProctorEvent::getType).doesNotContain(ProctorEvent.Type.LINK_RESTORED);
        }
        assertThat(idle).isNotBlank();
        assertThat(grace.restoreAllExpired(s.id(), 7L).restored()).isZero(); // 다시 눌러도 더 되살릴 사람이 없다
    }

    @Test
    @DisplayName("일괄 복구: 진행 중이 아닌 회차는 거절한다")
    void restoreAllRejectedOutsideLive() {
        SessionSummaryResponse s = createSession(130L, true);
        invite(s.id(), "all-before@test.dev");
        assertThatThrownBy(() -> grace.restoreAllExpired(s.id(), 7L)).isInstanceOf(ExamSessionStateException.class).hasMessageContaining("진행 중인 시험");
        clock.set(s.endsAt());
        assertThatThrownBy(() -> grace.restoreAllExpired(s.id(), 7L)).isInstanceOf(ExamSessionStateException.class).hasMessageContaining("진행 중인 시험");
    }

    private String startedParticipant(Long company, String email) {
        SessionSummaryResponse s = createSession(company, true);
        String token = invite(s.id(), email);
        clock.set(s.startsAt());
        entry.consent(token, consent());
        entry.start(token);
        return token;
    }

    private Long sessionIdOf(String token) {
        return participants.findByInviteTokenHash(com.pair.global.security.InviteTokenService.hash(token)).orElseThrow().getSession().getId();
    }

    private java.util.List<ProctorEvent> lostEvents(Long participantId) {
        return eventRepo.findByParticipantIdOrderByStartedAtAsc(participantId).stream()
                .filter(e -> e.getType() == ProctorEvent.Type.CONNECTION_LOST || e.getType() == ProctorEvent.Type.LINK_EXPIRED).toList();
    }

    @Test
    @DisplayName("과제별 제출: 한 과제만 제출하면 그 과제만 넘기고, 모든 과제를 내면 대상자도 제출 완료")
    void submitPerTask() {
        SessionSummaryResponse s = sessions.create(new ExamSessionRequest(119L, "두 과제", clock.instant().plus(Duration.ofMinutes(10)),
                clock.instant().plus(Duration.ofMinutes(70)), false, List.of(TASK, TASK2)), 1L);
        String token = invite(s.id(), "multi@test.dev");
        clock.set(s.startsAt());
        EntryInfoResponse started = entry.start(token);
        String a1 = started.attempts().get(TASK);
        String a2 = started.attempts().get(TASK2);

        EntryInfoResponse afterFirst = entry.submitTask(token, TASK);

        verify(attempts).submitOne(a1);
        verify(attempts, times(0)).submitOne(a2);
        assertThat(afterFirst.submittedAt()).isNull();
        assertThat(afterFirst.tasks()).extracting(t -> t.taskId() + ":" + t.submitted()).containsExactly(TASK + ":true", TASK2 + ":false");

        EntryInfoResponse afterAll = entry.submitTask(token, TASK2);

        assertThat(afterAll.submittedAt()).isEqualTo(s.startsAt());
        assertThatThrownBy(() -> entry.submitTask(token, "not-in-session")).isInstanceOf(NotFoundException.class);
    }

    @Test
    @DisplayName("형식이 틀리거나 없는 토큰은 404")
    void badToken() {
        assertThatThrownBy(() -> entry.info("short")).isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> entry.info("A".repeat(43))).isInstanceOf(NotFoundException.class);
    }

    // ── 종료·자동 제출 ──

    @Test
    @DisplayName("종료 시각이 지나면 시작한 응시자만 자동 제출하고, 직접 제출한 응시자의 제출 시각은 그대로 둔다")
    void autoSubmitAtEnd() {
        SessionSummaryResponse s = createSession(108L, false);
        String solving = invite(s.id(), "solving@test.dev");
        String manual = invite(s.id(), "manual@test.dev");
        String absent = invite(s.id(), "absent@test.dev");
        clock.set(s.startsAt());
        entry.start(solving);
        entry.start(manual);
        entry.submit(manual);

        clock.set(s.endsAt().plus(AttemptDeadlineService.GRACE).plusMillis(800));
        assertThat(autoSubmit.dueSessionIds()).contains(s.id());
        int n = autoSubmit.close(s.id());

        assertThat(n).isEqualTo(1);
        // 직접 제출한 응시자도 후속 질문 단계에서 시간이 끝났을 수 있어, 시작한 응시자 전원의 응시를 마무리한다 (불참자는 제외)
        // 참가자마다 따로 마무리한다: 2명 x 1건
        verify(attempts, times(2)).finishAll(org.mockito.ArgumentMatchers.argThat(ids -> ids.size() == 1));
        assertThat(entry.info(solving).submittedAt()).isEqualTo(s.endsAt().plus(AttemptDeadlineService.GRACE).plusMillis(800));
        assertThat(entry.info(manual).submittedAt()).isEqualTo(s.startsAt());
        assertThat(entry.info(absent).submittedAt()).isNull();
        assertThat(autoSubmit.dueSessionIds()).doesNotContain(s.id());
        assertThat(autoSubmit.close(s.id())).isZero(); // 두 번 돌아도 안전

        SessionResultService.Result r = results.result(s.id());
        assertThat(r.metrics().autoSubmitLagMs()).isEqualTo(AttemptDeadlineService.GRACE.toMillis() + 800L);
    }

    @Test
    @DisplayName("종료 시각 뒤 유예 동안은 자동 제출하지 않고, 유예가 지나면 한다")
    void autoSubmitWaitsForGrace() {
        SessionSummaryResponse s = createSession(116L, false);
        String solving = invite(s.id(), "grace@test.dev");
        clock.set(s.startsAt());
        entry.start(solving);

        clock.set(s.endsAt().plus(AttemptDeadlineService.GRACE).minusMillis(1));
        assertThat(autoSubmit.dueSessionIds()).doesNotContain(s.id());
        assertThat(autoSubmit.close(s.id())).isZero();

        clock.set(s.endsAt().plus(AttemptDeadlineService.GRACE));
        assertThat(autoSubmit.dueSessionIds()).contains(s.id());
        assertThat(autoSubmit.close(s.id())).isEqualTo(1);
    }

    @Test
    @DisplayName("자동 제출 마무리에 실패한 응시가 있으면 회차를 닫지 않고 간격을 두고 다시 시도하다가, 한계를 넘기면 포기하고 닫는다")
    void autoSubmitRetriesThenGivesUp() {
        SessionSummaryResponse s = createSession(122L, false);
        String token = invite(s.id(), "retry@test.dev");
        clock.set(s.startsAt());
        entry.start(token);
        when(attempts.finishAll(anyCollection())).thenReturn(1); // 마무리하지 못한 응시 1건

        clock.set(s.endsAt().plus(AttemptDeadlineService.GRACE).plusMillis(100));
        for (int round = 1; round < AutoSubmitService.MAX_FAILED_ROUNDS; round++) {
            autoSubmit.close(s.id());
            // 닫지 않았고, 대기 시간 동안은 스케줄러가 다시 집지 않는다
            assertThat(autoSubmit.dueSessionIds()).as("실패 %d회 직후: 기다리는 중", round).doesNotContain(s.id());
            clock.set(clock.instant().plus(AutoSubmitService.MAX_BACKOFF).plusSeconds(1));
            assertThat(autoSubmit.dueSessionIds()).as("실패 %d회 뒤 대기 시간이 지나면 다시 대상", round).contains(s.id());
        }
        autoSubmit.close(s.id()); // 마지막 시도도 실패: 포기하고 닫는다
        clock.set(clock.instant().plus(AutoSubmitService.MAX_BACKOFF).plusSeconds(1));
        assertThat(autoSubmit.dueSessionIds()).doesNotContain(s.id());
        verify(attempts, times(AutoSubmitService.MAX_FAILED_ROUNDS)).finishAll(anyCollection());
    }

    @Test
    @DisplayName("한 참가자의 처리가 예외로 실패해도 나머지는 자동 제출되고, 회차는 닫히지 않고 다시 시도한다")
    void autoSubmitContinuesAfterOneParticipantFails() {
        SessionSummaryResponse s = createSession(125L, false);
        String first = invite(s.id(), "fail1@test.dev");
        String second = invite(s.id(), "fail2@test.dev");
        clock.set(s.startsAt());
        entry.start(first);
        entry.start(second);
        when(attempts.finishAll(anyCollection())).thenThrow(new IllegalStateException("boom")).thenReturn(0);

        Instant at = s.endsAt().plus(AttemptDeadlineService.GRACE).plusMillis(100);
        clock.set(at);
        int n = autoSubmit.close(s.id());

        assertThat(n).isEqualTo(1); // 첫 참가자는 실패(롤백), 둘째는 제출
        assertThat(entry.info(second).submittedAt()).isEqualTo(at);
        assertThat(autoSubmit.dueSessionIds()).doesNotContain(s.id()); // 대기 중
        clock.set(clock.instant().plus(AutoSubmitService.MAX_BACKOFF).plusSeconds(1));
        assertThat(autoSubmit.dueSessionIds()).contains(s.id()); // 닫히지 않았다

        autoSubmit.close(s.id()); // 다시 시도: 이번엔 모두 성공해 닫는다

        clock.set(clock.instant().plus(AutoSubmitService.MAX_BACKOFF).plusSeconds(1));
        assertThat(autoSubmit.dueSessionIds()).doesNotContain(s.id());
    }

    @Test
    @DisplayName("직접 제출한 참가자는 자동 제출이 다시 제출하지 않는다")
    void autoSubmitDoesNotResubmitManual() {
        SessionSummaryResponse s = createSession(126L, false);
        String manual = invite(s.id(), "dup@test.dev");
        clock.set(s.startsAt());
        entry.start(manual);
        entry.submit(manual);
        org.mockito.Mockito.clearInvocations(attempts);

        clock.set(s.endsAt().plus(AttemptDeadlineService.GRACE).plusMillis(100));
        int n = autoSubmit.close(s.id());

        assertThat(n).isZero();
        verify(attempts, times(0)).submitAll(anyCollection());
        assertThat(entry.info(manual).submittedAt()).isEqualTo(s.startsAt());
    }

    @Test
    @DisplayName("전원이 일찍 제출해 닫힌 회차도 종료 이벤트를 보낸다(과제 자동 은퇴가 받는다)")
    void closeWhenAllSubmittedAnnounces() {
        SessionSummaryResponse s = createSession(127L, false);
        String token = invite(s.id(), "early-all@test.dev");
        clock.set(s.startsAt());
        entry.start(token);
        entry.submit(token);

        autoSubmit.closeWhenAllSubmitted();

        assertThat(appEvents.stream(com.pair.domain.exam.dto.ExamSessionClosedDto.class))
                .anySatisfy(e -> assertThat(e.sessionId()).isEqualTo(s.id()));
        settleAttempts(s.id());
    }

    @Test
    @DisplayName("전원 제출로 일찍 닫힌 회차도 종료 시각이 지나면 후속 질문 단계에 남은 응시를 마무리해 채점으로 넘긴다")
    void earlyClosedSessionStillFinishesFollowUpsAfterEnd() {
        SessionSummaryResponse s = createSession(128L, false);
        String token = invite(s.id(), "early-followup@test.dev");
        clock.set(s.startsAt());
        entry.start(token);
        entry.submit(token); // 후속 질문 단계(FOLLOWUP)에 머문다
        autoSubmit.closeWhenAllSubmitted();
        assertThat(autoSubmit.dueSessionIds()).doesNotContain(s.id()); // 종료 시각 전에는 할 일이 없다
        long announced = appEvents.stream(com.pair.domain.exam.dto.ExamSessionClosedDto.class)
                .filter(e -> e.sessionId() == s.id()).count();
        org.mockito.Mockito.clearInvocations(attempts);

        clock.set(s.endsAt().plus(AttemptDeadlineService.GRACE).plusMillis(100));

        assertThat(autoSubmit.dueSessionIds()).contains(s.id());
        autoSubmit.close(s.id());
        verify(attempts).finishAll(org.mockito.ArgumentMatchers.argThat(ids -> ids.size() == 1));
        // 이미 닫힌 회차라 종료 이벤트를 다시 보내지 않는다
        assertThat(appEvents.stream(com.pair.domain.exam.dto.ExamSessionClosedDto.class)
                .filter(e -> e.sessionId() == s.id()).count()).isEqualTo(announced);
        settleAttempts(s.id());
    }

    @Autowired org.springframework.jdbc.core.JdbcTemplate jdbcForSettle;

    /** 공유 DB 에 후속 질문 단계 응시를 남기지 않는다(다른 테스트의 자동 제출 대상에 끼지 않게) */
    private void settleAttempts(Long sessionId) {
        jdbcForSettle.update("update attempts set status = 'SCORING' where participant_id in (select participant_id from exam_participants where session_id = ?)", sessionId);
    }

    @Test
    @DisplayName("재시도에서 마무리에 성공하면 그때 회차를 닫는다")
    void autoSubmitRetrySucceeds() {
        SessionSummaryResponse s = createSession(123L, false);
        String token = invite(s.id(), "retry2@test.dev");
        clock.set(s.startsAt());
        entry.start(token);
        when(attempts.finishAll(anyCollection())).thenReturn(1, 0); // 첫 시도 실패, 두 번째 성공

        clock.set(s.endsAt().plus(AttemptDeadlineService.GRACE).plusMillis(100));
        autoSubmit.close(s.id());
        assertThat(autoSubmit.dueSessionIds()).doesNotContain(s.id());
        clock.set(clock.instant().plus(AutoSubmitService.MAX_BACKOFF).plusSeconds(1));
        assertThat(autoSubmit.dueSessionIds()).contains(s.id());

        autoSubmit.close(s.id());

        clock.set(clock.instant().plus(AutoSubmitService.MAX_BACKOFF).plusSeconds(1));
        assertThat(autoSubmit.dueSessionIds()).doesNotContain(s.id());
        verify(attempts, times(2)).finishAll(anyCollection());
    }

    @Test
    @DisplayName("복구: 포기하고 닫힌 회차의 멈춘 응시를 다시 채점으로 넘긴다")
    void rescueStuckAttempts() {
        SessionSummaryResponse s = createSession(124L, false);
        String token = invite(s.id(), "rescue@test.dev");
        clock.set(s.startsAt());
        entry.start(token);
        when(attempts.finishAll(anyCollection())).thenReturn(1);
        clock.set(s.endsAt().plus(AttemptDeadlineService.GRACE).plusMillis(100));
        for (int i = 0; i < AutoSubmitService.MAX_FAILED_ROUNDS; i++) {
            autoSubmit.close(s.id());
            clock.set(clock.instant().plus(AutoSubmitService.MAX_BACKOFF).plusSeconds(1));
        }
        when(attempts.finishAll(anyCollection())).thenReturn(0); // 이제는 성공한다

        AutoSubmitService.RescueResult r = autoSubmit.rescue(s.id());

        assertThat(r.pending()).isEqualTo(1);
        assertThat(r.failed()).isZero();
        verify(attempts, times(AutoSubmitService.MAX_FAILED_ROUNDS + 1)).finishAll(anyCollection());
    }

    @Autowired com.pair.domain.exam.service.ExamConsoleActionService consoleActions;
    @Autowired com.pair.domain.exam.service.ExamAuditService audits;

    @Test
    @DisplayName("콘솔 복구: 한 명이 실패해도 500 없이 결과를 돌려주고 감사 기록은 남는다")
    void consoleRescueSurvivesOneFailure() {
        SessionSummaryResponse s = createSession(126L, false);
        String token = invite(s.id(), "console-rescue@test.dev");
        clock.set(s.startsAt());
        entry.start(token);
        clock.set(s.endsAt().plus(AttemptDeadlineService.GRACE).plusMillis(100));
        when(attempts.finishAll(anyCollection())).thenThrow(new IllegalStateException("한 명이 깨짐"));
        com.pair.global.security.CurrentUser manager = new com.pair.global.security.CurrentUser(7L, com.pair.global.security.CurrentUser.Role.ADMIN, null);

        AutoSubmitService.RescueResult r = consoleActions.rescue(manager, s.id());

        assertThat(r.failed()).isEqualTo(1);
        assertThat(audits.ofSession(s.id(), 0, 10).getContent())
                .anyMatch(l -> "RESCUE_REQUESTED".equals(String.valueOf(l.action())));
    }

    @Test
    @DisplayName("복구: 아직 끝나지 않은 회차나 취소한 회차에는 쓸 수 없다")
    void rescueOnlyEndedSessions() {
        SessionSummaryResponse s = createSession(125L, false);
        invite(s.id(), "early@test.dev");

        assertThatThrownBy(() -> autoSubmit.rescue(s.id())).hasMessageContaining("종료");
        assertThatThrownBy(() -> autoSubmit.rescue(999_999L)).isInstanceOf(NotFoundException.class);
    }

    @Test
    @DisplayName("종료 뒤에는 시작도 직접 제출도 막힌다")
    void blockedAfterEnd() {
        SessionSummaryResponse s = createSession(109L, false);
        String token = invite(s.id(), "late@test.dev");
        clock.set(s.endsAt());

        assertThatThrownBy(() -> entry.start(token)).hasMessageContaining("끝난 시험");
        assertThatThrownBy(() -> entry.enter(token)).hasMessageContaining("끝난 시험");
    }

    // ── 감독 이벤트·사진 ──

    @Test
    @DisplayName("카메라 이벤트와 사진 1장을 저장하고, 회차 종료 7일이 지나면 사진만 지운다")
    void proctorEventAndPurge() {
        SessionSummaryResponse s = createSession(110L, true);
        String token = startWithConsent(s, "cam@test.dev");

        var view = seedCam(s, "cam@test.dev", ProctorEvent.Type.NO_FACE, s.startsAt().plusSeconds(30), null, true);
        proctor.record(token, new ProctorEventRequest(ProctorEvent.Type.TAB_HIDDEN, ProctorEvent.Source.BROWSER,
                s.startsAt().plusSeconds(40), 1200, null, null, null));

        assertThat(view.snapshot()).isEqualTo("ok");
        assertThat(proctor.snapshot(s.id(), view.id())).isEqualTo(JPEG);

        clock.set(s.endsAt().plus(Duration.ofDays(6)));
        assertThat(proctor.purgeExpiredSnapshots()).isZero(); // 아직 7일 전
        clock.set(s.endsAt().plus(Duration.ofDays(7)).plusSeconds(1));
        assertThat(proctor.purgeExpiredSnapshots()).isEqualTo(1);
        assertThatThrownBy(() -> proctor.snapshot(s.id(), view.id())).hasMessageContaining("삭제된 사진");

        Long pid = participant(s.id(), "cam@test.dev").getId();
        assertThat(proctor.eventsOf(s.id(), pid)).extracting(e -> e.type() + "/" + e.snapshot())
                .containsExactlyInAnyOrder("NO_FACE/deleted", "TAB_HIDDEN/null");
    }

    // ── 보관 연장 (삭제 2일 전부터, 7일씩 최대 2번, 이력) ──

    @Autowired com.pair.domain.exam.service.SnapshotRetentionService retention;

    private Long sessionWithPhoto() {
        SessionSummaryResponse s = createSession(140L, true);
        startWithConsent(s, "ext@test.dev");
        seedCam(s, "ext@test.dev", ProctorEvent.Type.NO_FACE, s.startsAt().plusSeconds(30), null, true);
        return s.id();
    }

    @Test
    @DisplayName("보관 연장: 삭제 예정 2일 전부터 7일씩 최대 2번, 이력을 남기고 삭제 배치가 연장을 따른다")
    void retentionExtension() {
        Long sid = sessionWithPhoto();
        Instant end = sessions.detail(sid).session().endsAt();

        clock.set(end.plus(Duration.ofDays(4)));
        var early = retention.view(sid);
        assertThat(early.expiresAt()).isEqualTo(end.plus(Duration.ofDays(7)));
        assertThat(early.canExtend()).isFalse();
        assertThatThrownBy(() -> retention.extend(sid, 9L)).hasMessageContaining("2일");

        clock.set(end.plus(Duration.ofDays(5)));
        var first = retention.extend(sid, 9L);
        assertThat(first.expiresAt()).isEqualTo(end.plus(Duration.ofDays(14)));
        assertThat(first.extensionsUsed()).isEqualTo(1);
        assertThat(first.canExtend()).isFalse(); // 새 삭제 예정(14일)의 2일 전이 아직 아니다

        clock.set(end.plus(Duration.ofDays(8)));
        proctor.purgeExpiredSnapshots();
        assertThat(photoState(sid)).isEqualTo("ok"); // 연장돼서 안 지운다

        clock.set(end.plus(Duration.ofDays(12)));
        var second = retention.extend(sid, 10L);
        assertThat(second.expiresAt()).isEqualTo(end.plus(Duration.ofDays(21)));
        assertThat(second.history()).extracting(RetentionResponse.Entry::extendedBy).containsExactly(9L, 10L);

        clock.set(end.plus(Duration.ofDays(19)));
        assertThat(retention.view(sid).canExtend()).isFalse();
        assertThatThrownBy(() -> retention.extend(sid, 9L)).hasMessageContaining("최대");

        clock.set(end.plus(Duration.ofDays(21)).plusSeconds(1));
        proctor.purgeExpiredSnapshots();
        assertThat(photoState(sid)).isEqualTo("deleted");
    }

    private String photoState(Long sessionId) {
        return proctor.eventsOfSession(sessionId).getFirst().snapshot();
    }

    @Test
    @DisplayName("이미 삭제 예정 시각이 지났으면 연장할 수 없다")
    void retentionCannotExtendAfterExpiry() {
        Long sid = sessionWithPhoto();
        Instant end = sessions.detail(sid).session().endsAt();
        clock.set(end.plus(Duration.ofDays(7)).plusSeconds(1));
        assertThatThrownBy(() -> retention.extend(sid, 9L)).hasMessageContaining("삭제");
    }

    @Test
    @DisplayName("종료된 회차만 보관을 연장할 수 있다 (진행 중·시작 전·취소는 거절)")
    void retentionOnlyForEndedSessions() {
        Long sid = sessionWithPhoto();
        Instant end = sessions.detail(sid).session().endsAt();
        clock.set(end.minusSeconds(60)); // 아직 진행 중
        assertThatThrownBy(() -> retention.extend(sid, 9L)).hasMessageContaining("종료된 회차만 보관을 연장할 수 있습니다.");

        SessionSummaryResponse notStarted = createSession(141L, true);
        clock.set(notStarted.startsAt().minusSeconds(60));
        assertThatThrownBy(() -> retention.extend(notStarted.id(), 9L)).hasMessageContaining("종료된 회차만 보관을 연장할 수 있습니다.");
        sessions.cancel(notStarted.id());
        clock.set(notStarted.endsAt().plus(Duration.ofDays(6)));
        assertThatThrownBy(() -> retention.extend(notStarted.id(), 9L)).hasMessageContaining("종료된 회차만 보관을 연장할 수 있습니다.");
    }

    // ── 증거 구간 (이벤트 앞 8초·뒤 4초, 최대 24장) ──

    @Autowired com.pair.domain.exam.service.EvidenceClipService clips;

    private static String jpegB64Sized(int bytes) {
        byte[] b = new byte[bytes];
        b[0] = (byte) 0xFF;
        b[1] = (byte) 0xD8;
        b[2] = (byte) 0xFF;
        return "data:image/jpeg;base64," + Base64.getEncoder().encodeToString(b);
    }

    @Test
    @DisplayName("화면 공유 이벤트: 종류와 시각만 저장하고 사진·증거 구간은 받지 않는다. 사진 없음을 누락으로 표시하지 않는다")
    void screenShareEventsHaveNoImages() {
        SessionSummaryResponse s = createSession(154L, true);
        String token = startWithConsent(s, "screen@test.dev");
        var at = s.startsAt().plusSeconds(20);

        for (var type : List.of(ProctorEvent.Type.SCREEN_STOPPED, ProctorEvent.Type.SCREEN_PARTIAL, ProctorEvent.Type.SCREEN_RESTARTED)) {
            var view = proctor.record(token, new ProctorEventRequest(type, ProctorEvent.Source.SCREEN, at, 0, null, null, null,
                    "scr-" + type.name().toLowerCase().replace('_', '-') + "-1"));
            assertThat(view.source()).isEqualTo(ProctorEvent.Source.SCREEN);
            assertThat(view.snapshot()).isNull();
            assertThat(view.snapshotMissing()).isNull(); // 카메라 이벤트와 달리 사진이 없어도 "업로드 실패"가 아니다
        }

        var request = new ProctorEventRequest(ProctorEvent.Type.SCREEN_STOPPED, ProctorEvent.Source.SCREEN, at, 0, null, null, jpegB64(),
                "scr-with-photo");
        assertThatThrownBy(() -> proctor.record(token, request)).hasMessageContaining("사진을 붙이지 않습니다");

        assertThatThrownBy(() -> clips.upload(token, "scr-screen-stopped-1", new com.pair.domain.exam.dto.ClipUploadRequest(
                List.of(frame(ProctorEvent.Source.PC_CAM, 0))))).hasMessageContaining("카메라 이벤트");
    }

    @Test
    @DisplayName("증거 구간: 웹캠 사진만 최대 12장, 같은 채널은 1초 이상 간격, 사진 한 장은 100KB 이하, 휴대폰 사진은 거절")
    void clipChannelRules() {
        SessionSummaryResponse s = createSession(153L, true);
        String token = startWithConsent(s, "clip4@test.dev");
        phoneEvent(s, "clip4@test.dev", "clip-evt-0004");

        List<com.pair.domain.exam.dto.ClipFrameRequest> thirteen = new java.util.ArrayList<>();
        for (int i = 0; i < 13; i++) thirteen.add(frame(ProctorEvent.Source.PC_CAM, -8000 + i * 1000));
        assertThatThrownBy(() -> clips.upload(token, "clip-evt-0004", new com.pair.domain.exam.dto.ClipUploadRequest(thirteen)))
                .hasMessageContaining("12");

        assertThatThrownBy(() -> clips.upload(token, "clip-evt-0004", new com.pair.domain.exam.dto.ClipUploadRequest(
                List.of(frame(ProctorEvent.Source.PC_CAM, 0), frame(ProctorEvent.Source.PC_CAM, 500))))).hasMessageContaining("1초");

        assertThatThrownBy(() -> clips.upload(token, "clip-evt-0004", new com.pair.domain.exam.dto.ClipUploadRequest(
                List.of(new com.pair.domain.exam.dto.ClipFrameRequest(ProctorEvent.Source.PC_CAM, 0, jpegB64Sized(100_001))))))
                .hasMessageContaining("100KB");

        // 이미 저장된 사진과 1초보다 가까운 새 사진도 거절한다
        clips.upload(token, "clip-evt-0004", new com.pair.domain.exam.dto.ClipUploadRequest(List.of(frame(ProctorEvent.Source.PC_CAM, 0))));
        assertThatThrownBy(() -> clips.upload(token, "clip-evt-0004", new com.pair.domain.exam.dto.ClipUploadRequest(
                List.of(frame(ProctorEvent.Source.PC_CAM, 500))))).hasMessageContaining("1초");

        // 웹캠 12장은 받는다 (이미 저장된 0ms 사진은 건너뛴다)
        List<com.pair.domain.exam.dto.ClipFrameRequest> full = new java.util.ArrayList<>();
        for (int i = 0; i < 12; i++) full.add(frame(ProctorEvent.Source.PC_CAM, -8000 + i * 1000));
        clips.upload(token, "clip-evt-0004", new com.pair.domain.exam.dto.ClipUploadRequest(full));
        assertThat(clips.countsOfSession(s.id()).values()).containsExactly(12L);

        // 휴대폰 사진은 받지 않는다 (웹캠 사진만)
        assertThatThrownBy(() -> clips.upload(token, "clip-evt-0004", new com.pair.domain.exam.dto.ClipUploadRequest(
                List.of(frame(ProctorEvent.Source.PHONE_CAM, -500))))).hasMessageContaining("PC_CAM");
    }

    @Test
    @DisplayName("증거 구간 업로드 본문은 2MB 를 넘으면 거절한다")
    void clipBodyLimit() {
        SessionSummaryResponse s = createSession(154L, true);
        String token = startWithConsent(s, "clip5@test.dev");
        phoneEvent(s, "clip5@test.dev", "clip-evt-0005");
        // 사진을 사진당 한도보다 크게 보내 합이 2MB 를 넘는 요청은 받지 않는다 (12장 x 200KB = 약 3.2MB base64)
        List<com.pair.domain.exam.dto.ClipFrameRequest> frames = new java.util.ArrayList<>();
        for (int i = 0; i < 12; i++) {
            frames.add(new com.pair.domain.exam.dto.ClipFrameRequest(ProctorEvent.Source.PC_CAM, -8000 + i * 1000, jpegB64Sized(200_000)));
        }
        assertThatThrownBy(() -> clips.upload(token, "clip-evt-0005", new com.pair.domain.exam.dto.ClipUploadRequest(frames)))
                .hasMessageContaining("2MB");
    }

    private com.pair.domain.exam.dto.ClipFrameRequest frame(ProctorEvent.Source src, int offsetMs) {
        return new com.pair.domain.exam.dto.ClipFrameRequest(src, offsetMs, jpegB64());
    }

    private com.pair.domain.exam.dto.ProctorEventResponse phoneEvent(SessionSummaryResponse s, String email, String clientId) {
        return seedCam(s, email, ProctorEvent.Type.PHONE, s.startsAt().plusSeconds(60), clientId, false);
    }

    @Test
    @DisplayName("증거 구간: 이벤트에 앞뒤 사진을 올리고 콘솔에서 시간순으로 보며, 다시 올려도 중복되지 않는다")
    void clipUploadAndView() {
        SessionSummaryResponse s = createSession(150L, true);
        String token = startWithConsent(s, "clip@test.dev");
        var ev = phoneEvent(s, "clip@test.dev", "clip-evt-0001");

        var req = new com.pair.domain.exam.dto.ClipUploadRequest(List.of(
                frame(ProctorEvent.Source.PC_CAM, 3000), frame(ProctorEvent.Source.PC_CAM, -8000), frame(ProctorEvent.Source.PC_CAM, -500)));
        clips.upload(token, "clip-evt-0001", req);
        clips.upload(token, "clip-evt-0001", req); // 재전송

        var clip = clips.clipOf(s.id(), ev.id());
        assertThat(clip.frames()).extracting(ClipFrameDto::offsetMs).containsExactly(-8000, -500, 3000);
        assertThat(clips.frameImage(s.id(), ev.id(), clip.frames().getFirst().id())).isEqualTo(JPEG);
        assertThat(clips.countsOfSession(s.id())).containsEntry(ev.id(), 3L);

        assertThatThrownBy(() -> clips.clipOf(s.id() + 999, ev.id())).isInstanceOf(NotFoundException.class);
    }

    @Test
    @DisplayName("증거 구간: 구간 밖 시각·24장 초과·브라우저 출처·모르는 이벤트는 거절한다")
    void clipRejectsBadInput() {
        SessionSummaryResponse s = createSession(151L, true);
        String token = startWithConsent(s, "clip2@test.dev");
        phoneEvent(s, "clip2@test.dev", "clip-evt-0002");

        assertThatThrownBy(() -> clips.upload(token, "clip-evt-0002", new com.pair.domain.exam.dto.ClipUploadRequest(
                List.of(frame(ProctorEvent.Source.PC_CAM, -9000))))).hasMessageContaining("구간");
        assertThatThrownBy(() -> clips.upload(token, "clip-evt-0002", new com.pair.domain.exam.dto.ClipUploadRequest(
                List.of(frame(ProctorEvent.Source.BROWSER, 0))))).hasMessageContaining("PC_CAM");
        List<com.pair.domain.exam.dto.ClipFrameRequest> many = new java.util.ArrayList<>();
        for (int i = 0; i < 25; i++) many.add(frame(ProctorEvent.Source.PC_CAM, -8000 + i * 100));
        assertThatThrownBy(() -> clips.upload(token, "clip-evt-0002", new com.pair.domain.exam.dto.ClipUploadRequest(many)))
                .hasMessageContaining("24");
        assertThatThrownBy(() -> clips.upload(token, "no-such-event", new com.pair.domain.exam.dto.ClipUploadRequest(
                List.of(frame(ProctorEvent.Source.PC_CAM, 0))))).isInstanceOf(NotFoundException.class);
    }

    @Test
    @DisplayName("증거 구간 사진도 보관 7일·연장을 따르고, 지나면 파일만 지운다")
    void clipFollowsRetention() {
        SessionSummaryResponse s = createSession(152L, true);
        String token = startWithConsent(s, "clip3@test.dev");
        var ev = phoneEvent(s, "clip3@test.dev", "clip-evt-0003");
        clips.upload(token, "clip-evt-0003", new com.pair.domain.exam.dto.ClipUploadRequest(List.of(frame(ProctorEvent.Source.PC_CAM, 0))));

        clock.set(s.endsAt().plus(Duration.ofDays(5)));
        retention.extend(s.id(), 9L);
        clock.set(s.endsAt().plus(Duration.ofDays(8)));
        proctor.purgeExpiredSnapshots();
        assertThat(clips.clipOf(s.id(), ev.id()).frames()).singleElement().extracting(ClipFrameDto::deleted).isEqualTo(false);

        clock.set(s.endsAt().plus(Duration.ofDays(14)).plusSeconds(1));
        proctor.purgeExpiredSnapshots();
        var frame = clips.clipOf(s.id(), ev.id()).frames().getFirst();
        assertThat(frame.deleted()).isTrue();
        assertThatThrownBy(() -> clips.frameImage(s.id(), ev.id(), frame.id())).hasMessageContaining("삭제된");
    }

    // ── 환경 점검 사진 (방 360도·책상 위) ──

    private static String jpegB64() {
        return "data:image/jpeg;base64," + Base64.getEncoder().encodeToString(JPEG);
    }

    @Test
    @DisplayName("이벤트 검증: 브라우저 이벤트에는 사진을 붙일 수 없고, 시험 시간 밖 이벤트는 거절")
    void proctorEventValidation() {
        SessionSummaryResponse s = createSession(111L, true);
        String token = startWithConsent(s, "val@test.dev");

        assertThatThrownBy(() -> proctor.record(token, new ProctorEventRequest(ProctorEvent.Type.TAB_HIDDEN,
                ProctorEvent.Source.BROWSER, s.startsAt(), 0, null, null, Base64.getEncoder().encodeToString(JPEG))))
                .hasMessageContaining("브라우저 이벤트");
        assertThatThrownBy(() -> proctor.record(token, browserEvent(s.startsAt().minus(Duration.ofHours(1)))))
                .hasMessageContaining("시험 시간 밖");
    }

    @Test
    @DisplayName("서버 추론을 끈 회차는 응시자 PC 가 보내는 카메라 이벤트를 받지 않고, 브라우저 이벤트만 기록한다")
    void cameraEventsRejectedWhenServerVisionOff() {
        SessionSummaryResponse s = createSession(143L, true);
        String token = startWithConsent(s, "browser-only@test.dev");
        Long pid = participant(s.id(), "browser-only@test.dev").getId();
        Instant at = s.startsAt().plusSeconds(30);

        for (var type : List.of(ProctorEvent.Type.NO_FACE, ProctorEvent.Type.PHONE, ProctorEvent.Type.HANDS_OUT)) {
            var source = type.source();
            assertThatThrownBy(() -> proctor.record(token, new ProctorEventRequest(type, source, at, 2100, null, null, null)))
                    .hasMessageContaining("브라우저 이벤트만");
        }
        assertThat(proctor.record(token, browserEvent(at)).id()).isNotNull();
        assertThat(proctor.eventsOf(s.id(), pid)).extracting(e -> e.type().name()).containsExactly("TAB_HIDDEN");
    }

    @Test
    @DisplayName("사진 없는 카메라 이벤트는 사유가 붙고, 사진이 있거나 브라우저 이벤트면 사유가 없다")
    void missingSnapshotReasonForUploadFailure() {
        SessionSummaryResponse s = createSession(141L, true);
        String token = startWithConsent(s, "missing@test.dev");
        Instant at = s.startsAt().plusSeconds(30);

        var noPhoto = seedCam(s, "missing@test.dev", ProctorEvent.Type.NO_FACE, at, null, false);
        var withPhoto = seedCam(s, "missing@test.dev", ProctorEvent.Type.NO_FACE, at, null, true);
        var browser = proctor.record(token, new ProctorEventRequest(ProctorEvent.Type.TAB_HIDDEN,
                ProctorEvent.Source.BROWSER, at, 0, null, null, null));

        assertThat(noPhoto.snapshotMissing()).isEqualTo("UPLOAD_FAILED");
        assertThat(withPhoto.snapshotMissing()).isNull();
        assertThat(browser.snapshotMissing()).isNull();
    }

    @Test
    @DisplayName("같은 clientId 로 다시 보내면 이벤트를 또 만들지 않는다")
    void resendWithSameClientIdKeepsOneEvent() {
        SessionSummaryResponse s = createSession(140L, true);
        String token = startWithConsent(s, "resend@test.dev");
        Long pid = participant(s.id(), "resend@test.dev").getId();
        Instant at = s.startsAt().plusSeconds(30);

        var request = new ProctorEventRequest(ProctorEvent.Type.TAB_HIDDEN, ProctorEvent.Source.BROWSER, at, 1200, null, null, null, "evt-0001-aaaa");
        var first = proctor.record(token, request);
        var second = proctor.record(token, request);

        assertThat(second.id()).isEqualTo(first.id());
        assertThat(proctor.eventsOf(s.id(), pid)).hasSize(1);
    }

    @Test
    @DisplayName("PC 시계가 몇 분 어긋난 이벤트는 버리지 않고 시험 시간 안쪽으로 맞춰 저장한다")
    void skewedEventTimeIsClamped() {
        SessionSummaryResponse s = createSession(141L, true);
        String token = startWithConsent(s, "skew@test.dev");

        var early = proctor.record(token, browserEvent(s.startsAt().minus(Duration.ofMinutes(3))));
        var future = proctor.record(token, browserEvent(clock.instant().plus(Duration.ofMinutes(3))));

        assertThat(early.startedAt()).isEqualTo(s.startsAt());
        assertThat(future.startedAt()).isEqualTo(clock.instant());
    }

    @Test
    @DisplayName("종료 뒤 30분 안에 늦게 도착한 이벤트는 받고, 그 뒤에는 거절한다")
    void lateEventWithinGraceIsAccepted() {
        SessionSummaryResponse s = createSession(142L, true);
        String token = startWithConsent(s, "late@test.dev");
        Instant at = s.endsAt().minusSeconds(10);

        clock.set(s.endsAt().plus(Duration.ofMinutes(20)));
        assertThat(proctor.record(token, browserEvent(at)).id()).isNotNull();
        clock.set(s.endsAt().plus(Duration.ofMinutes(31)));
        assertThatThrownBy(() -> proctor.record(token, browserEvent(at))).hasMessageContaining("끝난 시험");
    }

    @Test
    @DisplayName("담당자 판정: OK/SUSPECT 를 남기고 메모·판정자·시각을 기록, 지우면 미확인으로 돌아간다")
    void reviewEvent() {
        SessionSummaryResponse s = createSession(120L, true);
        startWithConsent(s, "review@test.dev");
        var ev = seedCam(s, "review@test.dev", ProctorEvent.Type.NO_FACE, s.startsAt(), null, false);

        var suspect = proctor.review(s.id(), ev.id(), ProctorEvent.Review.SUSPECT, " 휴대폰 보임 ", 7L);
        assertThat(suspect.review()).isEqualTo(ProctorEvent.Review.SUSPECT);
        assertThat(suspect.reviewNote()).isEqualTo("휴대폰 보임");
        assertThat(suspect.reviewedBy()).isEqualTo(7L);
        assertThat(suspect.reviewedAt()).isEqualTo(clock.instant());

        var cleared = proctor.review(s.id(), ev.id(), null, "무시됨", 7L);
        assertThat(cleared.review()).isNull();
        assertThat(cleared.reviewedBy()).isNull();
        assertThatThrownBy(() -> proctor.review(s.id(), ev.id(), ProctorEvent.Review.OK, null, null))
                .hasMessageContaining("판정한 사람");
        assertThatThrownBy(() -> proctor.review(s.id() + 999, ev.id(), ProctorEvent.Review.OK, null, 7L))
                .isInstanceOf(NotFoundException.class);
    }

    @Test
    @DisplayName("묶음 판정: 카메라 이벤트에 같은 판정을 한 번에, 섞인 브라우저 이벤트는 건너뛰고 다른 회차 번호면 아무것도 안 바꾼다")
    void reviewEpisode() {
        SessionSummaryResponse s = createSession(126L, true);
        String token = startWithConsent(s, "episode@test.dev");
        var a = seedCam(s, "episode@test.dev", ProctorEvent.Type.NO_FACE, s.startsAt().plusSeconds(10), null, false);
        var b = seedCam(s, "episode@test.dev", ProctorEvent.Type.HEAD_TURN, s.startsAt().plusSeconds(13), null, false);
        var browser = proctor.record(token, new ProctorEventRequest(ProctorEvent.Type.TAB_HIDDEN, ProctorEvent.Source.BROWSER,
                s.startsAt().plusSeconds(12), 2000, null, null, null, "brw-evt-0002"));

        var done = proctor.reviewAll(s.id(), List.of(a.id(), b.id(), browser.id(), a.id()), ProctorEvent.Review.OK, " 자리 정리 ", 7L);

        assertThat(done).extracting(ProctorEventResponse::id).containsExactly(a.id(), b.id());
        assertThat(done).allSatisfy(x -> {
            assertThat(x.review()).isEqualTo(ProctorEvent.Review.OK);
            assertThat(x.reviewNote()).isEqualTo("자리 정리");
            assertThat(x.reviewedBy()).isEqualTo(7L);
        });
        assertThat(eventRepo.findById(browser.id()).orElseThrow().getReview()).isNull();

        SessionSummaryResponse other = createSession(127L, true);
        startWithConsent(other, "episode-other@test.dev");
        var foreign = seedCam(other, "episode-other@test.dev", ProctorEvent.Type.NO_FACE, other.startsAt(), null, false);
        assertThatThrownBy(() -> proctor.reviewAll(s.id(), List.of(a.id(), foreign.id()), ProctorEvent.Review.SUSPECT, null, 7L))
                .isInstanceOf(NotFoundException.class);
        assertThat(eventRepo.findById(a.id()).orElseThrow().getReview()).isEqualTo(ProctorEvent.Review.OK);
    }

    @Test
    @DisplayName("브라우저 이벤트는 판정할 수 없고(이력만), 회차 목록의 미확인 수에도 세지 않는다")
    void browserEventsAreNotReviewable() {
        SessionSummaryResponse s = createSession(125L, true);
        String token = startWithConsent(s, "browser-review@test.dev");
        var browser = proctor.record(token, new ProctorEventRequest(ProctorEvent.Type.TAB_HIDDEN, ProctorEvent.Source.BROWSER,
                s.startsAt().plusSeconds(30), 2000, null, null, null, "brw-evt-0001"));
        assertThatThrownBy(() -> proctor.review(s.id(), browser.id(), ProctorEvent.Review.SUSPECT, null, 7L))
                .isInstanceOf(BadRequestException.class).hasMessageContaining("판정하지 않고");

        var open = eventRepo.countUnreviewedBySessionIds(List.of(s.id()));
        assertThat(open).isEmpty(); // 브라우저 이벤트만 있으면 미확인 0건

        seedCam(s, "browser-review@test.dev", ProctorEvent.Type.NO_FACE, s.startsAt().plusSeconds(60), null, false);
        assertThat(eventRepo.countUnreviewedBySessionIds(List.of(s.id()))).singleElement().extracting(ProctorEventRepository.SessionOpenCount::getOpen).isEqualTo(1L);
    }

    @Test
    @DisplayName("다른 회차 번호로는 사진을 볼 수 없다")
    void snapshotBelongsToSession() {
        SessionSummaryResponse s = createSession(112L, true);
        startWithConsent(s, "own@test.dev");
        var view = seedCam(s, "own@test.dev", ProctorEvent.Type.NO_FACE, s.startsAt(), null, true);

        assertThatThrownBy(() -> proctor.snapshot(s.id() + 999, view.id())).isInstanceOf(NotFoundException.class);
    }

    // ── 결과 ──

    @Test
    @DisplayName("결과: 점수 순위(동점 같은 순위), 분포, 감독 이벤트 합계, 데이터 절감률, CSV")
    void results() {
        SessionSummaryResponse s = createSession(113L, true);
        String a = startWithConsent(s, "a@test.dev");
        String b = startWithConsent(s, "b@test.dev");
        String c = startWithConsent(s, "c@test.dev");
        invite(s.id(), "=cmd@test.dev"); // CSV 주입 방어 확인용 (미응시)
        writeReport(entry.info(a).attempts().get(TASK), 80);
        writeReport(entry.info(b).attempts().get(TASK), 80);
        writeReport(entry.info(c).attempts().get(TASK), 55);
        seedCam(s, "c@test.dev", ProctorEvent.Type.NO_FACE, s.startsAt().plusSeconds(5), null, true);

        SessionResultService.Result r = results.result(s.id());

        assertThat(r.scored()).isEqualTo(3);
        assertThat(r.rows()).extracting(row -> row.rank() + ":" + row.score()).containsExactly("1:80", "1:80", "3:55", "0:null");
        assertThat(r.average()).isEqualTo(71.667);
        assertThat(r.distribution().get(8).count()).isEqualTo(2);
        assertThat(r.eventTotals()).containsEntry(ProctorEvent.Type.NO_FACE, 1L);
        assertThat(r.metrics().snapshotBytes()).isEqualTo(JPEG.length);
        assertThat(r.metrics().savedRatio()).isGreaterThan(0.999);

        String csv = results.csv(s.id());
        assertThat(csv).startsWith("﻿순위,이름,이메일");
        assertThat(csv).contains(",'=cmd@test.dev,");
    }

    // ── 도우미 ──

    private SessionSummaryResponse createSession(Long company, boolean proctoring) {
        return sessions.create(request(company, proctoring), 1L);
    }

    private ExamSessionRequest request(Long company, boolean proctoring) {
        return new ExamSessionRequest(company, "2026 하반기 실전", clock.instant().plus(Duration.ofMinutes(10)),
                clock.instant().plus(Duration.ofMinutes(70)), proctoring, List.of(TASK));
    }

    /** 토큰 원문은 DB 에 없으므로 메일러로 가는 이벤트에서 꺼낸다 */
    private String invite(Long sessionId, String email) {
        sessions.addParticipants(sessionId, List.of(new ParticipantInputDto("응시자", email)));
        return lastToken(participant(sessionId, email).getId());
    }

    private String lastToken(Long participantId) {
        return appEvents.stream(InvitesCreatedDto.class).flatMap(e -> e.invites().stream())
                .filter(i -> i.participantId().equals(participantId))
                .reduce((a, b) -> b).orElseThrow().token();
    }

    @Autowired com.pair.domain.exam.repository.ExamSessionRepository sessionRepository;

    private com.pair.domain.exam.repository.ExamSessionRepository sessionsRepo() {
        return sessionRepository;
    }

    private String startWithConsent(SessionSummaryResponse s, String email) {
        String token = invite(s.id(), email);
        entry.consent(token, consent());
        clock.set(s.startsAt());
        entry.start(token);
        return token;
    }

    private ExamParticipant participant(Long sessionId, String email) {
        return participants.findBySessionIdOrderByIdAsc(sessionId).stream()
                .filter(p -> p.getEmail().equals(email)).findFirst().orElseThrow();
    }

    private ConsentRequest consent() {
        return new ConsentRequest("v1", json.createObjectNode().put("camera", "pass"));
    }

    private static ProctorEventRequest browserEvent(Instant at) {
        return new ProctorEventRequest(ProctorEvent.Type.TAB_HIDDEN, ProctorEvent.Source.BROWSER, at, 1200, null, null, null);
    }

    /**
     * 카메라 이벤트를 넣는다. 서버 추론을 끈 회차는 응시자 PC 가 보내는 카메라 이벤트를 받지 않으므로,
     * 추론 서버가 저장한 것처럼 저장소에 직접 넣는다 (보관·증거 구간·판정·결과 시험용). photo 가 true 면 대표 사진도 붙인다.
     */
    private com.pair.domain.exam.dto.ProctorEventResponse seedCam(SessionSummaryResponse s, String email, ProctorEvent.Type type,
            Instant at, String clientId, boolean photo) {
        ExamParticipant p = participant(s.id(), email);
        ProctorEvent e = eventRepo.save(new ProctorEvent(p.getId(), type, at, 2100, new BigDecimal("0.910"), null, clock.instant()));
        e.assignClientId(clientId);
        if (photo) {
            String key = SnapshotStorage.keyOf(s.id(), e.getId());
            storage.put(key, JPEG);
            e.attachSnapshot(key, JPEG.length);
        }
        return com.pair.domain.exam.dto.ProctorEventResponse.from(eventRepo.save(e));
    }

    private void writeReport(String attemptId, int total) {
        var items = json.createArrayNode();
        items.addObject().put("key", "debug").put("name", "디버깅").put("max", 100).put("score", total);
        var report = json.createObjectNode().put("total", total).put("max", 100);
        report.set("items", items);
        attemptStore.writeReport(attemptId, report);
    }

    private static String subjectOf(MimeMessage m) {
        try {
            return m.getSubject() == null ? "" : m.getSubject();
        } catch (jakarta.mail.MessagingException e) {
            throw new IllegalStateException(e);
        }
    }

    // ── 끝난 시험의 입장 정보 (공용 PC 브라우저 기록에 남은 링크로 개인정보가 보이지 않게) ──

    @Test
    @DisplayName("종료 전에는 입장 정보에 이름·이메일·회사명이 들어 있다")
    void infoBeforeEndShowsPersonalData() {
        var company = companies.saveAndFlush(new com.pair.domain.company.entity.Company("개인정보테크", null, null, T0));
        SessionSummaryResponse s = createSession(company.getId(), false);
        String token = invite(s.id(), "keep@test.dev");

        clock.set(s.endsAt().plus(AttemptDeadlineService.GRACE)); // 유예 끝 시각까지는 아직 보인다
        EntryInfoResponse info = entry.info(token);

        assertThat(info.name()).isEqualTo("응시자");
        assertThat(info.email()).isEqualTo("keep@test.dev");
        assertThat(info.companyName()).isEqualTo("개인정보테크");
    }

    @Test
    @DisplayName("종료 + 유예가 지나면 입장 정보는 개인정보 없이 끝난 시험 상태만 돌려준다")
    void infoAfterEndAndGraceHidesPersonalData() {
        var company = companies.saveAndFlush(new com.pair.domain.company.entity.Company("개인정보테크", null, null, T0));
        SessionSummaryResponse s = createSession(company.getId(), false);
        String token = invite(s.id(), "gone@test.dev");

        clock.set(s.endsAt().plus(AttemptDeadlineService.GRACE).plusSeconds(1));
        EntryInfoResponse info = entry.info(token);

        assertThat(info.phase()).isEqualTo(ExamSession.Phase.ENDED);
        assertThat(info.name()).isNull();
        assertThat(info.email()).isNull();
        assertThat(info.companyName()).isNull();
    }

    @Test
    @DisplayName("취소한 회차의 입장 정보에도 개인정보가 없다")
    void infoOfCanceledSessionHidesPersonalData() {
        var company = companies.saveAndFlush(new com.pair.domain.company.entity.Company("개인정보테크", null, null, T0));
        SessionSummaryResponse s = createSession(company.getId(), false);
        String token = invite(s.id(), "canceled@test.dev");
        sessions.cancel(s.id());

        EntryInfoResponse info = entry.info(token);

        assertThat(info.phase()).isEqualTo(ExamSession.Phase.CANCELED);
        assertThat(info.name()).isNull();
        assertThat(info.email()).isNull();
        assertThat(info.companyName()).isNull();
    }

    @Test
    @DisplayName("종료 뒤에는 쓰기 API 도 개인정보 없이 답하거나 거절한다 (이미 제출한 사람의 제출 재요청 포함)")
    void writesAfterEndAreRejectedOrRedacted() {
        SessionSummaryResponse s = createSession(150L, false);
        String token = invite(s.id(), "late@test.dev");
        clock.set(s.startsAt());
        entry.start(token);
        entry.submit(token); // 모든 과제 제출

        clock.set(s.endsAt().plus(AttemptDeadlineService.GRACE).plusSeconds(1));

        assertThatThrownBy(() -> entry.enter(token)).hasMessageContaining("끝난");
        assertThatThrownBy(() -> entry.start(token)).hasMessageContaining("끝난");
        assertThatThrownBy(() -> entry.consent(token, new com.pair.domain.exam.dto.ConsentRequest("v2", json.createObjectNode()))).hasMessageContaining("끝난");
        EntryInfoResponse again = entry.submit(token); // 이미 제출했으면 예외 없이 현재 상태를 돌려준다
        assertThat(again.submittedAt()).isNotNull();
        assertThat(again.name()).isNull();
        assertThat(again.email()).isNull();
        assertThat(entry.submitTask(token, TASK).email()).isNull();
    }

    private static List<String> recipientsOf(MimeMessage m) {
        try {
            Address[] to = m.getRecipients(Message.RecipientType.TO);
            return to == null ? List.of() : java.util.Arrays.stream(to).map(Address::toString).toList();
        } catch (jakarta.mail.MessagingException e) {
            throw new IllegalStateException(e);
        }
    }

    private void doThrowForFailAddress() {
        org.mockito.Mockito.doAnswer(inv -> {
            MimeMessage m = inv.getArgument(0);
            if (recipientsOf(m).contains("fail@test.dev")) throw new MailSendException("smtp down");
            return null;
        }).when(mail).send(any(MimeMessage.class));
    }

    /** 메일 결과 저장은 다른 스레드라 잠깐 기다린다 (최대 3초) */
    @SuppressWarnings("BusyWait")
    private void awaitInviteStatus(Long sessionId, String email, ExamParticipant.InviteStatus expected)
            throws InterruptedException {
        long deadline = System.currentTimeMillis() + 3000;
        while (participant(sessionId, email).getInviteStatus() != expected && System.currentTimeMillis() < deadline) {
            Thread.sleep(50);
        }
        assertThat(participant(sessionId, email).getInviteStatus()).isEqualTo(expected);
    }
}
