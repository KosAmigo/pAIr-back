package com.pair.infra.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.client.MockClientHttpRequest;
import org.springframework.mock.http.client.MockClientHttpResponse;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pair.domain.taskgen.dto.ReviewResultDto;

class CacheTtlPolicyTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    private static CacheTtlPolicy policy() {
        return new CacheTtlPolicy(Map.of("blueprint", "1h", "review", "5m", "code", "none", "filler-review", "none", "direct-blueprint", "1h",
                "agent", "5m", "agent-judge-split", "1h", "translate", "none"));
    }

    @Test
    @DisplayName("배치: 단계 설정이 있으면 그 값, 없으면 전역값(1h 면 1h, 아니면 5m). 이름은 대소문자와 _ 를 가리지 않는다")
    void batchUsesStageThenGlobal() {
        var p = policy();

        assertThat(p.batch("BLUEPRINT", "5m")).isEqualTo("1h");
        assertThat(p.batch("CODE", "1h")).isEqualTo("none");
        assertThat(p.batch("FILLER_REVIEW", "1h")).isEqualTo("none");
        assertThat(p.batch("WRITING", "1h")).isEqualTo("1h");
        assertThat(p.batch("WRITING", "5m")).isEqualTo("5m");
        assertThat(p.batch(null, "1h")).isEqualTo("1h");
        assertThat(CacheTtlPolicy.LEGACY.batch("REVIEW", "1h")).isEqualTo("1h");
    }

    @Test
    @DisplayName("바로 호출: 설정 없으면 5m(예전 동작), 단계의 1h 는 5m 으로 낮추고, direct- 로 따로 정하면 그 값, 에이전트는 1h 도 그대로")
    void directDowngradesStageHourButNotExplicit() {
        var p = policy();

        assertThat(CacheTtlPolicy.LEGACY.direct("REVIEW")).isEqualTo("5m");
        assertThat(p.direct(null)).isEqualTo("5m");
        assertThat(p.direct("WRITING")).isEqualTo("5m");
        assertThat(p.direct("CODE")).isEqualTo("none");
        assertThat(p.direct("REVIEW")).isEqualTo("5m");
        assertThat(p.direct("BLUEPRINT")).as("direct-blueprint 가 이긴다").isEqualTo("1h");
        assertThat(p.direct("agent-judge-split")).isEqualTo("1h");
        assertThat(p.direct("agent-report-qa")).as("에이전트 이름이 없으면 agent").isEqualTo("5m");
    }

    @Test
    @DisplayName("none, 5m, 1h 말고는 서버를 시작할 때 거부한다")
    void rejectsUnknownValue() {
        assertThatThrownBy(() -> new CacheTtlPolicy(Map.of("review", "2h"))).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("review");
    }

    @Test
    @DisplayName("배치 요청 본문: 단계 설정에 따라 cache_control ttl 이 1h, 없음(5m), 표시 없음(none)으로 나가고 설정이 없으면 전역값을 쓴다")
    void batchBodyFollowsStageSetting() {
        var client = new BatchClient(null, null, JSON);
        client.useCacheTtlPolicy(policy());

        JsonNode hour = body(client, "BLUEPRINT");
        JsonNode five = body(client, "REVIEW");
        JsonNode none = body(client, "CODE");
        JsonNode unset = body(client, "WRITING");

        assertThat(hour.path("system").path(0).path("cache_control").path("ttl").asText()).isEqualTo("1h");
        assertThat(five.path("system").path(0).path("cache_control").path("type").asText()).isEqualTo("ephemeral");
        assertThat(five.path("system").path(0).path("cache_control").has("ttl")).isFalse();
        assertThat(none.path("system").isTextual()).as("none 이면 cache_control 이 없는 일반 system 글").isTrue();
        assertThat(none.toString()).doesNotContain("cache_control");
        assertThat(unset.path("system").path(0).path("cache_control").has("ttl")).as("전역값이 5m 이므로 ttl 없음").isFalse();
    }

    @Test
    @DisplayName("배치 요청 본문: 단계를 안 넘기면(예전 호출) 전역값 그대로")
    void batchBodyWithoutStageKeepsGlobal() {
        var client = new BatchClient(null, null, JSON);
        client.useCacheTtlPolicy(policy());
        org.springframework.test.util.ReflectionTestUtils.setField(client, "cacheTtl", "1h");

        JsonNode b = client.generateReq("c", "claude-sonnet-5-5", "SYS", "USER", ReviewResultDto.class, 16000, "medium", "job-1").body();

        assertThat(b.path("system").path(0).path("cache_control").path("ttl").asText()).isEqualTo("1h");
    }

    private static JsonNode body(BatchClient client, String stage) {
        return client.generateReq("c", "claude-sonnet-5-5", "SYS", "USER", ReviewResultDto.class, 16000, "medium", "job-1", stage).body();
    }

    // ---- 바로 호출과 에이전트 루프: 실제 요청 본문 ----

    private static JsonNode intercepted(CacheTtlPolicy policy, String scope) throws Exception {
        var req = new MockClientHttpRequest(HttpMethod.POST, URI.create("https://api.anthropic.com/v1/messages"));
        String body = "{\"model\":\"claude-sonnet-5-5\",\"max_tokens\":100,\"system\":[{\"type\":\"text\",\"text\":\"S\",\"cache_control\":{\"type\":\"ephemeral\",\"ttl\":\"1h\"}}],"
                + "\"tools\":[{\"name\":\"t\",\"description\":\"d\",\"input_schema\":{\"type\":\"object\"},\"cache_control\":{\"type\":\"ephemeral\"}}],"
                + "\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}";
        AtomicReference<byte[]> sent = new AtomicReference<>();
        Runnable send = () -> {
            try (var res = new AnthropicEffortInterceptor("medium", policy).intercept(req, body.getBytes(StandardCharsets.UTF_8), (r, b) -> {
                sent.set(b);
                return new MockClientHttpResponse(new byte[0], HttpStatus.OK);
            })) {
                res.getStatusCode();
            } catch (java.io.IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        };
        if (scope == null) send.run();
        else CacheScope.with(scope, () -> {
            send.run();
            return null;
        });
        return JSON.readTree(sent.get());
    }

    @Test
    @DisplayName("에이전트 요청: agent-<이름> 설정이 모든 cache_control(시스템, 도구, 최상위)의 ttl 로 나간다")
    void agentRequestGetsAgentTtl() throws Exception {
        JsonNode hour = intercepted(policy(), "agent-judge-split");
        JsonNode five = intercepted(policy(), "agent-report-qa");

        assertThat(hour.path("system").path(0).path("cache_control").path("ttl").asText()).isEqualTo("1h");
        assertThat(hour.path("tools").path(0).path("cache_control").path("ttl").asText()).isEqualTo("1h");
        assertThat(hour.path("cache_control").path("ttl").asText()).isEqualTo("1h");
        assertThat(five.path("system").path(0).path("cache_control").has("ttl")).isFalse();
        assertThat(five.path("tools").path(0).path("cache_control").has("ttl")).isFalse();
        assertThat(five.path("cache_control").path("type").asText()).isEqualTo("ephemeral");
        assertThat(five.path("cache_control").has("ttl")).isFalse();
    }

    @Test
    @DisplayName("none 이면 요청에서 cache_control 이 모두 빠진다")
    void noneRemovesEveryCacheMark() throws Exception {
        JsonNode out = intercepted(policy(), "CODE");

        assertThat(out.toString()).doesNotContain("cache_control");
    }

    @Test
    @DisplayName("이름표가 없으면 예전과 같다: 최상위 cache_control 이 켜지고 ttl 은 5m(기본)")
    void noScopeKeepsLegacyBehavior() throws Exception {
        JsonNode out = intercepted(CacheTtlPolicy.LEGACY, null);

        assertThat(out.path("cache_control").path("type").asText()).isEqualTo("ephemeral");
        assertThat(out.path("cache_control").has("ttl")).isFalse();
    }

    @Test
    @DisplayName("application.yml 의 기본값이 읽히고 단계별로 근거대로 나간다")
    void shippedDefaults() throws Exception {
        var env = new org.springframework.core.env.StandardEnvironment();
        for (var source : new org.springframework.boot.env.YamlPropertySourceLoader().load("application", new org.springframework.core.io.ClassPathResource("application.yml"))) {
            env.getPropertySources().addLast(source);
        }

        var p = new CacheTtlPolicy(env);

        for (String shared : new String[] {"BLUEPRINT", "WRITING", "QUESTIONS", "ANSWER"}) assertThat(p.batch(shared, "5m")).as(shared).isEqualTo("1h");
        assertThat(p.batch("JUDGE", "5m")).isEqualTo("1h");
        for (String review : new String[] {"REVIEW", "REVIEW2", "FILLER_REVIEW", "FILLER"}) assertThat(p.batch(review, "1h")).as(review).isEqualTo("5m");
        for (String once : new String[] {"CODE", "CASES", "TRANSLATE"}) assertThat(p.batch(once, "1h")).as(once).isEqualTo("none");
        for (String review : new String[] {"REVIEW", "REVIEW2", "FILLER_REVIEW"}) assertThat(p.direct(review)).as("direct " + review).isEqualTo("none");
        assertThat(p.direct("BLUEPRINT")).as("바로 호출은 1h 를 5m 으로 낮춤").isEqualTo("5m");
        assertThat(p.direct("agent-judge-split")).isEqualTo("5m");
        assertThat(p.direct("judge")).isEqualTo("5m");
    }

    @Test
    @DisplayName("CacheScope 는 중첩해도 바깥 값으로 돌아오고 끝나면 비어 있다")
    void scopeRestores() {
        CacheScope.with("a", () -> {
            CacheScope.with("b", () -> assertThat(CacheScope.current()).isEqualTo("b"));
            assertThat(CacheScope.current()).isEqualTo("a");
            return null;
        });

        assertThat(CacheScope.current()).isNull();
    }
}
