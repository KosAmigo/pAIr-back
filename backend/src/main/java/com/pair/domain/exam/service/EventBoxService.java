package com.pair.domain.exam.service;

import java.util.ArrayList;
import java.util.List;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.pair.domain.exam.dto.ClipBoxDto;

/**
 * 추론 서버가 이벤트 detail.boxes 로 보내는 물체 박스의 검증·정리·읽기.
 * 이상한 박스(범위 밖·뒤집힘·숫자 아님)는 요청을 거절하지 않고 버린다: 박스는 증거 보조 표시라서, 박스 때문에 이벤트를 잃으면 안 된다.
 */
final class EventBoxService {

    static final int MAX_BOXES = 16;
    static final String FIELD = "boxes";

    private EventBoxService() {}

    /** detail 안의 boxes 를 올바른 것만, 앞에서 MAX_BOXES 개까지 남긴다. 배열이 아니면 지운다 */
    static void sanitize(ObjectNode detail) {
        if (!detail.has(FIELD)) return;
        JsonNode raw = detail.get(FIELD);
        if (!raw.isArray()) {
            detail.remove(FIELD);
            return;
        }
        ArrayNode kept = detail.arrayNode();
        for (JsonNode n : raw) {
            if (kept.size() >= MAX_BOXES) break;
            ClipBoxDto box = parse(n);
            if (box != null) kept.add(toNode(detail, box));
        }
        detail.set(FIELD, kept);
    }

    /** 이미 저장된 detail 문자열에, 새 detail 의 boxes 를 덮어쓴 문자열. 나머지 필드는 저장된 것을 유지한다 */
    static String withBoxesFrom(ObjectMapper json, String storedDetail, ObjectNode incoming) {
        try {
            JsonNode stored = storedDetail == null ? null : json.readTree(storedDetail);
            ObjectNode out = stored != null && stored.isObject() ? (ObjectNode) stored : json.createObjectNode();
            if (incoming.has(FIELD)) out.set(FIELD, incoming.get(FIELD));
            return json.writeValueAsString(out);
        } catch (JsonProcessingException broken) {
            return storedDetail;
        }
    }

    static List<ClipBoxDto> read(ObjectNode detail) {
        return readNode(detail);
    }

    /** 저장된 detail 문자열에서 읽는다. 없거나 깨졌으면 빈 목록 */
    static List<ClipBoxDto> read(ObjectMapper json, String storedDetail) {
        if (storedDetail == null || storedDetail.isBlank()) return List.of();
        try {
            return readNode(json.readTree(storedDetail));
        } catch (JsonProcessingException broken) {
            return List.of();
        }
    }

    private static List<ClipBoxDto> readNode(JsonNode detail) {
        JsonNode arr = detail == null ? null : detail.get(FIELD);
        if (arr == null || !arr.isArray()) return List.of();
        List<ClipBoxDto> out = new ArrayList<>();
        for (JsonNode n : arr) {
            ClipBoxDto box = parse(n);
            if (box != null && out.size() < MAX_BOXES) out.add(box);
        }
        return List.copyOf(out);
    }

    private static ClipBoxDto parse(JsonNode n) {
        if (n == null || !n.isObject()) return null;
        if (!n.path("recvMs").isIntegralNumber() || n.path("recvMs").asLong() <= 0) return null;
        Double x0 = ratio(n, "x0"), y0 = ratio(n, "y0"), x1 = ratio(n, "x1"), y1 = ratio(n, "y1"), score = ratio(n, "score");
        if (x0 == null || y0 == null || x1 == null || y1 == null || score == null) return null;
        if (x1 <= x0 || y1 <= y0) return null;
        return new ClipBoxDto(n.get("recvMs").asLong(), x0, y0, x1, y1, score);
    }

    /** 0~1 범위의 숫자만 받는다 (문자열·NaN·범위 밖은 null) */
    private static Double ratio(JsonNode n, String name) {
        JsonNode v = n.get(name);
        if (v == null || !v.isNumber()) return null;
        double d = v.asDouble();
        return Double.isNaN(d) || d < 0 || d > 1 ? null : d;
    }

    private static ObjectNode toNode(ObjectNode factory, ClipBoxDto b) {
        ObjectNode o = factory.objectNode();
        o.put("recvMs", b.recvMs());
        o.put("x0", b.x0());
        o.put("y0", b.y0());
        o.put("x1", b.x1());
        o.put("y1", b.y1());
        o.put("score", b.score());
        return o;
    }
}
