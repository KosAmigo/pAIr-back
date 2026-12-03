package com.pair.domain.task;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.pair.domain.task.service.TaskExposureService;
import com.pair.domain.task.service.TaskExposureService.Level;
import com.pair.global.config.ExamProperties;

class TaskExposureTest {

    private final TaskExposureService service = new TaskExposureService(null, null, ExamProperties.defaults());

    @Test
    @DisplayName("기본 기준(3, 5): 2는 LOW, 3은 WARN, 4는 WARN, 5는 HIGH")
    void levelBoundaries() {
        assertThat(service.levelOf(0)).isEqualTo(Level.LOW);
        assertThat(service.levelOf(2)).isEqualTo(Level.LOW);
        assertThat(service.levelOf(3)).isEqualTo(Level.WARN);
        assertThat(service.levelOf(4)).isEqualTo(Level.WARN);
        assertThat(service.levelOf(5)).isEqualTo(Level.HIGH);
        assertThat(service.levelOf(12)).isEqualTo(Level.HIGH);
    }

    @Test
    @DisplayName("설정으로 기준을 바꾸면 따라간다. 이상한 값은 기본값으로 돌아간다")
    void thresholdsFromSettings() {
        var custom = new TaskExposureService(null, null,
                new ExamProperties(null, null, 0, 0, 0, 0, false, new ExamProperties.TaskExposure(2, 4, null)));
        assertThat(custom.levelOf(1)).isEqualTo(Level.LOW);
        assertThat(custom.levelOf(2)).isEqualTo(Level.WARN);
        assertThat(custom.levelOf(4)).isEqualTo(Level.HIGH);
        assertThat(ExamProperties.defaults().taskExposure()).isEqualTo(new ExamProperties.TaskExposure(3, 5, null));
        assertThat(new ExamProperties.TaskExposure(-1, 1, null)).isEqualTo(new ExamProperties.TaskExposure(3, 5, null));
    }

    @Test
    @DisplayName("자동 교체 기본값: 켜짐, 목표 5, 하루 6개, 새벽 4시 30분")
    void autoDefaults() {
        var auto = ExamProperties.defaults().taskExposure().auto();
        assertThat(auto.enabled()).isTrue();
        assertThat(auto.cron()).isEqualTo("0 30 4 * * *");
        assertThat(auto.poolTarget()).isEqualTo(5);
        assertThat(auto.dailyGenerateCap()).isEqualTo(6);
        assertThat(auto.systemAdminId()).isZero();
    }
}
