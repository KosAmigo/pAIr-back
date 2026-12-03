package com.pair.domain.exam.service;

import java.util.LinkedHashSet;
import java.util.Set;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import com.pair.domain.auth.entity.AuthAccount;
import com.pair.domain.auth.repository.AuthAccountRepository;
import com.pair.domain.exam.entity.ExamSession;
import com.pair.domain.exam.repository.ExamSessionRepository;
import com.pair.domain.notification.service.NotificationService;

/**
 * 추론 서버 준비 앱 안 알림: 회차 회사의 매니저·감독관 전원과 회차 생성자에게 종 알림을 만든다(중복 제거).
 * 자동 발송은 회차당 한 번(dedupe), 관리자의 다시 알리기는 매번 새 알림. 실패는 로그만 남기고 던지지 않는다.
 */
@Service
@Slf4j
@RequiredArgsConstructor
public class VisionReadyAppNoticeService {
    static final String TYPE = "VISION_SERVER_READY";
    static final String TITLE = "AI 감독 서버 준비 완료";

    private final ExamSessionRepository sessions;
    private final AuthAccountRepository accounts;
    private final NotificationService notifications;

    /** 알림을 만든 사람 수. 회차가 없거나 실패하면 0 */
    public int notifySession(Long sessionId, boolean once) {
        try {
            ExamSession s = sessions.findById(sessionId).orElse(null);
            if (s == null) return 0;
            Set<Long> recipients = new LinkedHashSet<>(accounts.findActiveSupervisorIds(s.getCompanyId()));
            if (s.getCreatedBy() != null && accounts.findById(s.getCreatedBy()).filter(AuthAccount::isActive).isPresent()) {
                recipients.add(s.getCreatedBy());
            }
            String body = "'" + s.getTitle() + "' 회차의 AI 카메라 감독 서버가 준비되었습니다. 응시자는 시작 30분 전부터 입장할 수 있습니다.";
            return notifications.createForUsers(recipients, TYPE, TITLE, body, "/console/sessions/" + sessionId,
                    once ? "vision-ready:" + sessionId : null);
        } catch (RuntimeException e) {
            log.warn("추론 서버 준비 앱 알림 생성 실패: sessionId={} ({})", sessionId, e.getClass().getSimpleName());
            return 0;
        }
    }
}
