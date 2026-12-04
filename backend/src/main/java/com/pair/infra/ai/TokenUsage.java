package com.pair.infra.ai;

/**
 * AI 호출 1번(또는 여러 번 합친) 토큰 사용량.
 * input: 전체 입력 토큰(캐시 읽기, 쓰기 포함), output: 출력 토큰,
 * cachedInput: input 중 캐시에서 읽은 토큰(할인 가격), cacheWrite: input 중 캐시에 쓴 토큰(할증 가격, Anthropic 만)
 */
public record TokenUsage(long input, long output, long cachedInput, long cacheWrite) {

    public static final TokenUsage ZERO = new TokenUsage(0, 0, 0, 0);

    public static TokenUsage of(long input, long output) {
        return new TokenUsage(input, output, 0, 0);
    }

    public TokenUsage plus(TokenUsage o) {
        return new TokenUsage(input + o.input, output + o.output, cachedInput + o.cachedInput, cacheWrite + o.cacheWrite);
    }

    public boolean isZero() {
        return input == 0 && output == 0 && cachedInput == 0 && cacheWrite == 0;
    }
}
