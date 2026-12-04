package com.pair.domain.scoring.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.pair.domain.attempt.dto.ChatTurnStateDto;
import com.pair.domain.attempt.dto.FollowUpMetaDto;

class FollowUpContextTest {

    List<ChatTurnStateDto> turns = List.of(
            new ChatTurnStateDto(5, "ai", Instant.now(), "중복 id는 무시하세요.", null, null, null, null, null, null));

    @Test
    void 대화에서_뽑은_질문은_종류와_가리킨_턴_원문이_붙는다() {
        String ctx = ScoringService.followUpContext(List.of(new FollowUpMetaDto("DECISION", 5, "중복 id", true)), 0, turns);

        assertThat(ctx).contains("질문 종류: 결정").contains("#T05").contains("중복 id는 무시하세요.");
    }

    @Test
    void 고정_질문이나_옛_응시는_아무것도_붙지_않는다() {
        assertThat(ScoringService.followUpContext(List.of(FollowUpMetaDto.fixed("LIMIT")), 0, turns)).isEmpty();
        assertThat(ScoringService.followUpContext(null, 0, turns)).isEmpty();
        assertThat(ScoringService.followUpContext(List.of(), 1, turns)).isEmpty();
    }
}
