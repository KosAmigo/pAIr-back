package com.pair.domain.exam.service;

import java.util.ArrayList;
import java.util.List;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.pair.domain.exam.dto.ClipFaceDto;
import com.pair.domain.exam.dto.ClipPointDto;
import com.pair.domain.exam.dto.ClipShoulderDto;

/**
 * 추론 서버가 웹캠 이벤트 detail 로 보내는 faces(얼굴 박스·귀·고개 각도)와 shoulders(어깨)의 검증·정리·읽기·삭제.
 * EventBoxService 와 같은 원칙이다: 이상한 값은 요청을 거절하지 않고 버린다(좌표는 증거 보조 표시라서 이벤트를 잃으면 안 된다).
 * 얼굴 좌표는 사람 얼굴 정보라서 증거사진이 보관 기간이 지나 지워질 때 함께 지운다(strip).
 */
final class EventFaceService {

    static final int MAX_FACES = 48;
    static final int MAX_SHOULDERS = 16;
    static final String FACES = "faces";
    static final String SHOULDERS = "shoulders";
    private static final double MAX_ANGLE_DEG = 180;

    private EventFaceService() {}

    /** detail 안의 faces·shoulders 를 올바른 것만, 앞에서 상한까지 남긴다. 배열이 아니면 지운다 */
    static void sanitize(ObjectNode detail) {
        sanitizeField(detail, FACES, MAX_FACES, EventFaceService::cleanFace);
        sanitizeField(detail, SHOULDERS, MAX_SHOULDERS, EventFaceService::cleanShoulder);
    }

    /** 이미 저장된 detail 문자열에, 새 detail 의 faces·shoulders 를 덮어쓴 문자열. 나머지 필드는 저장된 것을 유지한다 */
    static String withPointsFrom(ObjectMapper json, String storedDetail, ObjectNode incoming) {
        try {
            JsonNode stored = storedDetail == null ? null : json.readTree(storedDetail);
            ObjectNode out = stored != null && stored.isObject() ? (ObjectNode) stored : json.createObjectNode();
            if (incoming.has(FACES)) out.set(FACES, incoming.get(FACES));
            if (incoming.has(SHOULDERS)) out.set(SHOULDERS, incoming.get(SHOULDERS));
            return json.writeValueAsString(out);
        } catch (JsonProcessingException broken) {
            return storedDetail;
        }
    }

    /** 저장된 detail 문자열에서 faces·shoulders 만 뺀 문자열. 없거나 깨졌으면 그대로 */
    static String strip(ObjectMapper json, String storedDetail) {
        if (storedDetail == null || storedDetail.isBlank()) return storedDetail;
        try {
            JsonNode stored = json.readTree(storedDetail);
            if (stored == null || !stored.isObject()) return storedDetail;
            ObjectNode out = (ObjectNode) stored;
            if (!out.has(FACES) && !out.has(SHOULDERS)) return storedDetail;
            out.remove(FACES);
            out.remove(SHOULDERS);
            return json.writeValueAsString(out);
        } catch (JsonProcessingException broken) {
            return storedDetail;
        }
    }

    /** faces·shoulders 를 뺀 detail 의 글자 수 (두 배열은 위 상한으로 따로 묶여 있어서 detail 길이 제한에서 뺀다) */
    static int sizeWithoutPoints(ObjectMapper json, ObjectNode detail) {
        ObjectNode copy = detail.deepCopy();
        copy.remove(FACES);
        copy.remove(SHOULDERS);
        try {
            return json.writeValueAsString(copy).length();
        } catch (JsonProcessingException broken) {
            return Integer.MAX_VALUE;
        }
    }

    static boolean hasPoints(ObjectNode detail) {
        return detail.has(FACES) || detail.has(SHOULDERS);
    }

    static List<ClipFaceDto> readFaces(ObjectNode detail) {
        return readFaces((JsonNode) detail);
    }

    static List<ClipFaceDto> readFaces(ObjectMapper json, String storedDetail) {
        JsonNode node = parse(json, storedDetail);
        return node == null ? List.of() : readFaces(node);
    }

    static List<ClipShoulderDto> readShoulders(ObjectNode detail) {
        return readShoulders((JsonNode) detail);
    }

    static List<ClipShoulderDto> readShoulders(ObjectMapper json, String storedDetail) {
        JsonNode node = parse(json, storedDetail);
        return node == null ? List.of() : readShoulders(node);
    }

    private static List<ClipFaceDto> readFaces(JsonNode detail) {
        List<ClipFaceDto> out = new ArrayList<>();
        for (JsonNode n : arrayOf(detail, FACES)) {
            ClipFaceDto face = parseFace(n);
            if (face != null && out.size() < MAX_FACES) out.add(face);
        }
        return List.copyOf(out);
    }

    private static List<ClipShoulderDto> readShoulders(JsonNode detail) {
        List<ClipShoulderDto> out = new ArrayList<>();
        for (JsonNode n : arrayOf(detail, SHOULDERS)) {
            ClipShoulderDto s = parseShoulder(n);
            if (s != null && out.size() < MAX_SHOULDERS) out.add(s);
        }
        return List.copyOf(out);
    }

