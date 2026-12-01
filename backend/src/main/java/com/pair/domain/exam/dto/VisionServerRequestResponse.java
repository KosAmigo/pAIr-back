package com.pair.domain.exam.dto;

import java.time.Instant;

/** 관리자 콘솔의 추론 서버 켜기 요청 한 줄. handled 는 서버가 준비됨이 되어 자동 처리됨인지 */
public record VisionServerRequestResponse(Long sessionId, String companyName, String sessionTitle, Instant startsAt, Instant requestedAt,
        boolean handled) {}
