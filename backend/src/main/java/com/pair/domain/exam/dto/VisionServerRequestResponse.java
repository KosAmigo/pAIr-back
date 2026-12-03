package com.pair.domain.exam.dto;

import java.time.Instant;

/** 관리자 콘솔의 추론 서버 켜기 요청 한 줄. handled 는 서버가 준비됨이 되어 자동 처리됨인지, notifiedAt 은 회차 생성자에게 준비 메일을 보낸 시각(안 보냈으면 null) */
public record VisionServerRequestResponse(Long sessionId, String companyName, String sessionTitle, Instant startsAt, Instant requestedAt,
        boolean handled, Instant notifiedAt) {}
