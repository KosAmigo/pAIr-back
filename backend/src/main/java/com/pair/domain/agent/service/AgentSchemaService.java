package com.pair.domain.agent.service;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

import org.springframework.stereotype.Service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

/** 지원 범위: type(문자열 또는 목록), properties, required, additionalProperties:false, items, enum, minimum, maximum. 틀린 곳은 영어 문장으로 돌려줘 모델이 고쳐 부르게 한다 */
@Service
public class AgentSchemaService {

    private static final ObjectMapper PARSER = new ObjectMapper();

    /**
     * 스키마가 배열이나 객체인 칸에 JSON 글자가 오면 풀어서 돌려준다(모델이 evidence 를 글자로 보내는 실수). 풀어도 형태가 안 맞으면 그 칸은 그대로 두어 check 가 오류로 알린다.
     * 입력을 바꾸지 않고 새 값을 돌려준다
     */
    public JsonNode unwrap(JsonNode schema, JsonNode value) {
        if (schema == null || !schema.isObject() || value == null) return value;
        JsonNode type = schema.get("type");
        if (value.isTextual() && type != null && type.isTextual() && ("array".equals(type.asText()) || "object".equals(type.asText()))) {
            String text = value.asText().strip();
            if (text.isEmpty() || (text.charAt(0) != '[' && text.charAt(0) != '{')) return value;
            try {
                JsonNode parsed = PARSER.readTree(text);
                boolean fits = "array".equals(type.asText()) ? parsed.isArray() : parsed.isObject();
                return fits ? unwrap(schema, parsed) : value;
            } catch (Exception e) {
                return value;
            }
        }
        if (value.isObject()) {
            JsonNode props = schema.path("properties");
            ObjectNode copy = PARSER.createObjectNode();
            for (Iterator<String> it = value.fieldNames(); it.hasNext();) {
                String f = it.next();
                copy.set(f, props.has(f) ? unwrap(props.get(f), value.get(f)) : value.get(f));
            }
            return copy;
        }
        if (value.isArray() && schema.has("items")) {
            ArrayNode copy = PARSER.createArrayNode();
            for (JsonNode e : value) copy.add(unwrap(schema.get("items"), e));
            return copy;
        }
        return value;
    }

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
