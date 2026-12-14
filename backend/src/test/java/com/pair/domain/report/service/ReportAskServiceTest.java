package com.pair.domain.report.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.pair.domain.attempt.entity.Attempt;
import com.pair.domain.attempt.repository.AttemptRepository;
import com.pair.domain.credit.exception.InsufficientCreditException;
import com.pair.domain.credit.service.CreditService;
import com.pair.domain.exam.service.LiveAttemptAccessService;
import com.pair.domain.report.dto.ReportAskDto;
import com.pair.domain.report.dto.ReportQaMaterialDto;
import com.pair.domain.report.dto.ReportQaResponse;
import com.pair.global.config.ReportQaProperties;
import com.pair.global.error.ForbiddenException;
import com.pair.global.error.NotFoundException;
import com.pair.global.error.TooManyRequestsException;
import com.pair.global.security.CurrentUser;
import com.pair.global.security.RateCounter;

/** 리포트 근거 질문의 권한(전체 모드, 응시자 모드, 실전 응시자), 크레딧 차감과 환불, 분당 제한 */
class ReportAskServiceTest {

    static final long ME = 10L;
    static final long ATTEMPT = 500L;
    static final CurrentUser USER = new CurrentUser(ME, CurrentUser.Role.USER, null);
    static final CurrentUser ADMIN = new CurrentUser(1L, CurrentUser.Role.ADMIN, null);
    static final CurrentUser MANAGER = new CurrentUser(20L, CurrentUser.Role.MANAGER, 7L);
    static final ReportQaMaterialDto FULL = new ReportQaMaterialDto("점수", "과제");
    static final ReportQaMaterialDto APPLICANT = new ReportQaMaterialDto("점수", "과제", true, List.of("숨은 사례 입력 99999 기대 출력 77"));

    AttemptRepository attempts;
    LiveAttemptAccessService live;
    ReportQaMaterialService materials;
    ReportQaAgentService agent;
    CreditService credits;
    ReportAskService service;
    ReportQaProperties on = new ReportQaProperties("on", null, null, null, null, null, null, null);

    @BeforeEach
    void setUp() {
        attempts = mock(AttemptRepository.class);
        live = mock(LiveAttemptAccessService.class);
        materials = mock(ReportQaMaterialService.class);
        agent = mock(ReportQaAgentService.class);
        credits = mock(CreditService.class);
        when(credits.reportAskCost()).thenReturn(20);
        when(materials.load(anyLong(), anyBoolean())).thenAnswer(i -> i.getArgument(1, Boolean.class) ? APPLICANT : FULL);
        service = newService(on);
    }

    ReportAskService newService(ReportQaProperties props) {
        return new ReportAskService(props, attempts, live, materials, agent, credits, RateCounter.memory(Clock.systemUTC()),
                new TransactionTemplate(mock(PlatformTransactionManager.class)));
    }

    void self(long owner) {
        when(attempts.findById(ATTEMPT)).thenReturn(Optional.of(Attempt.self(owner, 1L, "test", Instant.now())));
    }

    void liveAttempt() {
        when(attempts.findById(ATTEMPT)).thenReturn(Optional.of(Attempt.live(3L, 1L, "test", Instant.now())));
    }

    static ReportQaResponse answered() {
        return new ReportQaResponse(ReportQaResponse.ANSWERED, "답", List.of(), null, 9L, "claude-sonnet-5-5", 1000, 100, 3, 2, 800);
    }

    @Test
    @DisplayName("스위치가 꺼져 있으면 404")
    void switchOff() {
        self(ME);
        ReportAskService off = newService(new ReportQaProperties("off", null, null, null, null, null, null, null));

        assertThatThrownBy(() -> off.ask(USER, ATTEMPT, "왜?")).isInstanceOf(NotFoundException.class);
        assertThat(off.availability(USER, ATTEMPT)).isEqualTo(ReportAskDto.OFF);
        verify(credits, never()).chargeReportAsk(any());
    }

