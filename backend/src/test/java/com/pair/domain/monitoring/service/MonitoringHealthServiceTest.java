package com.pair.domain.monitoring.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.pair.domain.monitoring.dto.MonitoringResponse.AutoSubmit;
import com.pair.domain.monitoring.dto.MonitoringResponse.Current;
import com.pair.domain.monitoring.dto.MonitoringResponse.Exam;
import com.pair.domain.monitoring.dto.MonitoringResponse.Frames;
import com.pair.domain.monitoring.dto.MonitoringResponse.Health;
import com.pair.domain.monitoring.dto.MonitoringResponse.Health.Level;
import com.pair.domain.monitoring.dto.MonitoringResponse.Live;
import com.pair.domain.monitoring.dto.MonitoringResponse.Vision;

/** 서버 현황 상태 판단: 경계값, 값이 없는 지표 건너뛰기, 누적 값이 한 번의 나쁜 순간으로 계속 이상이 되지 않는지 */
class MonitoringHealthServiceTest {

    static final Live NO_LIVE = new Live(0, 0);

    Current current(double heapUsed, double cpu, int dbPending, Integer grading, Boolean queueUp) {
        return new Current(heapUsed, 1000, cpu, 2, dbPending, 10, grading, 0, queueUp);
    }

    Exam exam(Vision vision, AutoSubmit auto, Frames frames) {
        return new Exam(vision, auto, frames);
    }

    static final AutoSubmit QUIET = new AutoSubmit(0, 0, 0, 0, 0, 0);
    static final Frames CLEAN = new Frames(1000, 0, 0, 0, 1, 2);
    static final Vision READY = new Vision("READY", "RTX", 10, 0.1, 0);

    Level level(List<Health> items, String label) {
        return items.stream().filter(h -> h.label().equals(label)).findFirst().orElseThrow().level();
    }

    boolean has(List<Health> items, String label) {
        return items.stream().anyMatch(h -> h.label().equals(label));
    }

    @Test
    @DisplayName("모두 여유 있으면 전부 OK")
    void allOk() {
        var items = MonitoringHealthService.evaluate(current(200, 10, 0, 3, true), exam(READY, QUIET, CLEAN), NO_LIVE);
        assertThat(items).extracting(Health::level).containsOnly(Level.OK);
    }

    @Test
    @DisplayName("힙·CPU 85%는 주의, 84%는 정상 (경계값)")
    void heapAndCpuBoundary() {
        assertThat(level(MonitoringHealthService.evaluate(current(850, 10, 0, 0, true), null, NO_LIVE), "메모리")).isEqualTo(Level.WARN);
        assertThat(level(MonitoringHealthService.evaluate(current(840, 10, 0, 0, true), null, NO_LIVE), "메모리")).isEqualTo(Level.OK);
        assertThat(level(MonitoringHealthService.evaluate(current(100, 85, 0, 0, true), null, NO_LIVE), "CPU")).isEqualTo(Level.WARN);
        assertThat(level(MonitoringHealthService.evaluate(current(100, 84, 0, 0, true), null, NO_LIVE), "CPU")).isEqualTo(Level.OK);
    }

    @Test
    @DisplayName("DB 연결 대기, 채점 대기 21건은 주의, 20건은 정상, 채점 큐 끊김은 ALERT")
    void dbAndGrading() {
        assertThat(level(MonitoringHealthService.evaluate(current(100, 1, 1, 0, true), null, NO_LIVE), "DB 연결")).isEqualTo(Level.WARN);
        assertThat(level(MonitoringHealthService.evaluate(current(100, 1, 0, 21, true), null, NO_LIVE), "채점 대기")).isEqualTo(Level.WARN);
        assertThat(level(MonitoringHealthService.evaluate(current(100, 1, 0, 20, true), null, NO_LIVE), "채점 대기")).isEqualTo(Level.OK);
        assertThat(level(MonitoringHealthService.evaluate(current(100, 1, 0, 0, false), null, NO_LIVE), "채점 큐")).isEqualTo(Level.ALERT);
    }

