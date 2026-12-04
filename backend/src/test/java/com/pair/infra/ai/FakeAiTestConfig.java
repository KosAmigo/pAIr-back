package com.pair.infra.ai;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

import com.pair.domain.attempt.dto.ChatTurnStateDto.AssistantRequest;
import com.pair.domain.attempt.service.FollowUpQuestionService;
import com.pair.domain.scoring.service.AdditiveRubricService;
import com.pair.domain.scoring.service.RubricService;
import com.pair.domain.scoring.service.ScoringService.CheckVerdict;
import com.pair.domain.scoring.service.ScoringService.JudgeResult;
import com.pair.global.config.AiKeyProperties;
import com.pair.global.config.TaskGenProperties;

/**
 * 실제 서버 점검(SelfDiagnosisFlowPostgresTest)용 가짜 AI. 외부 API 를 부르지 않고 정해 둔 답을 돌려준다.
 * 채팅은 고정 답, 후속 질문 생성은 대화 속 글자를 그대로 인용한 질문 2개, 채점은 판정 체크마다 한 줄씩(가산 체크는 보임, 큰 감점은 안 보임),
 * 그 밖의 JSON 출력(코칭 문장 등)은 빈 값으로 답한다. ModelClient 의 package-private 생성자를 쓰려고 같은 패키지에 둔다.
 */
@TestConfiguration
public class FakeAiTestConfig {

    /** 채팅 답. 후속 질문 인용(quote)이 이 글에서 글자 그대로 나온다 */
    public static final String CHAT_REPLY = "라이트 요금제는 이탈률이 높은 구간만 겨냥하면 매출 잠식을 줄일 수 있습니다";

    @Bean
    @Primary
    ModelClient fakeModelClient(TaskGenProperties cfg) {
        ModelClient.Backend fake = new FakeBackend();
        return new ModelClient(cfg, fake, fake);
    }

    @Bean
    @Primary
    AssistantClient fakeAssistantClient(AiKeyProperties keys) {
        return new AssistantClient(keys, "") {
            @Override
            public Reply send(AssistantRequest req) {
                return new Reply(CHAT_REPLY, req.model(), 10, 20, 0, "stop", 1);
            }

            @Override
            public Reply stream(AssistantRequest req, java.util.function.Consumer<String> onDelta) {
                onDelta.accept(CHAT_REPLY);
                return send(req);
            }
        };
    }

    /** 모르는 출력 모양은 FakeBackend(빈 값)에 맡기는 가짜 모델 */
    private static final class FakeBackend implements ModelClient.Backend {

        private final ModelClient.FakeBackend empty = new ModelClient.FakeBackend(Duration.ZERO, 0);

        @Override
        @SuppressWarnings("unchecked")
        public <T> ModelClient.Result<T> json(String model, String system, String cachedPrefix, String user, Class<T> type, int maxTokens, String effort) {
            if (type == JudgeResult.class) return new ModelClient.Result<>((T) verdicts(), 100, 20, 0);
            if (type == FollowUpQuestionService.Draft.class) return new ModelClient.Result<>((T) followUpDraft(), 100, 20, 0);
            return empty.json(model, system, cachedPrefix, user, type, maxTokens, effort);
        }

        @Override
        public ModelClient.TextResult text(String model, String system, String user, int maxTokens, String effort) {
            return empty.text(model, system, user, maxTokens, effort);
        }

        /** 개발·비개발 가산식 판정 체크 코드를 모두 합쳐 답한다(과제에 없는 코드는 채점이 무시한다) */
        private static JudgeResult verdicts() {
            List<CheckVerdict> list = new ArrayList<>();
            for (boolean dev : new boolean[] {true, false}) {
                for (RubricService.Check c : AdditiveRubricService.checksFor(dev)) {
                    if (c.method() != RubricService.Method.JUDGE) continue;
                    boolean shown = !AdditiveRubricService.isPenalty(c.code());
                    list.add(new CheckVerdict(c.code(), shown, 0, shown ? List.of("#T02") : List.of(), "대화에서 확인됨"));
                }
            }
            return new JudgeResult(list);
        }

        /** 결정 질문(턴 2의 AI 답)과 확인 질문(턴 4의 AI 답): 인용은 채팅 답에서 글자 그대로 */
        private static FollowUpQuestionService.Draft followUpDraft() {
            String quote = "이탈률이 높은 구간만 겨냥하면";
            return new FollowUpQuestionService.Draft(List.of(
                    new FollowUpQuestionService.Item("DECISION", 2, quote, "이 제안을 그대로 받아들인 이유와 다른 선택지를 버린 이유는 무엇입니까?"),
                    new FollowUpQuestionService.Item("CHECK", 4, quote, "이 제안이 맞는지 어떤 자료로 확인했습니까?")));
        }
    }
}
