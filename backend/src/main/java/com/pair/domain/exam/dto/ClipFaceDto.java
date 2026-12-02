package com.pair.domain.exam.dto;

/**
 * 추론 서버가 웹캠 프레임에서 찾은 얼굴 하나. 좌표는 프레임 비율(0~1), recvMs 는 검출 프레임의 시각(ms, 이벤트 startedAtMs 와 같은 시계).
 * 같은 recvMs 에 얼굴이 여러 개일 수 있다. yaw·pitch(도)와 귀는 못 구했으면 null.
 */
public record ClipFaceDto(long recvMs, double x0, double y0, double x1, double y1, Double yaw, Double pitch,
        ClipPointDto leftEar, ClipPointDto rightEar) {}
