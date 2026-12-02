package com.pair.domain.taskgen.service;

/** 과제 생성용 AI 호출. 구조화 출력(JSON Schema)으로 type 하나를 받는다. 테스트에서는 가짜로 바꿔 끼운다 */
public interface TaskGenAiService {

    /**
     * effortLowered: 출력 한도에서 빈 답이 와 추론 강도를 한 단계 낮춰 다시 부른 호출(토큰은 두 호출의 합).
     * cachedInputTokens: 입력 중 캐시에서 읽은 토큰, cacheWriteTokens: 캐시에 쓴 토큰(둘 다 inputTokens 에 포함)
     */
    record Output<T>(T value, long inputTokens, long outputTokens, long cachedInputTokens, long cacheWriteTokens, boolean effortLowered) {

        public Output(T value, long inputTokens, long outputTokens, long cachedInputTokens, boolean effortLowered) {
            this(value, inputTokens, outputTokens, cachedInputTokens, 0, effortLowered);
        }

        public Output(T value, long inputTokens, long outputTokens) {
            this(value, inputTokens, outputTokens, 0, 0, false);
        }
    }

    /** 호출이 실패하면 AiUnavailableException */
    <T> Output<T> generate(String model, String system, String user, Class<T> type);

    /** 출력 토큰 상한과 추론 강도를 따로 정해 부른다(추천처럼 짧고 싼 호출용). 기본은 위 설정을 그대로 쓴다 */
    default <T> Output<T> generate(String model, String system, String user, Class<T> type, int maxTokens, String effort) {
        return generate(model, system, user, type);
    }

    /** cacheKey: OpenAI 가 같은 앞부분 요청을 같은 서버로 보내는 데 쓰는 이름(prompt_cache_key). 없으면 null */
    default <T> Output<T> generate(String model, String system, String user, Class<T> type, int maxTokens, String effort, String cacheKey) {
        return generate(model, system, user, type, maxTokens, effort);
    }
}
