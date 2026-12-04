package com.pair.domain.task.dto;

import java.util.List;

/**
 * 개발 과제의 업무 티켓(출력 비교형): 응시자가 시험 지문이 아니라 업무 티켓으로 받는다. 과제 settings 의 ticket 칸이고 응시자·콘솔 과제 응답에 실린다.
 * key 는 PAIR-213 꼴, status 는 "진행 중", priority 는 낮음·보통·높음, requester 는 "박민호(운영지원팀)" 꼴, assignee 는 "나", due 는 "오늘".
 * background 는 업무 배경 문단, acceptance 는 수용 기준 체크리스트(결함 위치나 고칠 방법은 쓰지 않는다), links 는 함께 볼 업무 자료 경로
 */
public record TicketDto(String key, String title, String status, String priority, String requester, String assignee, String due,
        List<String> background, List<String> acceptance, List<String> links) {}
