package com.pair.domain.agent.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.pair.domain.agent.exception.AgentToolException;

/** 모델이 보는 글이라 안내 문구는 영어로 쓴다 */
public final class AgentTextService {

    /** 넘으면 잘라 범위를 좁혀 다시 부르라고 알린다 */
    public static final int DEFAULT_LIMIT = 8000;

    private AgentTextService() {
    }

    public static String clip(String s, int max) {
        if (s == null) return "";
        if (s.length() <= max) return s;
        return s.substring(0, max) + "\n...[truncated " + (s.length() - max) + " of " + s.length() + " chars; narrow the range to read the rest]";
    }

    public static String req(JsonNode args, String field) {
        JsonNode v = args.get(field);
        if (v == null || v.isNull() || v.asText().isBlank()) throw new AgentToolException("Missing required argument: " + field);
        return v.asText();
    }

    public static String opt(JsonNode args, String field) {
        JsonNode v = args.get(field);
        return v == null || v.isNull() || v.asText().isBlank() ? null : v.asText();
    }

    public static Integer optInt(JsonNode args, String field) {
        JsonNode v = args.get(field);
        if (v == null || v.isNull()) return null;
        if (!v.canConvertToInt()) throw new AgentToolException("Argument must be an integer: " + field);
        return v.asInt();
    }

    public static String oneLine(String s, int max) {
        if (s == null) return "";
        String t = s.replaceAll("\\s+", " ").strip();
        return t.length() <= max ? t : t.substring(0, max) + "...";
    }

    public static String numberedLines(String text, Integer from, Integer to, int limit) {
        String[] lines = (text == null ? "" : text).split("\\R", -1);
        int a = from == null ? 1 : Math.max(1, from);
        int b = to == null ? lines.length : Math.min(lines.length, to);
        if (a > lines.length) throw new AgentToolException("fromLine " + a + " is past the end (" + lines.length + " lines)");
        StringBuilder sb = new StringBuilder();
        for (int i = a; i <= b; i++) sb.append(i).append("| ").append(lines[i - 1]).append('\n');
        return clip(sb.toString(), limit) + (a > 1 || b < lines.length ? "\n(lines " + a + "-" + b + " of " + lines.length + ")" : "");
    }
}