    @Test
    @DisplayName("응시자 본인: 질문 전에 20 크레딧을 차감하고, 내부 값은 비워 돌려준다")
    void applicantCharged() {
        self(ME);
        when(credits.chargeReportAsk(ME)).thenReturn(77L);
        when(credits.balance(ME)).thenReturn(180);
        when(agent.ask(any(), anyString())).thenReturn(answered());

        ReportQaResponse r = service.ask(USER, ATTEMPT, "왜 이 점수야?");

        assertThat(r.status()).isEqualTo(ReportQaResponse.ANSWERED);
        assertThat(r.creditsCharged()).isEqualTo(20);
        assertThat(r.balance()).isEqualTo(180);
        assertThat(r.runId()).isNull();
        assertThat(r.model()).isNull();
        assertThat(r.inputTokens()).isZero();
        verify(materials).load(ATTEMPT, true);
        verify(agent).ask(APPLICANT, "왜 이 점수야?");
    }

    @Test
    @DisplayName("답을 못 만들면(FAILED) 크레딧을 돌려준다")
    void failedIsRefunded() {
        self(ME);
        when(credits.chargeReportAsk(ME)).thenReturn(77L);
        when(credits.refundReportAsk(ME, 77L)).thenReturn(200);
        when(agent.ask(any(), anyString())).thenReturn(ReportQaResponse.failed("budget", "claude-sonnet-5-5"));

        ReportQaResponse r = service.ask(USER, ATTEMPT, "왜?");

        assertThat(r.status()).isEqualTo(ReportQaResponse.FAILED);
        assertThat(r.creditsCharged()).isZero();
        assertThat(r.balance()).isEqualTo(200);
        verify(credits).refundReportAsk(ME, 77L);
    }

    @Test
    @DisplayName("에이전트가 예외를 던져도 크레딧을 돌려주고 예외는 그대로 나간다")
    void exceptionIsRefunded() {
        self(ME);
        when(credits.chargeReportAsk(ME)).thenReturn(77L);
        when(agent.ask(any(), anyString())).thenThrow(new IllegalStateException("boom"));

        assertThatThrownBy(() -> service.ask(USER, ATTEMPT, "왜?")).isInstanceOf(IllegalStateException.class);
        verify(credits).refundReportAsk(ME, 77L);
    }

    @Test
    @DisplayName("크레딧이 모자라면 402 예외이고 AI 는 부르지 않는다")
    void insufficientCredit() {
        self(ME);
        doThrow(new InsufficientCreditException("부족")).when(credits).chargeReportAsk(ME);

        assertThatThrownBy(() -> service.ask(USER, ATTEMPT, "왜?")).isInstanceOf(InsufficientCreditException.class);
        verify(agent, never()).ask(any(), anyString());
        verify(credits, never()).refundReportAsk(any(), any());
    }

    @Test
    @DisplayName("관리자는 자기 자가진단에서도 전체 모드이고 크레딧을 건드리지 않는다")
    void adminFreeFullMode() {
        when(attempts.findById(ATTEMPT)).thenReturn(Optional.of(Attempt.self(ADMIN.userId(), 1L, "test", Instant.now())));
        when(agent.ask(any(), anyString())).thenReturn(answered());

        ReportQaResponse r = service.ask(ADMIN, ATTEMPT, "왜?");

        assertThat(r.creditsCharged()).isZero();
        assertThat(r.balance()).isNull();
        assertThat(r.runId()).isEqualTo(9L);
        verify(materials).load(ATTEMPT, false);
        verify(credits, never()).chargeReportAsk(any());
    }

    @Test
    @DisplayName("남의 자가진단 응시는 403, 차감 없음")
    void othersAttempt() {
        self(999L);

        assertThatThrownBy(() -> service.ask(USER, ATTEMPT, "왜?")).isInstanceOf(ForbiddenException.class);
        verify(credits, never()).chargeReportAsk(any());
        assertThat(service.availability(USER, ATTEMPT)).isEqualTo(ReportAskDto.OFF);
    }

