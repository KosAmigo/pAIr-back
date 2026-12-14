package com.pair.domain.report.service;

import java.util.List;
import java.util.Map;
import java.util.concurrent.Semaphore;

import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import com.pair.domain.attempt.entity.Attempt;
import com.pair.domain.attempt.exception.AttemptNotFoundException;
import com.pair.domain.attempt.repository.AttemptRepository;
import com.pair.domain.credit.service.CreditService;
import com.pair.domain.exam.service.LiveAttemptAccessService;
import com.pair.domain.report.dto.ReportAskDto;
import com.pair.domain.report.dto.ReportQaMaterialDto;
import com.pair.domain.report.dto.ReportQaResponse;
import com.pair.global.config.ReportQaProperties;
import com.pair.global.error.BusinessException;
import com.pair.global.error.ForbiddenException;
import com.pair.global.error.NotFoundException;
import com.pair.global.error.TooManyRequestsException;
import com.pair.global.security.CompanyAccountAccessInterceptor;
import com.pair.global.security.CurrentUser;
import com.pair.global.security.RateCounter;

/**
 * 리포트 근거 질문의 권한, 모드, 크레딧, 호출 제한을 한곳에서 정한다(설계: pAIr-docs 설계/리포트_근거_질문_에이전트.md).
 * - 전체 모드(FULL): 관리자, 그 회차 회사의 담당자. 크레딧 없음, 도구는 채점 기준표의 힌트까지 읽는다
 * - 응시자 모드(APPLICANT): 자가진단 응시의 본인(관리자가 아닐 때). 질문 전에 크레딧을 차감하고 답을 못 만들면 돌려준다.
 *   숨은 자료는 도구에서 빠지고 출력 검사를 거친다
 * - 실전 응시자는 403
 */
@Service
public class ReportAskService {

    /** 사용자당 분당 질문 수 */
    static final int PER_MINUTE = 5;
    private static final String RATE_KEY = "report-ask:";
    /** 서버가 꽉 찼을 때 다시 시도하라고 알려 주는 초(질문 하나는 보통 10~30초) */
    static final long BUSY_RETRY_SECONDS = 10;

    private final ReportQaProperties props;
    private final AttemptRepository attempts;
    private final LiveAttemptAccessService live;
    private final ReportQaMaterialService materials;
    private final ReportQaAgentService agent;
    private final CreditService credits;
    private final RateCounter rates;
    private final TransactionTemplate transactions;
    /** 질문은 요청 스레드를 최대 max-seconds 초 붙잡는다. 동시에 돌리는 수를 막아 Tomcat 스레드가 질문으로 다 차지 않게 한다 */
    private final Semaphore running;

    public ReportAskService(ReportQaProperties props, AttemptRepository attempts, LiveAttemptAccessService live,
            ReportQaMaterialService materials, ReportQaAgentService agent, CreditService credits, RateCounter rates,
            TransactionTemplate transactions) {
        this.props = props;
        this.attempts = attempts;
        this.live = live;
        this.materials = materials;
        this.agent = agent;
        this.credits = credits;
        this.rates = rates;
        this.transactions = transactions;
        this.running = new Semaphore(props.maxConcurrentOr());
    }

    enum Mode { FULL, APPLICANT }

    /** 리포트 조회 응답에 붙일 reportAsk. 권한이 없거나 스위치가 꺼져 있으면 enabled=false */
    public ReportAskDto availability(CurrentUser user, long attemptId) {
        if (!props.enabled()) return ReportAskDto.OFF;
        try {
            Mode mode = mode(user, find(attemptId));
            return new ReportAskDto(true, mode == Mode.APPLICANT ? credits.reportAskCost() : null);
        } catch (BusinessException e) {
            return ReportAskDto.OFF;
        }
    }

