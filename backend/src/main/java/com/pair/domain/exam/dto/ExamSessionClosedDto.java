package com.pair.domain.exam.dto;

/** 회차를 닫았다는 알림(닫는 트랜잭션이 커밋된 뒤 받는 쪽이 처리한다) */
public record ExamSessionClosedDto(long sessionId) {}
