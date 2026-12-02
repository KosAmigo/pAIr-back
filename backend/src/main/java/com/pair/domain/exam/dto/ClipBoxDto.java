package com.pair.domain.exam.dto;

/**
 * 추론 서버가 물체(태블릿·메모·스마트워치)를 찾은 박스 하나. 좌표는 프레임 비율(0~1),
 * recvMs 는 검출 프레임의 시각(ms, 이벤트 startedAtMs 와 같은 시계)이다.
 */
public record ClipBoxDto(long recvMs, double x0, double y0, double x1, double y1, double score) {}
