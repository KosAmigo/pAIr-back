package com.pair.domain.attempt.dto;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;

class AttemptFollowUpDtoTest {

    @Test
    void 응시_필드는_그대로_두고_followUpGenerating_만_더해_내려간다() throws Exception {
        AttemptStateDto a = new AttemptStateDto("5", "t1", "p", "m", Instant.parse("2026-12-12T00:00:00Z"), Instant.parse("2026-12-12T01:00:00Z"),
                null, null, AttemptStateDto.Status.FOLLOWUP, List.of(), null, null);

        JsonNode json = new ObjectMapper().registerModule(new JavaTimeModule()).valueToTree(new AttemptFollowUpDto(a, true));

        assertThat(json.get("id").asText()).isEqualTo("5");
        assertThat(json.get("status").asText()).isEqualTo("FOLLOWUP");
        assertThat(json.get("followUpGenerating").asBoolean()).isTrue();
        assertThat(json.has("attempt")).isFalse();
    }
}