    private static JsonNode parse(ObjectMapper json, String storedDetail) {
        if (storedDetail == null || storedDetail.isBlank()) return null;
        try {
            return json.readTree(storedDetail);
        } catch (JsonProcessingException broken) {
            return null;
        }
    }

    private static Iterable<JsonNode> arrayOf(JsonNode detail, String field) {
        JsonNode arr = detail == null ? null : detail.get(field);
        return arr != null && arr.isArray() ? arr : List.of();
    }

    private interface Cleaner {
        ObjectNode clean(ObjectNode factory, JsonNode n);
    }

    private static void sanitizeField(ObjectNode detail, String field, int max, Cleaner cleaner) {
        if (!detail.has(field)) return;
        JsonNode raw = detail.get(field);
        if (!raw.isArray()) {
            detail.remove(field);
            return;
        }
        ArrayNode kept = detail.arrayNode();
        for (JsonNode n : raw) {
            if (kept.size() >= max) break;
            ObjectNode clean = cleaner.clean(detail, n);
            if (clean != null) kept.add(clean);
        }
        detail.set(field, kept);
    }

    private static ObjectNode cleanFace(ObjectNode factory, JsonNode n) {
        ClipFaceDto f = parseFace(n);
        if (f == null) return null;
        ObjectNode o = factory.objectNode();
        o.put("recvMs", f.recvMs());
        o.put("x0", f.x0());
        o.put("y0", f.y0());
        o.put("x1", f.x1());
        o.put("y1", f.y1());
        putOrNull(o, "yaw", f.yaw());
        putOrNull(o, "pitch", f.pitch());
        putPoint(o, "leftEar", f.leftEar());
        putPoint(o, "rightEar", f.rightEar());
        return o;
    }

    private static ObjectNode cleanShoulder(ObjectNode factory, JsonNode n) {
        ClipShoulderDto s = parseShoulder(n);
        if (s == null) return null;
        ObjectNode o = factory.objectNode();
        o.put("recvMs", s.recvMs());
        o.put("cx", s.cx());
        o.put("cy", s.cy());
        o.put("width", s.width());
        return o;
    }

    private static void putOrNull(ObjectNode o, String name, Double v) {
        if (v == null) o.putNull(name);
        else o.put(name, v);
    }

    private static void putPoint(ObjectNode o, String name, ClipPointDto p) {
        if (p == null) {
            o.putNull(name);
            return;
        }
        ObjectNode point = o.putObject(name);
        point.put("x", p.x());
        point.put("y", p.y());
    }

    private static ClipFaceDto parseFace(JsonNode n) {
        if (!hasRecvMs(n)) return null;
        Double x0 = ratio(n, "x0"), y0 = ratio(n, "y0"), x1 = ratio(n, "x1"), y1 = ratio(n, "y1");
        if (x0 == null || y0 == null || x1 == null || y1 == null || x1 <= x0 || y1 <= y0) return null;
        return new ClipFaceDto(n.get("recvMs").asLong(), x0, y0, x1, y1, angle(n, "yaw"), angle(n, "pitch"),
                point(n.get("leftEar")), point(n.get("rightEar")));
    }

    private static ClipShoulderDto parseShoulder(JsonNode n) {
        if (!hasRecvMs(n)) return null;
        Double cx = ratio(n, "cx"), cy = ratio(n, "cy"), width = ratio(n, "width");
        if (cx == null || cy == null || width == null || width <= 0) return null;
        return new ClipShoulderDto(n.get("recvMs").asLong(), cx, cy, width);
    }

    private static boolean hasRecvMs(JsonNode n) {
        return n != null && n.isObject() && n.path("recvMs").isIntegralNumber() && n.path("recvMs").asLong() > 0;
    }

    /** 귀: x·y 가 0~1 인 객체만. 그 밖은 null (얼굴 자체는 남긴다) */
    private static ClipPointDto point(JsonNode n) {
        if (n == null || !n.isObject()) return null;
        Double x = ratio(n, "x"), y = ratio(n, "y");
        return x == null || y == null ? null : new ClipPointDto(x, y);
    }

    /** 고개 각도(도): 유한한 숫자이고 -180~180 일 때만. 그 밖은 null */
    private static Double angle(JsonNode n, String name) {
        JsonNode v = n.get(name);
        if (v == null || !v.isNumber()) return null;
        double d = v.asDouble();
        return Double.isNaN(d) || Math.abs(d) > MAX_ANGLE_DEG ? null : d;
    }

    /** 0~1 범위의 숫자만 받는다 (문자열·NaN·범위 밖은 null) */
    private static Double ratio(JsonNode n, String name) {
        JsonNode v = n.get(name);
        if (v == null || !v.isNumber()) return null;
        double d = v.asDouble();
        return Double.isNaN(d) || d < 0 || d > 1 ? null : d;
    }
}
