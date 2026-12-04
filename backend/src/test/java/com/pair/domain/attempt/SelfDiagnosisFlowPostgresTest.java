package com.pair.domain.attempt;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.stream.IntStream;

import org.awaitility.Awaitility;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import com.fasterxml.jackson.databind.JsonNode;
import com.pair.domain.auth.AuthTestSupport;
import com.pair.domain.auth.service.AuthService;
import com.pair.infra.ai.FakeAiTestConfig;

/**
 * 자가진단 응시 한 번을 실제 서버(HTTP) + 실제 PostgreSQL(Flyway 전체 적용) + 가짜 AI 로 처음부터 리포트까지 돌린다.
 * 시작 → AI 대화 3번 → 제출 → 후속 질문 생성과 답 → 가산식 채점(check_results, judge_verdicts 저장) → 리포트 조회.
 * H2 와 가짜 응답만 쓰는 기존 테스트가 못 잡던, 운영 스키마에서만 터지는 저장 오류(예: check_results.status CHECK, V63)를 잡는다.
 * 과제는 Flyway(V3, V9)가 넣는 비개발 자가진단 과제 pricing-plan 을 쓴다(코드 실행 샌드박스가 필요 없다).
 * PAIR_E2E_PG_URL 이 있을 때만 돌고(CI 는 서비스 컨테이너가 채운다), 빈 DB 에 마이그레이션을 새로 적용한다.
 *   docker run -d -p 55432:5432 -e POSTGRES_PASSWORD=verify -e POSTGRES_DB=pair pgvector/pgvector:pg16
 *   PAIR_E2E_PG_URL=jdbc:postgresql://localhost:55432/pair PAIR_E2E_PG_PASSWORD=verify sh gradlew test --tests '*SelfDiagnosisFlowPostgresTest'
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(FakeAiTestConfig.class)
@EnabledIfEnvironmentVariable(named = "PAIR_E2E_PG_URL", matches = ".+")
@Tag("slow")
class SelfDiagnosisFlowPostgresTest {

    private static final String TASK_CODE = "pricing-plan";

    @TempDir
    static Path dataDir;

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("pair.data-dir", () -> dataDir.toString());
        r.add("spring.datasource.url", () -> System.getenv("PAIR_E2E_PG_URL"));
        r.add("spring.datasource.username", () -> System.getenv().getOrDefault("PAIR_E2E_PG_USER", "postgres"));
        r.add("spring.datasource.password", () -> System.getenv("PAIR_E2E_PG_PASSWORD"));
        r.add("pair.exam.scheduler-enabled", () -> "false");
        r.add("pair.scoring.recovery-enabled", () -> "false");
        r.add("pair.report-summary.enabled", () -> "false");
        r.add("pair.auth.jwt.secret", () -> "dGVzdC1vbmx5LXNpZ25pbmcta2V5LTMyaXRlbXMtbG9uZw==");
        r.add("pair.auth.withdrawn-email.secret", () -> "dGVzdC1vbmx5LXNpZ25pbmcta2V5LTMyaXRlbXMtbG9uZw==");
        r.add("spring.ai.openai.api-key", () -> "");
        r.add("spring.ai.anthropic.api-key", () -> "");
    }

    @Autowired TestRestTemplate rest;
    @Autowired AuthService auth;
    @Autowired JdbcTemplate jdbc;
    @MockitoBean JavaMailSender mail;

    @Test
    void 자가진단_응시가_시작부터_리포트까지_운영_스키마에서_끝난다() {
        String token = AuthTestSupport.signup(auth, mail, "응시자", UUID.randomUUID() + "@pair.test").token();

        String id = String.valueOf(call(HttpMethod.POST, "/api/attempts", token, Map.of("taskId", TASK_CODE)).path("attemptId").asLong());
        assertThat(id).isNotEqualTo("0");

        for (int i = 1; i <= 3; i++) {
            JsonNode turns = call(HttpMethod.POST, "/api/attempts/" + id + "/chat", token, Map.of("message", "요금제 출시 근거를 정리해 주세요 " + i));
            assertThat(turns).hasSize(2);
        }

        call(HttpMethod.POST, "/api/attempts/" + id + "/submit", token, null);

        // 후속 질문은 비동기로 만든다. 가짜 모델의 질문 2개와 고정 질문이 합쳐져 저장된다
        JsonNode followUps = Awaitility.await().atMost(Duration.ofSeconds(30)).pollInterval(Duration.ofMillis(300))
                .until(() -> call(HttpMethod.GET, "/api/attempts/" + id, token, null).path("attempt").path("followUpQuestions"),
                        q -> q.isArray() && q.size() >= 3);
        assertThat(followUps).hasSizeGreaterThanOrEqualTo(3);
        call(HttpMethod.POST, "/api/attempts/" + id + "/followups", token,
                Map.of("answers", IntStream.range(0, followUps.size()).mapToObj(i -> "답변 " + (i + 1)).toList()));

        JsonNode report = Awaitility.await().atMost(Duration.ofSeconds(60)).pollInterval(Duration.ofMillis(500))
                .until(() -> call(HttpMethod.GET, "/api/attempts/" + id + "/report", token, null),
                        r -> !"SCORING".equals(r.path("status").asText()) && !"FOLLOWUP".equals(r.path("status").asText()));

        assertThat(report.path("status").asText()).as("채점 상태(오류: %s)", report.path("error").asText()).isEqualTo("DONE");
        JsonNode body = report.path("report");
        assertThat(body.path("scheme").asText()).isEqualTo("additive");
        assertThat(body.path("total").isNumber()).isTrue();
        assertThat(body.path("items")).isNotEmpty();

        // 저장 경로: 채점 한 건이 DONE 이고 체크 결과와 판정이 DB 에 남는다
        Long scoringId = jdbc.queryForObject("SELECT max(scoring_id) FROM scorings WHERE attempt_id = ?", Long.class, Long.parseLong(id));
        assertThat(jdbc.queryForObject("SELECT status FROM scorings WHERE scoring_id = ?", String.class, scoringId)).isEqualTo("DONE");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM check_results WHERE scoring_id = ?", Integer.class, scoringId)).isPositive();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM judge_verdicts WHERE result_id IN (SELECT result_id FROM check_results WHERE scoring_id = ?)",
                Integer.class, scoringId)).isPositive();
    }

    private JsonNode call(HttpMethod method, String path, String token, Object body) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(token);
        ResponseEntity<JsonNode> res = rest.exchange(path, method, new HttpEntity<>(body, headers), JsonNode.class);
        assertThat(res.getStatusCode()).as("%s %s -> %s", method, path, res.getBody()).isEqualTo(HttpStatus.OK);
        return res.getBody();
    }
}
