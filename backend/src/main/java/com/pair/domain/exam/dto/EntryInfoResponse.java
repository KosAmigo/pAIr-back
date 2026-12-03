package com.pair.domain.exam.dto;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import com.pair.domain.exam.entity.ExamSession;

/**
 * companyName: 회차를 연 회사 이름 (입장권·대기실·시험 화면 머리에 보인다).
 * submittedAt: 모든 과제를 제출한 시각. 과제별 제출 여부는 tasks.
 * name·email·companyName: 취소됐거나 종료 + 유예가 지난 시험에서는 null (끝난 시험의 링크로 개인정보를 보여 주지 않는다).
 * linkExpired: 시험 중 연결이 끊긴 뒤 유예(5분) 안에 돌아오지 않아 입장 링크가 만료됨.
 */
public record EntryInfoResponse(String sessionTitle, String companyName, String name, String email, Instant startsAt, Instant endsAt, Instant serverNow,
        ExamSession.Phase phase, boolean proctoring, boolean consented, Instant startedAt, Instant submittedAt,
        List<String> taskIds, Map<String, String> attempts, List<TaskStatusDto> tasks, boolean linkExpired,
        /* 이 회차가 서버 추론 감독을 요구하는지 (회차 플래그와 감독 사용). 백엔드 스위치나 추론 서버 상태와 무관하다. 거짓이면 기존 PC 분석 경로를 쓴다 */
        boolean serverVision,
        /* 서버 추론을 요구하는 회차에서, 지금 추론 서버가 준비됐는지 (백엔드 스위치 켜짐 + readyz 정상). false 면 입장 API 가 503 으로 거절한다. 요구하지 않는 회차는 항상 false */
        boolean serverVisionReady,
        /* 이 회차가 요구하는 동의 문구 버전 (서버 추론이면 v3, 아니면 v2) */
        String consentVersionRequired) {}
