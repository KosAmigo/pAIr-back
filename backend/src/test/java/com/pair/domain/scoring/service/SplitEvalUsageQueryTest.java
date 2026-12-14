package com.pair.domain.scoring.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

/**
 * 갈림 조사 에이전트 평가가 실제로 쓴 토큰을 agent_runs 에서 읽기만 해서 합친다(모델 호출 없음, DB 읽기 전용).
 * 환경 변수: PAIR_SPLIT_EVAL_USAGE_SINCE(시작 시각, ISO 예 2026-12-11T04:40:00Z), PAIR_SPLIT_EVAL_USAGE_UNTIL(끝, 선택)
 */
@SpringBootTest(properties = {"spring.main.lazy-initialization=true", "pair.scoring.recovery-enabled=false"})
@EnabledIfEnvironmentVariable(named = "PAIR_SPLIT_EVAL_USAGE_SINCE", matches = ".+")
@Tag("slow")
class SplitEvalUsageQueryTest {

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("spring.ai.openai.api-key", () -> "${OPENAI_API_KEY:}");
        r.add("spring.ai.anthropic.api-key", () -> "${ANTHROPIC_API_KEY:}");
    }

    @MockitoBean JavaMailSender mail;
    @Autowired JdbcTemplate jdbc;

    @Test
    @DisplayName("기간 안 judge-split 에이전트 실행의 토큰 합계(일반 입력, 캐시 읽기, 캐시 쓰기, 출력)")
    void usage() {
        Instant since = Instant.parse(System.getenv("PAIR_SPLIT_EVAL_USAGE_SINCE"));
        String untilText = System.getenv("PAIR_SPLIT_EVAL_USAGE_UNTIL");
        Instant until = untilText == null || untilText.isBlank() ? Instant.now() : Instant.parse(untilText);
        Map<String, Object> row = jdbc.queryForMap("""
                select count(*) as runs, coalesce(sum(input_tokens),0) as inp, coalesce(sum(cached_input_tokens),0) as cache_read,
                       coalesce(sum(cache_write_input_tokens),0) as cache_write, coalesce(sum(output_tokens),0) as outp
                from agent_runs where agent_name = 'judge-split' and started_at >= ? and started_at < ?
                """, Timestamp.from(since), Timestamp.from(until));
        long inp = ((Number) row.get("inp")).longValue();
        long read = ((Number) row.get("cache_read")).longValue();
        long write = ((Number) row.get("cache_write")).longValue();
        long out = ((Number) row.get("outp")).longValue();
        double usd = SplitAgentEvalLiveTest.cost(2.0, 10.0, inp, out, read, write);
        System.out.println("USAGE runs=" + row.get("runs") + " input=" + inp + " cacheRead=" + read + " cacheWrite=" + write + " output=" + out + " usd=" + String.format("%.2f", usd));
        assertThat(row).isNotEmpty();
    }
}
