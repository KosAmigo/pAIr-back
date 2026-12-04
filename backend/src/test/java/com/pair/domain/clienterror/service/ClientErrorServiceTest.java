package com.pair.domain.clienterror.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

import com.pair.domain.attempt.service.RunRateLimitServiceTest;
import com.pair.domain.clienterror.dto.ClientErrorRequest;
import com.pair.global.error.TooManyRequestsException;
import com.pair.global.security.RateCounter;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

/** 프런트 오류 수집: 받은 값을 로그에 넣기 전에 정리하는지, 분당 횟수를 제한하는지, 지표 라벨이 정해진 값만 쓰는지 */
class ClientErrorServiceTest {

    private final RunRateLimitServiceTest.MutableClock clock = new RunRateLimitServiceTest.MutableClock();
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private final ClientErrorService service = new ClientErrorService(RateCounter.memory(clock), meters);

    private static ClientErrorRequest error(String kind) {
        return new ClientErrorRequest(kind, "boom", "Error: boom\n    at a (x.js:1:1)", "/exam/1", "/assets/index-abc.js", "Chrome/130");
    }

    @Test
    void countsByKindAndFoldsUnknownKindsIntoOther() {
        service.report(error("error"), "10.0.0.1");
        service.report(error("react"), "10.0.0.1");
        service.report(error("<script>x</script>"), "10.0.0.1");

        assertThat(meters.get("pair_client_errors_total").tag("kind", "error").counter().count()).isEqualTo(1);
        assertThat(meters.get("pair_client_errors_total").tag("kind", "react").counter().count()).isEqualTo(1);
        // 마음대로 보낸 값이 지표 라벨 종류를 늘리지 못한다
        assertThat(meters.get("pair_client_errors_total").tag("kind", "other").counter().count()).isEqualTo(1);
        assertThat(meters.find("pair_client_errors_total").counters()).hasSize(3);
    }

    @Test
    void limitsEachIpPerMinuteAndLetsOthersThrough() {
        for (int i = 0; i < 30; i++) service.report(error("error"), "10.0.0.1");
        assertThatThrownBy(() -> service.report(error("error"), "10.0.0.1")).isInstanceOf(TooManyRequestsException.class);
        // 다른 IP 는 영향이 없다
        service.report(error("error"), "10.0.0.2");
        // 막힌 요청은 세지 않는다: 지표에도 31번째가 없다
        assertThat(meters.get("pair_client_errors_total").tag("kind", "error").counter().count()).isEqualTo(31);

        clock.advance(java.time.Duration.ofSeconds(61));
        service.report(error("error"), "10.0.0.1");
    }

    @Test
    void pathDropsHostQueryAndFragment() {
        // 초대 토큰·응시 링크의 비밀이 주소 뒤에 붙을 수 있다
        assertThat(ClientErrorService.path("https://kosamigo.duckdns.org/entry?invite=SECRET#x")).isEqualTo("/entry");
        assertThat(ClientErrorService.path("/exam/9?token=SECRET")).isEqualTo("/exam/9");
        assertThat(ClientErrorService.path("https://kosamigo.duckdns.org")).isEqualTo("/");
        assertThat(ClientErrorService.path(null)).isEqualTo("-");
        assertThat(ClientErrorService.path("   ")).isEqualTo("-");
    }

    @Test
    void oneLineRemovesLineBreaksSoLogsCannotBeForged() {
        String forged = "boom\n2026-12-04 ERROR 가짜 로그 줄\r\n\tcontinued";
        String clean = ClientErrorService.oneLine(forged, 300);
        assertThat(clean).doesNotContain("\n", "\r", "\t");
        assertThat(clean).contains("boom").contains("가짜 로그 줄");
        assertThat(ClientErrorService.oneLine("x".repeat(400), 300)).hasSize(301).endsWith("…");
        assertThat(ClientErrorService.oneLine(null, 10)).isEqualTo("-");
    }

    @Test
    void stackKeepsOnlyTheFirstLinesOnOneLine() {
        String stack = "Error: a\n at 1\n at 2\n at 3\n at 4\n at 5\n at 6\n at 7\n at 8";
        String out = ClientErrorService.firstLines(stack, 6);
        assertThat(out).doesNotContain("\n").contains("Error: a | at 1").endsWith("| …").doesNotContain("at 7");
        assertThat(ClientErrorService.firstLines(null, 6)).isEqualTo("-");
    }
}
