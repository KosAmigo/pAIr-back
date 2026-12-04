package com.pair.infra.ai;

/**
 * 채점 모델. 이중 채점을 위해 Claude 와 OpenAI 두 구현이 있다.
 * 프롬프트는 바뀌지 않는 앞부분(cachedPrefix: 과제, 정답, 체크 항목)과 응시마다 다른 뒷부분(user)으로 나눠
 * 앞부분을 프롬프트 캐시로 재사용한다.
 */
public interface Judge {

    /** cachedInputTokens: 입력 중 캐시에서 읽은 토큰(할인 가격), cacheWriteTokens: 캐시에 쓴 토큰(할증 가격). 둘 다 inputTokens 에 포함. */
    record Result<T>(T value, long inputTokens, long outputTokens, long cachedInputTokens, long cacheWriteTokens) {

        public Result(T value, long inputTokens, long outputTokens, long cachedInputTokens) {
            this(value, inputTokens, outputTokens, cachedInputTokens, 0);
        }

        public Result(T value, TokenUsage usage) {
            this(value, usage.input(), usage.output(), usage.cachedInput(), usage.cacheWrite());
        }

        public TokenUsage usage() {
            return new TokenUsage(inputTokens, outputTokens, cachedInputTokens, cacheWriteTokens);
        }
    }

    /** "claude" 또는 "openai" */
    String name();

    String model();

    /** 채점 1건에 이 모델을 부르는 횟수 (pair.judge.*.calls). */
    default int calls() {
        return 1;
    }

    <T> Result<T> judge(String system, String cachedPrefix, String user, Class<T> type);
}
