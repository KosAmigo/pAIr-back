package com.pair.domain.exam.service;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Optional;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import com.pair.domain.auth.entity.AuthAccount;
import com.pair.domain.auth.repository.AuthAccountRepository;
import com.pair.domain.company.repository.CompanyRepository;
import com.pair.domain.exam.dto.VisionServerStatusResponse.State;
import com.pair.domain.exam.entity.ExamSession;
import com.pair.domain.exam.repository.ExamSessionRepository;
import com.pair.domain.exam.repository.VisionServerRequestRepository;
import com.pair.global.config.ExamProperties;
import com.pair.global.error.CodedException;
import com.pair.infra.mail.MailClient;
import com.pair.infra.mail.MailLayout;

/**
 * 추론 서버가 준비되면 회차를 만든 사람에게 알리는 메일.
 * 자동(스케줄러): 아직 안 보낸 요청마다 한 번만 보낸다. 보내기 전에 notified_at 을 선점해 같은 요청에 두 번 나가지 않게 하고,
 * 메일이 실패하면 선점을 풀어(notified_at 비움) 다음 점검이나 수동 발송 때 다시 보낼 수 있게 한다.
 * 수동(관리자): 서버가 준비됨일 때만, 이미 보냈어도 다시 보낸다.
 * 앱 안 알림은 메일과 따로 만든다(자동은 회차당 한 번, 수동은 매번 새로). 알림이 실패해도 메일과 스케줄러는 멈추지 않는다.
 */
@Service
@Slf4j
@RequiredArgsConstructor
public class VisionReadyMailService {
    private static final ZoneId KST = ZoneId.of("Asia/Seoul");
    private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(KST);

    private final VisionServerRequestRepository requests;
    private final ExamSessionRepository sessions;
    private final CompanyRepository companies;
    private final AuthAccountRepository accounts;
    private final VisionServerRequestService requestService;
    private final VisionServerService server;
    private final VisionReadyAppNoticeService appNotice;
    private final MailClient mail;
    private final ExamProperties props;
    private final TransactionTemplate tx;
    private final Clock clock;

    /** 보낼 메일 한 통 */
    record Mail(String to, String subject, String text, String html) {
    }

    /** 처리됨인데 아직 안 알린 요청 전부. 실패해도 다른 요청은 계속 보낸다 */
    public int sendAllUnnotified() {
        int sent = 0;
        for (Long sessionId : requests.findUnnotifiedHandledSessionIds()) {
            if (sendOnce(sessionId)) sent++;
        }
        return sent;
    }

    /** 점검할 일이 있는지 (없으면 서버 상태를 묻지 않는다) */
    public boolean hasUnnotified() {
        return requests.existsByHandledAtIsNotNullAndNotifiedAtIsNull();
    }

    private boolean sendOnce(Long sessionId) {
        Instant claimedAt = clock.instant();
        Integer claimed = tx.execute(s -> requests.claimNotice(sessionId, claimedAt));
        if (claimed == null || claimed == 0) return false;
        appNotice.notifySession(sessionId, true);
        try {
            Optional<Mail> msg = Optional.ofNullable(tx.execute(s -> build(sessionId))).flatMap(m -> m);
            if (msg.isEmpty()) {
                release(sessionId, claimedAt);
                return false;
            }
            mail.send(props.mailFrom(), msg.get().to(), msg.get().subject(), msg.get().text(), msg.get().html());
            return true;
        } catch (RuntimeException e) {
            // 메일 주소는 개인정보라 로그에 남기지 않는다
            log.warn("추론 서버 준비 메일 발송 실패: sessionId={} ({})", sessionId, e.getClass().getSimpleName());
            release(sessionId, claimedAt);
            return false;
        }
    }

    private void release(Long sessionId, Instant claimedAt) {
        tx.executeWithoutResult(s -> requests.releaseNotice(sessionId, claimedAt));
    }

    /** 관리자 수동 발송(다시 보내기 포함). 보낸 시각을 돌려준다 */
    public Instant resend(Long sessionId) {
        if (!requests.existsBySessionId(sessionId)) throw new CodedException(HttpStatus.NOT_FOUND, "REQUEST_NOT_FOUND", "추론 서버 켜기 요청이 없는 회차입니다.");
        if (server.status().state() != State.READY) {
            throw new CodedException(HttpStatus.CONFLICT, "VISION_SERVER_NOT_READY", "추론 서버가 준비됨일 때만 알릴 수 있습니다.");
        }
        requestService.markAllHandled();
        appNotice.notifySession(sessionId, false);
        Optional<Mail> msg = Optional.ofNullable(tx.execute(s -> build(sessionId))).flatMap(m -> m);
        if (msg.isEmpty()) {
            throw new CodedException(HttpStatus.CONFLICT, "NO_RECIPIENT", "회차를 만든 사람의 이메일을 찾을 수 없습니다.");
        }
        try {
            mail.send(props.mailFrom(), msg.get().to(), msg.get().subject(), msg.get().text(), msg.get().html());
        } catch (RuntimeException e) {
            log.warn("추론 서버 준비 메일 재발송 실패: sessionId={} ({})", sessionId, e.getClass().getSimpleName());
            throw new CodedException(HttpStatus.BAD_GATEWAY, "MAIL_FAILED", "메일을 보내지 못했습니다. 잠시 뒤 다시 시도해 주세요.");
        }
        Instant now = clock.instant();
        tx.executeWithoutResult(s -> requests.setNotified(sessionId, now));
        return now;
    }

    /** 회차·회사·생성자를 읽어 메일을 만든다. 보낼 수 없으면(회차 없음, 생성자 없음·탈퇴) 비어 있다 */
    Optional<Mail> build(Long sessionId) {
        ExamSession s = sessions.findById(sessionId).orElse(null);
        if (s == null) return Optional.empty();
        AuthAccount creator = accounts.findById(s.getCreatedBy()).filter(a -> a.getDeletedAt() == null).orElse(null);
        if (creator == null) return Optional.empty();
        String company = companies.findById(s.getCompanyId()).map(c -> c.getName()).orElse("-");
        return Optional.of(compose(creator, company, s));
    }

    Mail compose(AuthAccount creator, String company, ExamSession s) {
        String when = WHEN.format(s.getStartsAt()) + " (한국 시간)";
        String url = detailUrl(s.getId());
        String notice = "AI 카메라 감독 서버가 준비되었습니다. 응시자는 시작 30분 전부터 입장할 수 있습니다.";
        String text = """
                %s님, 안녕하세요.

                %s
                회사: %s
                회차: %s
                시작 시각: %s

                회차 상세: %s
                """.formatted(creator.getName(), notice, company, s.getTitle(), when, url);
        String html = MailLayout.html(s.getTitle() + " 추론 서버가 준비되었습니다", creator.getName() + "님, 안녕하세요.",
                List.of(notice),
                List.of(new MailLayout.Fact("회사", company), new MailLayout.Fact("회차", s.getTitle()),
                        new MailLayout.Fact("시작 시각", when)),
                new MailLayout.Button("회차 상세 보기", url), List.of(),
                "이 메일은 pAIr 추론 서버 준비 알림을 위해 자동으로 발송되었습니다. 회신하지 않아도 됩니다.");
        return new Mail(creator.getEmail(), "[pAIr] " + s.getTitle() + " 추론 서버가 준비되었습니다", text, html);
    }

    String detailUrl(Long sessionId) {
        String base = props.entryBaseUrl();
        if (base.endsWith("/")) base = base.substring(0, base.length() - 1);
        return base + "/console/sessions/" + sessionId;
    }
}
