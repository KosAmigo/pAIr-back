package com.pair.domain.exam.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.pair.domain.exam.dto.ClipFaceDto;
import com.pair.domain.exam.dto.ClipShoulderDto;

/** 웹캠 이벤트 detail.faces·detail.shoulders 의 검증·정리·읽기·삭제 */
class EventFaceServiceTest {

    final ObjectMapper json = new ObjectMapper();

    private ObjectNode obj(String s) throws Exception {
        return (ObjectNode) json.readTree(s);
    }

    private static String face(long recvMs) {
        return "{\"recvMs\":%d,\"x0\":0.2,\"y0\":0.1,\"x1\":0.6,\"y1\":0.7,\"yaw\":-32.5,\"pitch\":4.0,\"leftEar\":{\"x\":0.25,\"y\":0.4},\"rightEar\":null}".formatted(recvMs);
    }

    @Test
    @DisplayName("올바른 얼굴은 그대로 읽히고 귀가 null 이어도 남는다")
    void keepsValidFace() throws Exception {
        ObjectNode d = obj("{\"faces\":[" + face(1000) + "]}");
        EventFaceService.sanitize(d);
        List<ClipFaceDto> out = EventFaceService.readFaces(d);
        assertThat(out).hasSize(1);
        ClipFaceDto f = out.get(0);
        assertThat(f.recvMs()).isEqualTo(1000L);
        assertThat(f.yaw()).isEqualTo(-32.5);
        assertThat(f.leftEar().x()).isEqualTo(0.25);
        assertThat(f.rightEar()).isNull();
    }

    @Test
    @DisplayName("범위 밖·뒤집힌 박스·숫자 아님은 버리고, 이상한 각도·귀는 그 값만 null 로 둔다")
    void dropsBadFacesAndNullsBadParts() throws Exception {
        ObjectNode d = obj("{\"faces\":["
                + "{\"recvMs\":1,\"x0\":-0.1,\"y0\":0,\"x1\":0.5,\"y1\":0.5},"
                + "{\"recvMs\":2,\"x0\":0.5,\"y0\":0,\"x1\":0.4,\"y1\":0.5},"
                + "{\"recvMs\":3,\"x0\":\"a\",\"y0\":0,\"x1\":0.4,\"y1\":0.5},"
                + "{\"recvMs\":4,\"x0\":0.1,\"y0\":0.1,\"x1\":0.4,\"y1\":0.5,\"yaw\":999,\"pitch\":\"x\",\"leftEar\":{\"x\":2,\"y\":0.1}}]}");
        EventFaceService.sanitize(d);
        List<ClipFaceDto> out = EventFaceService.readFaces(d);
        assertThat(out).hasSize(1);
        assertThat(out.get(0).recvMs()).isEqualTo(4L);
        assertThat(out.get(0).yaw()).isNull();
        assertThat(out.get(0).pitch()).isNull();
        assertThat(out.get(0).leftEar()).isNull();
    }

    @Test
    @DisplayName("얼굴은 48개, 어깨는 16개까지만 남긴다")
    void capsCounts() throws Exception {
        StringBuilder faces = new StringBuilder("[");
        StringBuilder sh = new StringBuilder("[");
        for (int i = 1; i <= 60; i++) {
            faces.append(i > 1 ? "," : "").append(face(i * 1000L));
            sh.append(i > 1 ? "," : "").append("{\"recvMs\":%d,\"cx\":0.5,\"cy\":0.8,\"width\":0.4}".formatted(i * 1000L));
        }
        ObjectNode d = obj("{\"faces\":" + faces + "],\"shoulders\":" + sh + "]}");
        EventFaceService.sanitize(d);
        assertThat(EventFaceService.readFaces(d)).hasSize(EventFaceService.MAX_FACES);
        assertThat(EventFaceService.readShoulders(d)).hasSize(EventFaceService.MAX_SHOULDERS);
    }

    @Test
    @DisplayName("어깨는 중심·너비가 0~1 이고 너비가 0 보다 큰 것만 받는다")
    void validatesShoulders() throws Exception {
        ObjectNode d = obj("{\"shoulders\":["
                + "{\"recvMs\":1,\"cx\":0.5,\"cy\":0.8,\"width\":0.4},"
                + "{\"recvMs\":2,\"cx\":0.5,\"cy\":0.8,\"width\":0},"
                + "{\"recvMs\":3,\"cx\":1.5,\"cy\":0.8,\"width\":0.4}]}");
        EventFaceService.sanitize(d);
        List<ClipShoulderDto> out = EventFaceService.readShoulders(d);
        assertThat(out).extracting(ClipShoulderDto::recvMs).containsExactly(1L);
    }

    @Test
    @DisplayName("배열이 아니면 지우고, 없으면 빈 목록")
    void nonArrayRemovedAndEmptyWhenMissing() throws Exception {
        ObjectNode d = obj("{\"faces\":5,\"shoulders\":\"x\"}");
        EventFaceService.sanitize(d);
        assertThat(d.has("faces")).isFalse();
        assertThat(d.has("shoulders")).isFalse();
        assertThat(EventFaceService.readFaces(json, null)).isEmpty();
        assertThat(EventFaceService.readShoulders(json, "깨진 json")).isEmpty();
    }

    @Test
    @DisplayName("저장된 detail 에 새 faces·shoulders 만 덮어쓰고 나머지는 유지한다")
    void overwriteKeepsRest() throws Exception {
        String stored = "{\"x\":1,\"faces\":[" + face(1000) + "]}";
        ObjectNode incoming = obj("{\"faces\":[" + face(1000) + "," + face(2000) + "],\"shoulders\":[{\"recvMs\":1,\"cx\":0.5,\"cy\":0.8,\"width\":0.4}]}");
        String merged = EventFaceService.withPointsFrom(json, stored, incoming);
        assertThat(json.readTree(merged).path("x").asInt()).isEqualTo(1);
        assertThat(EventFaceService.readFaces(json, merged)).hasSize(2);
        assertThat(EventFaceService.readShoulders(json, merged)).hasSize(1);
    }

    @Test
    @DisplayName("보관 기간이 지나면 detail 에서 얼굴·어깨 좌표만 지운다")
    void stripRemovesOnlyPoints() throws Exception {
        String stored = "{\"x\":1,\"boxes\":[],\"faces\":[" + face(1000) + "],\"shoulders\":[{\"recvMs\":1,\"cx\":0.5,\"cy\":0.8,\"width\":0.4}]}";
        String out = EventFaceService.strip(json, stored);
        assertThat(json.readTree(out).has("faces")).isFalse();
        assertThat(json.readTree(out).has("shoulders")).isFalse();
        assertThat(json.readTree(out).path("x").asInt()).isEqualTo(1);
        assertThat(EventFaceService.strip(json, null)).isNull();
    }

    @Test
    @DisplayName("좌표 배열을 뺀 크기를 잰다")
    void sizeWithoutPoints() throws Exception {
        ObjectNode d = obj("{\"label\":\"a\",\"faces\":[" + face(1000) + "]}");
        assertThat(EventFaceService.sizeWithoutPoints(json, d)).isEqualTo("{\"label\":\"a\"}".length());
    }
}