    public ReportQaResponse ask(CurrentUser user, long attemptId, String question) {
        if (!props.enabled()) throw new NotFoundException("REPORT_QA_OFF", "리포트 질문 기능이 꺼져 있습니다.");
        Mode mode = mode(user, find(attemptId));
        String key = RATE_KEY + user.userId();
        RateCounter.Result rate = rates.tryAcquire(Map.of(key, PER_MINUTE), RateCounter.ONE_MINUTE);
        if (!rate.allowed()) {
            throw new TooManyRequestsException("REPORT_ASK_TOO_MANY", "리포트 질문을 너무 자주 보냈습니다. 1분에 " + PER_MINUTE + "번까지 보낼 수 있습니다.", rate.maxWait());
        }
        // 자리가 없으면 크레딧을 차감하기 전에 바로 돌려보낸다(횟수에도 세지 않는다)
        if (!running.tryAcquire()) {
            rates.release(List.of(key), rate.id());
            throw new TooManyRequestsException("REPORT_ASK_BUSY", "지금 질문이 몰려 잠시 받을 수 없습니다. " + BUSY_RETRY_SECONDS + "초 뒤에 다시 보내 주세요.", BUSY_RETRY_SECONDS);
        }
        try {
            ReportQaResponse r = mode == Mode.APPLICANT ? askAsApplicant(user, attemptId, question) : askFull(attemptId, question);
            if (ReportQaResponse.FAILED.equals(r.status())) rates.release(List.of(key), rate.id());
            return r;
        } catch (RuntimeException e) {
            rates.release(List.of(key), rate.id());
            throw e;
        } finally {
            running.release();
        }
    }

    private ReportQaResponse askFull(long attemptId, String question) {
        return agent.ask(materials.load(attemptId, false), question).withCredit(0, null);
    }

    private ReportQaResponse askAsApplicant(CurrentUser user, long attemptId, String question) {
        // 자료를 먼저 읽는다: 리포트가 없으면 404 로 끝나고 크레딧은 건드리지 않는다
        ReportQaMaterialDto m = materials.load(attemptId, true);
        Long userId = user.userId();
        Long chargeId = transactions.execute(s -> credits.chargeReportAsk(userId)); // 차감한 원장 행 id(면제면 null). 환불이 이 id 로 한 번만 돌려준다
        boolean charged = chargeId != null;
        ReportQaResponse r;
        try {
            r = agent.ask(m, question);
        } catch (RuntimeException e) {
            if (charged) transactions.executeWithoutResult(s -> credits.refundReportAsk(userId, chargeId));
            throw e;
        }
        int balance;
        if (charged && ReportQaResponse.FAILED.equals(r.status())) {
            balance = transactions.execute(s -> credits.refundReportAsk(userId, chargeId));
            return r.withCredit(0, balance).forApplicant();
        }
        if (!charged) return r.withCredit(0, null).forApplicant();
        return r.withCredit(credits.reportAskCost(), credits.balance(userId)).forApplicant();
    }

    private Mode mode(CurrentUser user, Attempt a) {
        if (a.getUserId() == null) {
            // 실전 응시: 그 회차 회사의 담당자와 관리자만(응시자 본인은 공정성 때문에 막는다)
            live.requireResultViewer(user, a.getParticipantId());
            return Mode.FULL;
        }
        // 관리자 본인의 응시만 여기까지 온다(남의 자가진단은 응시자 경로의 AttemptOwnerInterceptor 가 리포트 조회와 같이 막고, 관리자는 /api/admin/attempts/{id}/report/ask 로 본다)
        if (user.isAdmin()) return Mode.FULL;
        if (!a.getUserId().equals(user.userId())) throw new ForbiddenException("다른 회원의 응시입니다.");
        if (user.isCompanyMember()) throw new ForbiddenException(CompanyAccountAccessInterceptor.DENIED_MESSAGE);
        return Mode.APPLICANT;
    }

    private Attempt find(long attemptId) {
        return attempts.findById(attemptId).filter(x -> !x.isDeleted()).orElseThrow(() -> new AttemptNotFoundException("없는 응시입니다: " + attemptId));
    }
}
