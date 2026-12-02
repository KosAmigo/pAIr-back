package com.pair.infra.ai;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class BatchClientResultCharsetTest {

    @Test
    @DisplayName("배치 결과 바이트를 UTF-8 로 읽어 한글이 그대로 남는다")
    void readsKoreanAsUtf8() {
        String line = "{\"custom_id\":\"a\",\"text\":\"소수 첫째 자리까지 답하십시오.\"}";
        byte[] body = line.getBytes(StandardCharsets.UTF_8);

        assertThat(BatchClient.utf8(body)).isEqualTo(line);
        assertThat(new String(body, StandardCharsets.ISO_8859_1)).isNotEqualTo(line);
    }

    @Test
    @DisplayName("Anthropic 배치 결과: 캐시 쓰기 토큰을 따로 담고 입력에는 일반 + 읽기 + 쓰기를 더한다")
    void anthropicAnswerCarriesCacheWrite() throws Exception {
        var result = new com.fasterxml.jackson.databind.ObjectMapper().readTree("""
                {"type":"succeeded","message":{"stop_reason":"end_turn","content":[{"type":"text","text":"{}"}],
                 "usage":{"input_tokens":1000,"output_tokens":50,"cache_read_input_tokens":2000,"cache_creation_input_tokens":3000}}}""");
        var a = BatchClient.fromAnthropic(result);
        assertThat(a.inputTokens()).isEqualTo(6000);
        assertThat(a.cachedInputTokens()).isEqualTo(2000);
        assertThat(a.cacheWriteTokens()).isEqualTo(3000);
        assertThat(BatchClient.fromOpenai(null).cacheWriteTokens()).isZero();
    }

    @Test
    @DisplayName("본문이 없으면 빈 문자열")
    void nullBodyIsEmpty() {
        assertThat(BatchClient.utf8(null)).isEmpty();
    }
}
