package com.pair.domain.monitoring.service;

import java.time.Clock;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import com.pair.domain.auth.repository.AuthAccountRepository;
import com.pair.domain.monitoring.dto.MonitoringResponse;
import com.pair.domain.monitoring.dto.MonitoringResponse.Health;
import com.pair.domain.monitoring.dto.MonitoringResponse.Health.Level;
import com.pair.domain.notification.service.NotificationService;

import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;

/**
 * 서버 상태가 나빠지면 관리자에게 콘솔 앱 알림(종 아이콘)을 보낸다. Slack 경보와는 따로 동작한다.
 * 한 번 스쳐 가는 값에 알리지 않도록 두 번 연속(약 1분) 나쁠 때만 알리고,
 * 같은 항목·같은 단계는 한 시간에 한 번만 알린다(알림의 중복 방지 키에 시간 단위를 넣는다).
 */
@Service
@Slf4j
public class MonitoringAlertService {

    static final String TYPE = "SERVER_ALERT";
    static final String LINK = "/console/monitoring";
    /** 이 횟수만큼 연속으로 나쁠 때 알린다 */
    static final int CONSECUTIVE_BAD = 2;
    private static final DateTimeFormatter HOUR = DateTimeFormatter.ofPattern("yyyyMMddHH");
    private static final ZoneId KST = ZoneId.of("Asia/Seoul");

    private final MonitoringService monitoring;
    private final AuthAccountRepository accounts;
    private final NotificationService notifications;
    private final Clock clock;

    /** 항목별로 지금까지 연속으로 나빴던 횟수 */
    private final Map<String, Integer> badStreak = new HashMap<>();

    public MonitoringAlertService(MonitoringService monitoring, AuthAccountRepository accounts, NotificationService notifications, Clock clock) {
        this.monitoring = monitoring;
        this.accounts = accounts;
        this.notifications = notifications;
        this.clock = clock;
    }

    @Scheduled(fixedDelay = 30_000, initialDelay = 90_000)
    @SchedulerLock(name = "monitoringAlertCheck", lockAtMostFor = "PT2M", lockAtLeastFor = "PT25S")
    void checkOnScheduler() {
        try {
            check();
        } catch (RuntimeException e) {
            log.warn("서버 상태 알림 확인 실패: {}", e.getMessage());
        }
    }

    /** @return 새로 만든 알림 수(사용자별) */
    synchronized int check() {
        MonitoringResponse snapshot = monitoring.snapshot();
        return notifyBad(snapshot.health());
    }

    synchronized int notifyBad(List<Health> health) {
        int created = 0;
        Set<String> seen = new java.util.HashSet<>();
        for (Health h : health) {
            seen.add(h.label());
            if (h.level() == Level.OK) {
                badStreak.remove(h.label());
                continue;
            }
            int streak = badStreak.merge(h.label(), 1, Integer::sum);
            if (streak < CONSECUTIVE_BAD) continue;
            created += send(h);
        }
        badStreak.keySet().retainAll(seen);
        return created;
    }

    private int send(Health h) {
        List<Long> admins = accounts.findActiveAdminIds();
        String hour = HOUR.format(clock.instant().atZone(KST));
        String stage = h.level() == Level.ALERT ? "확인 필요" : "주의";
        String title = "서버 " + stage + ": " + h.label();
        String key = "server-alert:" + h.label() + ":" + h.level() + ":" + hour;
        return notifications.createForUsers(admins, TYPE, title, h.detail(), LINK, key);
    }
}