    @Test
    @DisplayName("실전 응시: 결과를 볼 수 있는 담당자는 무료 전체 모드, 볼 수 없는 사람(응시자 포함)은 403")
    void liveAttemptAccess() {
        liveAttempt();
        when(agent.ask(any(), anyString())).thenReturn(answered());

        ReportQaResponse r = service.ask(MANAGER, ATTEMPT, "왜?");
        assertThat(r.creditsCharged()).isZero();
        assertThat(r.balance()).isNull();
        verify(materials).load(ATTEMPT, false);
        assertThat(service.availability(MANAGER, ATTEMPT)).isEqualTo(new ReportAskDto(true, null));

        doThrow(new ForbiddenException("이 응시의 결과를 볼 수 없습니다.")).when(live).requireResultViewer(USER, 3L);
        assertThatThrownBy(() -> service.ask(USER, ATTEMPT, "왜?")).isInstanceOf(ForbiddenException.class);
        assertThat(service.availability(USER, ATTEMPT)).isEqualTo(ReportAskDto.OFF);
        verify(credits, never()).chargeReportAsk(any());
    }

    @Test
    @DisplayName("리포트 조회의 reportAsk: 응시자 모드는 비용 20, 담당자는 null")
    void availabilityCost() {
        self(ME);
        assertThat(service.availability(USER, ATTEMPT)).isEqualTo(new ReportAskDto(true, 20));
    }

    @Test
    @DisplayName("사용자당 분당 5번까지, 여섯 번째는 429")
    void ratePerMinute() {
        self(ME);
        when(credits.chargeReportAsk(ME)).thenReturn(77L);
        when(agent.ask(any(), anyString())).thenReturn(answered());
        for (int i = 0; i < ReportAskService.PER_MINUTE; i++) service.ask(USER, ATTEMPT, "질문 " + i);

        assertThatThrownBy(() -> service.ask(USER, ATTEMPT, "질문 6")).isInstanceOf(TooManyRequestsException.class);
        verify(credits, org.mockito.Mockito.times(ReportAskService.PER_MINUTE)).chargeReportAsk(ME);
    }

    @Test
    @DisplayName("동시에 돌리는 질문이 한도를 넘으면 크레딧을 건드리지 않고 바로 429, 끝나면 다시 받는다")
    void busyWhenTooManyRunning() throws Exception {
        ReportAskService one = newService(new ReportQaProperties("on", null, null, null, null, null, null, null, 1));
        self(ME);
        when(credits.chargeReportAsk(ME)).thenReturn(77L);
        java.util.concurrent.CountDownLatch inAgent = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch finish = new java.util.concurrent.CountDownLatch(1);
        when(agent.ask(any(), anyString())).thenAnswer(inv -> {
            inAgent.countDown();
            finish.await();
            return answered();
        });
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newSingleThreadExecutor();
        try {
            java.util.concurrent.Future<ReportQaResponse> first = pool.submit(() -> one.ask(USER, ATTEMPT, "첫 질문"));
            assertThat(inAgent.await(5, java.util.concurrent.TimeUnit.SECONDS)).isTrue();

            assertThatThrownBy(() -> one.ask(USER, ATTEMPT, "둘째 질문"))
                    .isInstanceOfSatisfying(TooManyRequestsException.class, e -> {
                        assertThat(e.code()).isEqualTo("REPORT_ASK_BUSY");
                        assertThat(e.getRetryAfterSeconds()).isEqualTo(ReportAskService.BUSY_RETRY_SECONDS);
                    });
            verify(credits, org.mockito.Mockito.times(1)).chargeReportAsk(ME);

            finish.countDown();
            first.get(5, java.util.concurrent.TimeUnit.SECONDS);
            assertThat(one.ask(USER, ATTEMPT, "셋째 질문").status()).isNotEqualTo(ReportQaResponse.FAILED);
        } finally {
            finish.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    @DisplayName("답을 못 만든 질문은 분당 횟수에서도 뺀다")
    void failedDoesNotCountForRate() {
        self(ME);
        when(credits.chargeReportAsk(ME)).thenReturn(77L);
        when(agent.ask(any(), anyString())).thenReturn(ReportQaResponse.failed("budget", "m"));
        for (int i = 0; i < ReportAskService.PER_MINUTE + 2; i++) service.ask(USER, ATTEMPT, "질문 " + i);

        verify(credits, org.mockito.Mockito.times(ReportAskService.PER_MINUTE + 2)).chargeReportAsk(ME);
    }
}
