package com.pair.domain.monitoring.service;

import java.util.ArrayList;
import java.util.List;

import com.pair.domain.monitoring.dto.MonitoringResponse.Current;
import com.pair.domain.monitoring.dto.MonitoringResponse.Exam;
import com.pair.domain.monitoring.dto.MonitoringResponse.Frames;
import com.pair.domain.monitoring.dto.MonitoringResponse.Health;
import com.pair.domain.monitoring.dto.MonitoringResponse.Health.Level;
import com.pair.domain.monitoring.dto.MonitoringResponse.Live;
import com.pair.domain.monitoring.dto.MonitoringResponse.Vision;

/**
 * 서버 현황의 "지금 괜찮은가" 판단 기준을 한 곳에 둔다. 콘솔 화면의 상태 카드와 관리자 앱 알림이 같은 결과를 쓴다.
 * 누적 값(자동 제출 실패, 사진 실패)은 한 번만 나빠도 서버를 껐다 켤 때까지 남으므로, 지금 진행 중인 문제(재시도 중 회차)와
 * 표본이 충분한 비율만 이상으로 본다.
 */
public final class MonitoringHealthService {

    /** 채점 대기가 이 건수를 넘으면 주의 (운영 경고 GradingBacklog 와 같은 기준) */
    static final int GRADING_PENDING_WARN = 20;
    static final double HEAP_WARN_PERCENT = 85;
    static final double CPU_WARN_PERCENT = 85;
    /** 감독 사진을 버리거나 못 넘긴 비율이 이 값(%)을 넘으면 주의. 부하 측정에서 0% 였다 */
    static final double FRAMES_BAD_PERCENT = 5;
    /** 비율을 믿으려면 최소 이 만큼의 사진이 지나가야 한다 */
    static final long FRAMES_MIN_SAMPLE = 100;

    private MonitoringHealthService() {}

    public static List<Health> evaluate(Current c, Exam exam, Live live) {
        List<Health> items = new ArrayList<>();
        double heap = c.heapMaxMb() > 0 ? Math.min(100, c.heapUsedMb() * 100 / c.heapMaxMb()) : 0;
        items.add(new Health("메모리", heap >= HEAP_WARN_PERCENT ? Level.WARN : Level.OK, "힙 " + Math.round(heap) + "% 사용"));
        items.add(new Health("CPU", c.cpuPercent() >= CPU_WARN_PERCENT ? Level.WARN : Level.OK, Math.round(c.cpuPercent()) + "% 사용"));
        items.add(new Health("DB 연결", c.dbPending() > 0 ? Level.WARN : Level.OK,
                c.dbPending() > 0 ? c.dbPending() + "건 연결을 기다림" : c.dbActive() + "/" + c.dbMax() + " 사용"));
        if (c.gradingPending() != null) {
            items.add(new Health("채점 대기", c.gradingPending() > GRADING_PENDING_WARN ? Level.WARN : Level.OK, c.gradingPending() + "건"));
        }
        if (c.scoringQueueUp() != null) {
            items.add(new Health("채점 큐", c.scoringQueueUp() ? Level.OK : Level.ALERT, c.scoringQueueUp() ? "연결됨" : "연결 끊김"));
        }
        if (exam != null) addExam(items, exam, live);
        return items;
    }

    private static void addExam(List<Health> items, Exam exam, Live live) {
        Vision v = exam.vision();
        if (v != null) {
            boolean needed = live != null && live.serverVisionSessions() > 0;
            boolean bad = "ERROR".equals(v.state()) || (needed && !"READY".equals(v.state()));
            items.add(new Health("추론 서버", bad ? Level.ALERT : Level.OK, visionLabel(v.state())));
        }
        var a = exam.autoSubmit();
        boolean retrying = a.retryingSessions() > 0;
        items.add(new Health("자동 제출", retrying ? Level.WARN : Level.OK,
                retrying ? a.retryingSessions() + "개 회차 재시도 중" : a.failed() > 0 ? "이상 없음 (누적 실패 " + a.failed() + "건)" : "이상 없음"));
        items.add(framesHealth(exam.frames()));
    }

    private static Health framesHealth(Frames f) {
        long all = f.sent() + f.failed() + f.dropped();
        if (all == 0) return new Health("감독 사진", Level.OK, "아직 없음");
        double bad = (f.dropped() + f.failed()) * 100.0 / all;
        boolean warn = all >= FRAMES_MIN_SAMPLE && bad > FRAMES_BAD_PERCENT;
        return new Health("감독 사진", warn ? Level.WARN : Level.OK, "버림 " + f.droppedPercent() + "%" + (f.failed() > 0 ? ", 실패 " + f.failed() + "장" : ""));
    }

    static String visionLabel(String state) {
        return switch (state) {
            case "OFF" -> "꺼짐";
            case "STARTING" -> "켜는 중";
            case "READY" -> "준비됨";
            case "STOPPING" -> "끄는 중";
            case "ERROR" -> "오류";
            default -> state;
        };
    }
}
