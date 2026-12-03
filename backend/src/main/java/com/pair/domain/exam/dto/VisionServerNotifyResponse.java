package com.pair.domain.exam.dto;

import java.time.Instant;

/** 추론 서버 준비 알림을 보낸 결과: 보낸 시각 */
public record VisionServerNotifyResponse(Long sessionId, Instant notifiedAt) {}
