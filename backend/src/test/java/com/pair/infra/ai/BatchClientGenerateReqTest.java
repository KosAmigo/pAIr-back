package com.pair.infra.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pair.domain.taskgen.dto.BlueprintDto;
import com.pair.domain.taskgen.dto.ReviewResultDto;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.converter.BeanOutputConverter;

class BatchClientGenerateReqTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private final BatchClient client = new BatchClient(null, null, JSON);

    @Test
    @DisplayName("OpenAI 본문: 같은 JSON 스키마(strict), 출력 한도, 추론 강도, system·user 글")
    void openAiBody() throws Exception {
        JsonNode b = client.generateReq("c1", "gpt-6.2-sol", "SYS", "USER", ReviewResultDto.class, 16000, "medium").body();
        assertThat(b.path("model").asText()).isEqualTo("gpt-6.2-sol");
        assertThat(b.path("max_completion_tokens").asInt()).isEqualTo(16000);
        assertThat(b.path("reasoning_effort").asText()).isEqualTo("medium");
        assertThat(b.path("messages").path(0).path("role").asText()).isEqualTo("system");
        assertThat(b.path("messages").path(0).path("content").asText()).isEqualTo("SYS");
        assertThat(b.path("messages").path(1).path("content").asText()).isEqualTo("USER");
        JsonNode js = b.path("response_format").path("json_schema");
        assertThat(b.path("response_format").path("type").asText()).isEqualTo("json_schema");
        assertThat(js.path("strict").asBoolean()).isTrue();
        assertThat(js.path("schema")).isEqualTo(JSON.readTree(new BeanOutputConverter<>(ReviewResultDto.class).getJsonSchema()));
    }

    @Test
    @DisplayName("OpenAI 본문: 추론 강도를 정하지 않으면 보내지 않는다")
    void openAiWithoutEffort() {
        JsonNode b = client.generateReq("c1", "gpt-6-luna", null, "USER", ReviewResultDto.class, 2000, " ").body();
        assertThat(b.has("reasoning_effort")).isFalse();
        assertThat(b.path("messages")).hasSize(1);
    }

    @Test
    @DisplayName("Anthropic 본문: 캐시 끔 표시면 system 에 cache_control 을 달지 않고 글 그대로 넣는다. 표시가 없으면 그대로 단다")
    void anthropicCacheOff() {
        JsonNode off = client.generateReq("c3", "claude-sonnet-5-5", "SYS", "USER", ReviewResultDto.class, 16000, "medium", ModelClient.CacheHint.OFF_KEY).body();
        assertThat(off.path("system").isTextual()).isTrue();
        assertThat(off.path("system").asText()).contains("SYS");
        assertThat(off.toString()).doesNotContain("cache_control");
        JsonNode on = client.generateReq("c3", "claude-sonnet-5-5", "SYS", "USER", ReviewResultDto.class, 16000, "medium", "job-1").body();
        assertThat(on.path("system").path(0).path("cache_control").path("type").asText()).isEqualTo("ephemeral");
        assertThat(ModelClient.CacheHint.key(ModelClient.CacheHint.OFF_KEY)).isEqualTo(ModelClient.CacheHint.OFF);
        JsonNode openai = client.generateReq("c4", "gpt-6.2-sol", "SYS", "USER", ReviewResultDto.class, 16000, "medium", ModelClient.CacheHint.OFF_KEY).body();
        assertThat(openai.has("prompt_cache_key")).isFalse();
    }

    @Test
    @DisplayName("Anthropic 배치 본문: 캐시 유지 시간을 1h 로 두면 cache_control 에 ttl 이 실리고, 5m 이면 싣지 않는다")
    void anthropicCacheTtl() {
        JsonNode five = client.generateReq("c5", "claude-sonnet-5-5", "SYS", "USER", ReviewResultDto.class, 16000, "medium", "job-1").body();
        assertThat(five.path("system").path(0).path("cache_control").has("ttl")).isFalse();
        BatchClient hour = new BatchClient(null, null, JSON);
        org.springframework.test.util.ReflectionTestUtils.setField(hour, "cacheTtl", "1h");
        JsonNode body = hour.generateReq("c5", "claude-sonnet-5-5", "SYS", "USER", ReviewResultDto.class, 16000, "medium", "job-1").body();
        assertThat(body.path("system").path(0).path("cache_control").path("ttl").asText()).isEqualTo("1h");
        assertThat(body.path("system").path(0).path("cache_control").path("type").asText()).isEqualTo("ephemeral");
    }

    @Test
    @DisplayName("Anthropic 본문(작은 스키마): 엄격 모드 스키마 output_config.format, effort 소문자, max_tokens")
    void anthropicStrictBody() throws Exception {
        String schema = new BeanOutputConverter<>(ReviewResultDto.class).getJsonSchema();
        assumeTrue(schema.length() <= ModelClient.AnthropicBackend.STRICT_MAX_SCHEMA_CHARS);
        JsonNode b = client.generateReq("c2", "claude-sonnet-5-5", "SYS", "USER", ReviewResultDto.class, 16000, "Medium").body();
        assertThat(b.path("model").asText()).isEqualTo("claude-sonnet-5-5");
        assertThat(b.path("max_tokens").asInt()).isEqualTo(16000);
        assertThat(b.path("system")).hasSize(1);
        assertThat(b.path("system").path(0).path("type").asText()).isEqualTo("text");
        assertThat(b.path("system").path(0).path("text").asText()).isEqualTo("SYS");
        assertThat(b.path("system").path(0).path("cache_control").path("type").asText()).isEqualTo("ephemeral");
        assertThat(b.path("messages").path(0).path("role").asText()).isEqualTo("user");
        assertThat(b.path("messages").path(0).path("content").asText()).isEqualTo("USER");
        assertThat(b.path("output_config").path("effort").asText()).isEqualTo("medium");
        assertThat(b.path("output_config").path("format").path("type").asText()).isEqualTo("json_schema");
        assertThat(b.path("output_config").path("format").path("schema")).isEqualTo(JSON.readTree(schema));
    }

    @Test
    @DisplayName("Anthropic 본문(큰 스키마): 엄격 모드 없이 스키마를 system 안내 글로만 준다(ModelClient 와 같은 기준)")
    void anthropicLargeSchemaBody() {
        String schema = new BeanOutputConverter<>(BlueprintDto.class).getJsonSchema();
        assumeTrue(schema.length() > ModelClient.AnthropicBackend.STRICT_MAX_SCHEMA_CHARS);
        JsonNode b = client.generateReq("c3", "claude-sonnet-5-5", "SYS", "USER", BlueprintDto.class, 24000, "none").body();
        assertThat(b.has("output_config")).isFalse();
        assertThat(b.path("system").path(0).path("cache_control").path("type").asText()).isEqualTo("ephemeral");
        assertThat(b.path("system").path(0).path("text").asText()).startsWith("SYS\n\n").contains(new BeanOutputConverter<>(BlueprintDto.class).getFormat());
    }

    @Test
    @DisplayName("모델 이름으로 회사를 고른다: claude-* 는 Anthropic, gpt-* 는 OpenAI, 그 밖은 오류")
    void routesByModelName() {
        assertThat(client.generateReq("a", "claude-haiku-5-5", null, "u", ReviewResultDto.class, 1000, "low").body().has("max_tokens")).isTrue();
        assertThat(client.generateReq("a", "gpt-6.1-terra", null, "u", ReviewResultDto.class, 1000, "low").body().has("max_completion_tokens")).isTrue();
        assertThatThrownBy(() -> client.generateReq("a", "llama-3", null, "u", ReviewResultDto.class, 1000, "low")).isInstanceOf(AiUnavailableException.class);
    }

    @Test
    @DisplayName("배치로 받은 글을 바로 호출과 같은 변환으로 읽는다")
    void readsAnswer() {
        ReviewResultDto r = BatchClient.read(ReviewResultDto.class, "{\"violations\":[{\"item\":\"M2\",\"quote\":\"q\",\"location\":\"l\",\"fix\":\"f\"}]}");
        assertThat(r.violations()).hasSize(1);
        assertThatThrownBy(() -> BatchClient.read(ReviewResultDto.class, "not json")).isInstanceOf(AiUnavailableException.class);
    }

    @Test
    @DisplayName("OpenAI 요청에는 prompt_cache_key 를 넣고, 키가 없거나 Anthropic 이면 넣지 않는다")
    void putsPromptCacheKeyOnlyForOpenai() {
        assertThat(client.generateReq("a", "gpt-6.2-sol", "SYS", "u", ReviewResultDto.class, 1000, "low", "job-1").body().path("prompt_cache_key").asText()).isEqualTo("job-1");
        assertThat(client.generateReq("a", "gpt-6.2-sol", "SYS", "u", ReviewResultDto.class, 1000, "low", null).body().has("prompt_cache_key")).isFalse();
        assertThat(client.generateReq("a", "claude-sonnet-5-5", "SYS", "u", ReviewResultDto.class, 1000, "low", "job-1").body().has("prompt_cache_key")).isFalse();
    }
}
