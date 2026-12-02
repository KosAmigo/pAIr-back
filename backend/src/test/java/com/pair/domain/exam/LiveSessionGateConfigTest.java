package com.pair.domain.exam;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;

import com.pair.domain.exam.service.LiveSessionGateService;
import com.pair.global.config.ExamIntegrationTest;

/** 배포 스크립트가 읽는 /actuator/livesessions: 관리 포트에 열려 있고, 쿼리가 운영과 같은 엔티티로 돈다 (H2) */
class LiveSessionGateConfigTest extends ExamIntegrationTest {

    @Autowired LiveSessionGateService gate;
    @Autowired Environment env;

    @Test
    void endpointIsExposedAndQueriesRun() {
        assertThat(env.getProperty("management.endpoints.web.exposure.include")).contains("livesessions");
        // 다른 테스트가 만든 회차가 있을 수 있어 값은 보지 않고, 쿼리가 오류 없이 도는지와 일관성만 본다
        LiveSessionGateService.Gate g = gate.gate(10);
        assertThat(g.serverVision()).isLessThanOrEqualTo(g.live());
        assertThat(g.blocked()).isEqualTo(g.live() > 0 || g.startingSoon() > 0);
    }
}
