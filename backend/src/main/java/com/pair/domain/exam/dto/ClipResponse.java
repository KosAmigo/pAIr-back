package com.pair.domain.exam.dto;

import java.time.Instant;
import java.util.List;

/**
 * status: READY(승격 끝·사진 있음) / PENDING(승격 전, availableAt 이후에 다시 열면 됨, frames 는 빈 배열) /
 * EXPIRED(보관 기간이 지나 사진이 없음) / NONE(사진을 만들 수 없음: 서버 추론이 아닌 회차의 이벤트·감독 중단 이벤트·묶음 유실)
 *
 * startedAtMs: 이벤트 시작 시각(에포크 ms). 사진의 시각은 startedAtMs + frames[].offsetMs 이고, boxes[].recvMs 도 같은 시계라서 서로 비교할 수 있다.
 * boxes: 추론 서버가 물체(태블릿·메모·스마트워치)를 찾은 박스 목록(좌표 0~1 비율, 최대 16개). 없으면 빈 배열.
 * faces: 웹캠 이벤트에서 찾은 얼굴(박스·귀·고개 각도, 최대 48개). shoulders: 어깨 중심·너비(최대 16개). 둘 다 recvMs 는 boxes 와 같은 시계.
 *   사진이 지워졌거나 아직 없는 상태(READY 가 아님)에서는 빈 배열이다. 없으면 빈 배열.
 */
public record ClipResponse(Long eventId, String status, Instant availableAt, List<ClipFrameDto> frames,
        long startedAtMs, List<ClipBoxDto> boxes, List<ClipFaceDto> faces, List<ClipShoulderDto> shoulders) {}