    @Test
    @DisplayName("지표가 없는 항목(채점 큐 꺼짐, 추론 서버 상태 못 읽음)은 건너뛴다")
    void missingMetricsAreSkipped() {
        var items = MonitoringHealthService.evaluate(current(100, 1, 0, null, null), exam(null, QUIET, CLEAN), NO_LIVE);
        assertThat(has(items, "채점 대기")).isFalse();
        assertThat(has(items, "채점 큐")).isFalse();
        assertThat(has(items, "추론 서버")).isFalse();
        assertThat(has(items, "자동 제출")).isTrue();
    }

    @Test
    @DisplayName("추론 서버: 서버 추론 회차가 진행 중인데 준비됨이 아니면 ALERT, 회차가 없으면 꺼져도 OK, 오류는 항상 ALERT")
    void visionServer() {
        var off = new Vision("OFF", null, 0, null, 0);
        var cur = current(100, 1, 0, 0, true);
        assertThat(level(MonitoringHealthService.evaluate(cur, exam(off, QUIET, CLEAN), new Live(1, 1)), "추론 서버")).isEqualTo(Level.ALERT);
        assertThat(level(MonitoringHealthService.evaluate(cur, exam(off, QUIET, CLEAN), NO_LIVE), "추론 서버")).isEqualTo(Level.OK);
        assertThat(level(MonitoringHealthService.evaluate(cur, exam(new Vision("ERROR", null, 0, null, 0), QUIET, CLEAN), NO_LIVE), "추론 서버"))
                .isEqualTo(Level.ALERT);
        assertThat(level(MonitoringHealthService.evaluate(cur, exam(READY, QUIET, CLEAN), new Live(1, 1)), "추론 서버")).isEqualTo(Level.OK);
    }

    @Test
    @DisplayName("자동 제출: 재시도 중인 회차만 주의, 누적 실패 건수만 있으면 계속 OK")
    void autoSubmit() {
        var cur = current(100, 1, 0, 0, true);
        var retrying = new AutoSubmit(1, 5, 2, 1, 0, 0);
        var pastFailure = new AutoSubmit(3, 20, 2, 0, 0, 0);
        assertThat(level(MonitoringHealthService.evaluate(cur, exam(READY, retrying, CLEAN), NO_LIVE), "자동 제출")).isEqualTo(Level.WARN);
        assertThat(level(MonitoringHealthService.evaluate(cur, exam(READY, pastFailure, CLEAN), NO_LIVE), "자동 제출")).isEqualTo(Level.OK);
    }

    @Test
    @DisplayName("감독 사진: 표본 100장 미만은 정상, 100장 이상에서 버림+실패가 5% 넘으면 주의")
    void frames() {
        var cur = current(100, 1, 0, 0, true);
        var small = new Frames(5, 5, 5, 33.3, 1, 1);
        var bad = new Frames(90, 0, 10, 10.0, 1, 1);
        var edge = new Frames(95, 0, 5, 5.0, 1, 1);
        assertThat(level(MonitoringHealthService.evaluate(cur, exam(READY, QUIET, small), NO_LIVE), "감독 사진")).isEqualTo(Level.OK);
        assertThat(level(MonitoringHealthService.evaluate(cur, exam(READY, QUIET, bad), NO_LIVE), "감독 사진")).isEqualTo(Level.WARN);
        assertThat(level(MonitoringHealthService.evaluate(cur, exam(READY, QUIET, edge), NO_LIVE), "감독 사진")).isEqualTo(Level.OK);
        assertThat(level(MonitoringHealthService.evaluate(cur, exam(READY, QUIET, new Frames(0, 0, 0, 0, 0, 0)), NO_LIVE), "감독 사진")).isEqualTo(Level.OK);
    }
}
