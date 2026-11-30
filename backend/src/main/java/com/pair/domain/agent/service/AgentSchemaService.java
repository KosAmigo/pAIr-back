package com.pair.domain.agent.service;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

import org.springframework.stereotype.Service;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * 도구 입력과 판정(submit_verdict)을 JSON Schema 로 확인하는 작은 검사기.
 * 쓰는 부분만 지원한다: type(문자열 또는 목록), properties, required, additionalProperties:false, items, enum, minimum, maximum.
 * 틀린 곳을 영어 문장 목록으로 돌려줘서, 모델이 고쳐 다시 부를 수 있게 한다.
 */
@Service
public class AgentSchemaService {

    public List<String> check(JsonNode schema, JsonNode value) {
        List<String> errors = new ArrayList<>();
        walk(schema, value, "$", errors);
        return errors;
    }

    private void walk(JsonNode schema, JsonNode v, String at, List<String> errors) {
        if (schema == null || schema.isMissingNode() || !schema.isObject()) return;
        JsonNode type = schema.get("type");
        if (type != null && !matchesType(type, v)) {
            errors.add(at + ": expected " + (type.isArray() ? type.toString() : type.asText()) + " but got " + kind(v));
            return;
        }
        JsonNode en = schema.get("enum");
        if (en != null && en.isArray()) {
            boolean ok = false;
            for (JsonNode e : en) ok |= e.equals(v);
            if (!ok) errors.add(at + ": must be one of " + en);
        }
        if (v.isNumber()) {
            if (schema.has("minimum") && v.asDouble() < schema.get("minimum").asDouble()) errors.add(at + ": must be >= " + schema.get("minimum").asText());
            if (schema.has("maximum") && v.asDouble() > schema.get("maximum").asDouble()) errors.add(at + ": must be <= " + schema.get("maximum").asText());
        }
        if (v.isObject()) {
            JsonNode props = schema.path("properties");
            JsonNode required = schema.get("required");
            if (required != null && required.isArray()) {
                for (JsonNode r : required) if (!v.has(r.asText())) errors.add(at + ": missing required property '" + r.asText() + "'");
            }
            for (Iterator<String> it = v.fieldNames(); it.hasNext();) {
                String f = it.next();
                if (props.has(f)) walk(props.get(f), v.get(f), at + "." + f, errors);
                else if (schema.path("additionalProperties").isBoolean() && !schema.get("additionalProperties").asBoolean())
                    errors.add(at + ": unknown property '" + f + "'");
            }
        }
        if (v.isArray() && schema.has("items")) {
            for (int i = 0; i < v.size(); i++) walk(schema.get("items"), v.get(i), at + "[" + i + "]", errors);
        }
    }

    private static boolean matchesType(JsonNode type, JsonNode v) {
        if (type.isArray()) {
            for (JsonNode t : type) if (matchesType(t, v)) return true;
            return false;
        }
        return switch (type.asText()) {
            case "object" -> v.isObject();
            case "array" -> v.isArray();
            case "string" -> v.isTextual();
            case "integer" -> v.isIntegralNumber();
            case "number" -> v.isNumber();
            case "boolean" -> v.isBoolean();
            case "null" -> v.isNull();
            default -> true;
        };
    }

    private static String kind(JsonNode v) {
        return v.getNodeType().name().toLowerCase();
    }
}
