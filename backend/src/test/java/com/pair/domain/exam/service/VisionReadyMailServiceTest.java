package com.pair.domain.exam.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mail.MailSendException;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.pair.domain.auth.entity.AuthAccount;
import com.pair.domain.auth.repository.AuthAccountRepository;
import com.pair.domain.company.entity.Company;
import com.pair.domain.company.repository.CompanyRepository;
import com.pair.domain.exam.dto.VisionServerStatusResponse;
import com.pair.domain.exam.dto.VisionServerStatusResponse.State;
import com.pair.domain.exam.entity.ExamSession;
import com.pair.domain.exam.repository.ExamSessionRepository;
import com.pair.domain.exam.repository.VisionServerRequestRepository;
import com.pair.global.config.ExamProperties;
import com.pair.global.error.CodedException;
import com.pair.infra.mail.MailClient;

/** 추론 서버 준비 메일: 내용, 중복 방지(선점), 실패 시 되돌림, 수동 발송의 READY 확인과 재발송 */
class VisionReadyMailServiceTest {
    static final Instant NOW = Instant.parse("2026-12-03T04:05:00Z");
    static final Instant STARTS = Instant.parse("2026-12-10T01:00:00Z");

    VisionServerRequestRepository requests = mock(VisionServerRequestRepository.class);
    ExamSessionRepository sessions = mock(ExamSessionRepository.class);
    CompanyRepository companies = mock(CompanyRepository.class);
    AuthAccountRepository accounts = mock(AuthAccountRepository.class);
    VisionServerRequestService requestService = mock(VisionServerRequestService.class);
    VisionServerService server = mock(VisionServerService.class);
    VisionReadyAppNoticeService appNotice = mock(VisionReadyAppNoticeService.class);
    MailClient mail = mock(MailClient.class);
    VisionReadyMailService service = new VisionReadyMailService(requests, sessions, companies, accounts, requestService, server, appNotice, mail,
            ExamProperties.defaults(), new TransactionTemplate(mock(PlatformTransactionManager.class)), Clock.fixed(NOW, ZoneOffset.UTC));

    private static VisionServerStatusResponse status(State state) {
        return new VisionServerStatusResponse(state, null, null, 0, null, null, null, 0, null, null);
    }

    @BeforeEach
    void seed() {
        ExamSession s = new ExamSession(7L, "백엔드 실전", STARTS, STARTS.plusSeconds(3600), true, List.of(1L), 4L, NOW);
        ReflectionTestUtils.setField(s, "id", 10L);
        when(sessions.findById(10L)).thenReturn(Optional.of(s));
        AuthAccount creator = mock(AuthAccount.class);
        when(creator.getName()).thenReturn("김매니저");
        when(creator.getEmail()).thenReturn("mgr@pair.test");
        when(accounts.findById(4L)).thenReturn(Optional.of(creator));
        Company company = mock(Company.class);
        when(company.getName()).thenReturn("가나다기업");
        when(companies.findById(7L)).thenReturn(Optional.of(company));
        when(requests.existsBySessionId(10L)).thenReturn(true);
        when(requests.findUnnotifiedHandledSessionIds()).thenReturn(List.of(10L));
        when(requests.claimNotice(10L, NOW)).thenReturn(1);
    }

    @Test
    @DisplayName("메일에 회사·회차·시작 시각(한국 시간)·안내 문구·회차 상세 링크가 글자와 HTML 모두에 들어간다")
    void content() {
        VisionReadyMailService.Mail m = service.build(10L).orElseThrow();
        assertThat(m.to()).isEqualTo("mgr@pair.test");
        for (String body : List.of(m.text(), m.html())) {
            assertThat(body).contains("가나다기업", "백엔드 실전", "2026-12-10 10:00 (한국 시간)",
                    "/console/sessions/10").contains("시작 30분 전부터 입장할 수 있습니다");
        }
        assertThat(m.html()).contains("AI 카메라 감독 서버가 준비되었습니다");
    }

