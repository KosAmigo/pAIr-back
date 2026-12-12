package com.pair.infra.ai;

import java.util.List;

/**
 * Anthropic 에이전트 루프에서 생각 블록(thinking, redacted_thinking)을 받아 다음 요청에 그대로 되돌려 보내는 통로.
 * Spring AI 1.1 은 서명이 있는 생각 블록을 응답에서 버리고 다음 요청을 글과 도구 호출만으로 다시 만든다.
 * 그래서 요청을 보내는 스레드에 이 통로를 열어 두면 AnthropicEffortInterceptor 가
 * 응답의 생각 블록을 원본 그대로 captured 에 담고, 다음 요청의 assistant 메시지 맨 앞에 같은 순서로 끼운다.
 */
final class ThinkingRelay {

    private static final ThreadLocal<ThinkingRelay> CURRENT = new ThreadLocal<>();

    /** 보낼 대화의 assistant 메시지마다 하나씩, 그 턴에서 받은 생각 블록(JSON 배열 글). 없는 턴은 null */
    private final List<String> outgoing;
    /** 마지막 응답에서 받은 생각 블록(JSON 배열 글). 없으면 null */
    private String captured;

    /** 켜면 요청에 thinking(adaptive)을 넣는다. 안 넣으면 모델이 생각 블록을 보내지 않는다 */
    private final boolean requestThinking;

    private ThinkingRelay(List<String> outgoing, boolean requestThinking) {
        this.outgoing = outgoing;
        this.requestThinking = requestThinking;
    }

    static ThinkingRelay open(List<String> outgoing) {
        return open(outgoing, false);
    }

    static ThinkingRelay open(List<String> outgoing, boolean requestThinking) {
        ThinkingRelay relay = new ThinkingRelay(outgoing, requestThinking);
        CURRENT.set(relay);
        return relay;
    }

    boolean requestThinking() {
        return requestThinking;
    }

    static void close() {
        CURRENT.remove();
    }

    static ThinkingRelay current() {
        return CURRENT.get();
    }

    String outgoing(int assistantIndex) {
        return assistantIndex < outgoing.size() ? outgoing.get(assistantIndex) : null;
    }

    String captured() {
        return captured;
    }

    void capture(String blocks) {
        this.captured = blocks;
    }
}
