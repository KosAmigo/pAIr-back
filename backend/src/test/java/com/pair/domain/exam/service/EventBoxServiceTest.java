package com.pair.domain.exam.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.pair.domain.exam.dto.ClipBoxDto;

/** 추론 서버가 보낸 detail.boxes 의 검증·정리·읽기 */
class EventBoxServiceTest {

    final ObjectMapper json = new ObjectMapper();

    private ObjectNode detail(String boxesJson) throws Exception {
        return (ObjectNode) json.readTree("{\"label\":\"tablet\",\"boxes\":" + boxesJson + "}");
    }

    private static String box(long recvMs, double x0, double y0, double x1, double y1, double score) {
        return "{\"recvMs\":%d,\"x0\":%s,\"y0\":%s,\"x1\":%s,\"y1\":%s,\"score\":%s}".formatted(recvMs, x0, y0, x1, y1, score);
    }

    @Test
    @DisplayName("올바른 박스는 그대로 남고 읽힌다")
    void keepsValidBoxes() throws Exception {
        ObjectNode d = detail("[" + box(1000, 0.1, 0.2, 0.5, 0.6, 0.9) + "]");
        EventBoxService.sanitize(d);
        List<ClipBoxDto> out = EventBoxService.read(d);
        assertThat(out).containsExactly(new ClipBoxDto(1000L, 0.1, 0.2, 0.5, 0.6, 0.9));
    }

    @Test
    @DisplayName("범위 밖·뒤집힌·숫자가 아닌 박스는 버린다")
    void dropsBadBoxes() throws Exception {
        ObjectNode d = detail("[" + String.join(",",
                box(1, -0.1, 0.2, 0.5, 0.6, 0.9),   // 음수
                box(2, 0.1, 0.2, 1.5, 0.6, 0.9),    // 1 초과
                box(3, 0.5, 0.2, 0.4, 0.6, 0.9),    // x1 <= x0
                box(4, 0.1, 0.2, 0.5, 0.6, 1.5),    // score 범위
                "{\"recvMs\":5,\"x0\":\"a\",\"y0\":0,\"x1\":1,\"y1\":1,\"score\":0.5}",
                "{\"x0\":0.1}",
                "7",
                box(9, 0.1, 0.1, 0.3, 0.3, 0.5)) + "]");
        EventBoxService.sanitize(d);
        assertThat(EventBoxService.read(d)).extracting(ClipBoxDto::recvMs).containsExactly(9L);
    }

    @Test
    @DisplayName("16개를 넘으면 앞에서 16개만 남긴다")
    void capsAtSixteen() throws Exception {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < 20; i++) sb.append(i == 0 ? "" : ",").append(box(1000L + i, 0.1, 0.1, 0.3, 0.3, 0.5));
        ObjectNode d = detail(sb.append("]").toString());
        EventBoxService.sanitize(d);
        List<ClipBoxDto> out = EventBoxService.read(d);
        assertThat(out).hasSize(EventBoxService.MAX_BOXES).extracting(ClipBoxDto::recvMs).first().isEqualTo(1000L);
    }

    @Test
    @DisplayName("boxes 가 배열이 아니면 지우고, 없으면 그대로 둔다")
    void nonArrayOrMissing() throws Exception {
        ObjectNode bad = (ObjectNode) json.readTree("{\"label\":\"note\",\"boxes\":\"x\"}");
        EventBoxService.sanitize(bad);
        assertThat(bad.has("boxes")).isFalse();
        ObjectNode none = (ObjectNode) json.readTree("{\"label\":\"note\"}");
        EventBoxService.sanitize(none);
        assertThat(none.has("boxes")).isFalse();
    }

    @Test
    @DisplayName("저장된 detail 문자열에서 읽는다. 비었거나 깨졌으면 빈 목록")
    void readsFromStoredString() {
        String stored = "{\"boxes\":[{\"recvMs\":5,\"x0\":0.1,\"y0\":0.1,\"x1\":0.2,\"y1\":0.2,\"score\":0.7}]}";
        assertThat(EventBoxService.read(json, stored)).hasSize(1);
        assertThat(EventBoxService.read(json, null)).isEmpty();
        assertThat(EventBoxService.read(json, "not json")).isEmpty();
        assertThat(EventBoxService.read(json, "{\"label\":\"x\"}")).isEmpty();
    }

    @Test
    @DisplayName("박스가 없던 detail 에도 더 나은 박스를 덮어쓸 수 있다")
    void replaceBoxes() throws Exception {
        JsonNode old = json.readTree("{\"label\":\"tablet\",\"boxes\":[" + box(1, 0.1, 0.1, 0.2, 0.2, 0.5) + "],\"rulesVersion\":\"v1\"}");
        ObjectNode incoming = detail("[" + box(2, 0.3, 0.3, 0.6, 0.6, 0.9) + "," + box(3, 0.3, 0.3, 0.6, 0.6, 0.8) + "]");
        EventBoxService.sanitize(incoming);
        String merged = EventBoxService.withBoxesFrom(json, old.toString(), incoming);
        assertThat(EventBoxService.read(json, merged)).extracting(ClipBoxDto::recvMs).containsExactly(2L, 3L);
        assertThat(json.readTree(merged).path("rulesVersion").asText()).isEqualTo("v1");
    }
}
