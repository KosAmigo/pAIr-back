package com.pair.domain.exam.dto;

/** 웹캠 프레임에서 잰 어깨 중심(cx, cy)과 너비. 프레임 비율(0~1), recvMs 는 ClipFaceDto 와 같은 시계 */
public record ClipShoulderDto(long recvMs, double cx, double cy, double width) {}
