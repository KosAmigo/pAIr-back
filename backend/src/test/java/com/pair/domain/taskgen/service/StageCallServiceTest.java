package com.pair.domain.taskgen.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.pair.domain.taskgen.dto.ReviewResultDto;
import com.pair.domain.taskgen.service.TaskPipelineService.Stage;
import com.pair.global.config.TaskGenProperties;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class StageCallServiceTest {

    private static final TaskGenProperties PROPS = new TaskGenProperties(null, null, null, null, null);

    private static List<String> modelsFor(boolean dev, Stage... stages) {
        var ai = new TaskPipelineServiceTest.StageAi().add(ReviewResultDto.class, new ReviewResultDto(List.of()));
        var calls = new StageCallService(ai, PROPS, dev);
        for (Stage s : stages) calls.call(s, "s", "u", ReviewResultDto.class);
        return ai.models;
    }

    @Test
    @DisplayName("직군마다 단계 모델 설정을 따른다: DEV 는 Sonnet 이 만들고 sol 이 관문, 답 노출 2차는 terra. BIZ 는 sol 이 만들고 Sonnet 이 관문, 2차는 terra")
    void routesModelsPerTrack() {
        assertThat(modelsFor(true, Stage.BLUEPRINT, Stage.WRITING, Stage.CODE, Stage.ANSWER, Stage.REVIEW, Stage.REVIEW2))
                .containsExactly("claude-sonnet-5-5", "claude-sonnet-5-5", "claude-sonnet-5-5", "claude-sonnet-5-5", "gpt-6.2-sol", "gpt-6.1-terra");
        assertThat(modelsFor(false, Stage.BLUEPRINT, Stage.WRITING, Stage.QUESTIONS, Stage.ANSWER, Stage.REVIEW, Stage.REVIEW2))
                .containsExactly("gpt-6.2-sol", "gpt-6.2-sol", "gpt-6.2-sol", "gpt-6.2-sol", "claude-sonnet-5-5", "gpt-6.1-terra");
    }

    @Test
    @DisplayName("비용은 호출마다 토큰×가격(sol $2/$10)을 더한다")
    void sumsCost() {
        var ai = new TaskPipelineServiceTest.StageAi().add(ReviewResultDto.class, new ReviewResultDto(List.of()));
        var calls = new StageCallService(ai, PROPS, false);
        calls.call(Stage.BLUEPRINT, "s", "u", ReviewResultDto.class); // sol, 100 입력 / 200 출력 토큰
        assertThat(calls.cost()).isCloseTo((100 * 2.0 + 200 * 10.0) / 1_000_000, org.assertj.core.data.Offset.offset(1e-12));
    }

    @Test
    @DisplayName("캐시에서 읽은 입력은 캐시 가격으로 센다: Claude Sonnet 은 $0.10, 가격을 안 적은 OpenAI 모델은 input 의 10%")
    void cachedInputIsDiscounted() {
        var offset = org.assertj.core.data.Offset.offset(1e-12);
        assertThat(PROPS.cost("claude-sonnet-5-5", 1000, 200, 800)).isCloseTo((200 * 2.0 + 800 * 0.10 + 200 * 10.0) / 1_000_000, offset);
        assertThat(PROPS.cost("claude-haiku-5-5", 1000, 0, 1000)).isCloseTo(1000 * 0.01 / 1_000_000, offset);
        assertThat(PROPS.cost("gpt-6.2-sol", 1000, 200, 500)).isCloseTo((500 * 2.0 + 500 * 0.2 + 200 * 10.0) / 1_000_000, offset);
        assertThat(PROPS.cost("gpt-6.2-sol", 1000, 200, 0)).isCloseTo((1000 * 2.0 + 200 * 10.0) / 1_000_000, offset);
        var u = new com.pair.domain.taskgen.dto.StageUsageDto("REVIEW", "claude-sonnet-5-5", "low", 1000, 200, 1, "", "BATCH", 0, "", 800);
        assertThat(StageCallService.cost(PROPS, u)).isCloseTo((200 * 2.0 + 800 * 0.10 + 200 * 10.0) / 1_000_000 / 2, offset);
    }

    @Test
    @DisplayName("캐시 쓰기 입력은 입력 가격의 1.25배로 센다: 입력 10000, 읽기 2000, 쓰기 3000 (Sonnet $2/$0.10/$10)")
    void cacheWriteIsSurcharged() {
        var offset = org.assertj.core.data.Offset.offset(1e-12);
        double expected = (5000 * 2.0 + 2000 * 0.10 + 3000 * 2.0 * 1.25 + 200 * 10.0) / 1_000_000;
        assertThat(PROPS.cost("claude-sonnet-5-5", 10000, 200, 2000, 3000)).isCloseTo(expected, offset);
        var u = new com.pair.domain.taskgen.dto.StageUsageDto("REVIEW", "claude-sonnet-5-5", "low", 10000, 200, 1, "", "BATCH", 0, "", 2000, 3000);
        assertThat(StageCallService.cost(PROPS, u)).isCloseTo(expected / 2, offset);
    }

    @Test
    @DisplayName("바로 호출의 캐시 토큰이 사용 기록에 실린다")
    void directCallRecordsCachedTokens() {
        var ai = new TaskGenAiService() {
            @Override
            @SuppressWarnings("unchecked")
            public <T> Output<T> generate(String model, String system, String user, Class<T> type) {
                return new Output<>((T) new ReviewResultDto(List.of()), 1000, 50, 700, false);
            }
        };
        var calls = new StageCallService(ai, PROPS, true);
        calls.call(Stage.REVIEW, "s", "u", ReviewResultDto.class);
        assertThat(calls.usage()).singleElement().satisfies(u -> assertThat(u.cachedInputTokens()).isEqualTo(700));
    }
}
