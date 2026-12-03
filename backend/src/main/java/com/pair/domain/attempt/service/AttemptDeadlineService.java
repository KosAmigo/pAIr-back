package com.pair.domain.attempt.service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import com.pair.domain.attempt.entity.Attempt;
import com.pair.domain.attempt.repository.AttemptRepository;
import com.pair.domain.exam.repository.ExamParticipantRepository;
import com.pair.global.error.CodedException;

import lombok.RequiredArgsConstructor;

/**
 * 실전 시험의 마감 확인. 회차 종료 시각 + 유예가 지나면 저장·실행·채팅 요청을 거절한다.
 * 유예는 화면이 시간 종료 때 마지막 저장을 보내는 시간(프런트는 최대 3초 기다린다)과 네트워크 지연을 위한 것이다.
 * 자가진단 응시에는 회차가 없어서 확인하지 않는다.
 */
@Service
@RequiredArgsConstructor
public class AttemptDeadlineService {

    /** 종료 시각 뒤에도 요청을 받아 주는 시간 */
    public static final Duration GRACE = Duration.ofSeconds(10);
    public static final String CODE = "EXAM_TIME_OVER";

    private final AttemptRepository records;
    private final ExamParticipantRepository participants;
    private final Clock clock;

    /** 마감 + 유예가 지났으면 EXAM_TIME_OVER(409). 실전이 아니거나 회차를 못 찾으면 통과시킨다 */
    public void requireOpen(String attemptId) {
        Instant endsAt = endsAt(attemptId);
        if (endsAt != null && clock.instant().isAfter(endsAt.plus(GRACE))) {
            throw new CodedException(HttpStatus.CONFLICT, CODE, "시험 시간이 끝나 더 이상 저장·실행·질문을 할 수 없습니다.");
        }
    }

    private Instant endsAt(String attemptId) {
        long id;
        try {
            id = Long.parseLong(attemptId);
        } catch (NumberFormatException e) {
            return null;
        }
        return records.findById(id)
                .filter(a -> a.getMode() == Attempt.Mode.LIVE && a.getParticipantId() != null)
                .flatMap(a -> participants.findSessionEndsAt(a.getParticipantId()))
                .orElse(null);
    }
}