    @Test
    @DisplayName("자동 발송: 아직 안 알린 요청에 한 번 보내고, 선점에 실패하면(이미 보냄) 보내지 않는다")
    void autoSendsOnceAndSkipsClaimed() {
        assertThat(service.sendAllUnnotified()).isEqualTo(1);
        verify(appNotice).notifySession(10L, true);
        verify(mail).send(anyString(), eq("mgr@pair.test"), anyString(), anyString(), anyString());

        when(requests.claimNotice(10L, NOW)).thenReturn(0);
        assertThat(service.sendAllUnnotified()).isZero();
        verify(mail, times(1)).send(anyString(), anyString(), anyString(), anyString(), anyString());
    }

    @Test
    @DisplayName("메일이 실패하면 예외를 밖으로 내지 않고 선점을 풀어 notified_at 을 비운다 (다시 보낼 수 있다)")
    void failureReleasesClaim() {
        doThrow(new MailSendException("smtp down")).when(mail).send(anyString(), anyString(), anyString(), anyString(), anyString());
        assertThat(service.sendAllUnnotified()).isZero();
        verify(requests).releaseNotice(10L, NOW);
    }

    @Test
    @DisplayName("생성자를 찾을 수 없으면 보내지 않고 선점을 푼다")
    void noCreatorReleases() {
        when(accounts.findById(4L)).thenReturn(Optional.empty());
        assertThat(service.sendAllUnnotified()).isZero();
        verify(requests).releaseNotice(10L, NOW);
        verifyNoInteractions(mail);
        verify(appNotice).notifySession(10L, true); // 메일을 못 보내도 앱 알림은 나간다
    }

    @Test
    @DisplayName("수동 발송: 서버가 준비됨이 아니면 VISION_SERVER_NOT_READY(409)로 거절하고 메일을 보내지 않는다")
    void manualRejectedWhenNotReady() {
        for (State s : new State[] {State.OFF, State.STARTING, State.STOPPING, State.ERROR}) {
            when(server.status()).thenReturn(status(s));
            assertThatThrownBy(() -> service.resend(10L)).isInstanceOfSatisfying(CodedException.class, e -> {
                assertThat(e.code()).isEqualTo("VISION_SERVER_NOT_READY");
                assertThat(e.status()).isEqualTo(HttpStatus.CONFLICT);
            });
        }
        verifyNoInteractions(mail);
        verify(requests, never()).setNotified(any(), any());
    }

    @Test
    @DisplayName("수동 발송: 준비됨이면 이미 보냈어도 다시 보내고 보낸 시각을 새로 기록한다")
    void manualResends() {
        when(server.status()).thenReturn(status(State.READY));
        assertThat(service.resend(10L)).isEqualTo(NOW);
        assertThat(service.resend(10L)).isEqualTo(NOW);
        verify(mail, times(2)).send(anyString(), anyString(), anyString(), anyString(), anyString());
        verify(requests, times(2)).setNotified(10L, NOW);
        verify(appNotice, times(2)).notifySession(10L, false); // 다시 알리기는 앱 알림도 새로 만든다
    }

    @Test
    @DisplayName("수동 발송 중 메일이 실패하면 MAIL_FAILED(502)이고 기존 보낸 시각은 그대로다")
    void manualMailFailure() {
        when(server.status()).thenReturn(status(State.READY));
        doThrow(new MailSendException("smtp down")).when(mail).send(anyString(), anyString(), anyString(), anyString(), anyString());
        assertThatThrownBy(() -> service.resend(10L)).isInstanceOfSatisfying(CodedException.class,
                e -> assertThat(e.code()).isEqualTo("MAIL_FAILED"));
        verify(requests, never()).setNotified(any(), any());
    }

    @Test
    @DisplayName("요청이 없는 회차는 404")
    void manualNotFound() {
        when(requests.existsBySessionId(99L)).thenReturn(false);
        assertThatThrownBy(() -> service.resend(99L)).isInstanceOfSatisfying(CodedException.class,
                e -> assertThat(e.status()).isEqualTo(HttpStatus.NOT_FOUND));
    }
}
