package com.pair.domain.taskgen.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 생성 기준 연도는 코드에 박힌 값이 아니라 주입된 Clock 의 해여야 한다 */
class GenYearServiceTest {

    @AfterEach
    void restore() {
        GenYearService.use(Clock.systemUTC());
    }

    private static void pin(String instant) {
        GenYearService.use(Clock.fixed(Instant.parse(instant), ZoneOffset.UTC));
    }

    @Test
    @DisplayName("연도 없는 월일은 Clock 의 해로 채운다")
    void monthDayUsesClockYear() {
        pin("2031-05-10T00:00:00Z");
        assertThat(DocDateFixService.dates("납기는 9월 5일입니다")).containsExactly("2031-09-05");
    }

    @Test
    @DisplayName("해가 바뀌면 업무 자료 경로와 프롬프트 연도도 따라간다")
    void artifactNamesFollowClock() {
        pin("2033-01-01T00:00:00Z");
        List<String> before = ArtifactService.forcedKinds; // 다른 테스트가 형태를 고정해 두면 이름을 정하지 않는다
        ArtifactService.forcedKinds = null;
        try {
            ArtifactService.Names names = ArtifactService.pickNames(List.of(ArtifactService.LOG, ArtifactService.DATA_CSV), new Random(7));
            assertThat(names.paths().values()).anyMatch(p -> p.contains("2033-"));
            assertThat(names.paths().values()).noneMatch(p -> p.contains("2026"));
        } finally {
            ArtifactService.forcedKinds = before;
        }
    }
}
