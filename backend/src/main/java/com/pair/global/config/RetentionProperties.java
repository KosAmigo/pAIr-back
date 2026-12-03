package com.pair.global.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 기록 보관 기간 (application.yml 의 pair.retention). 감독 사진 보관은 ExamProperties·VisionProperties 가 따로 맡는다.
 *
 * @param withdrawnRecordDays 탈퇴한 회원의 응시 기록(채팅·편집 코드·채점 설명 등 내용)을 탈퇴 뒤 이 기간 동안 보관한다. 0 이하이면 365일(1년)
 * @param participantRecordDays 실전 응시자의 이름·이메일·응시 내용을 회차 종료(취소) 뒤 이 기간 동안 보관한다(입장 동의문의 \"1년 보관\"). 0 이하이면 365일
 */
@ConfigurationProperties(prefix = "pair.retention")
public record RetentionProperties(int withdrawnRecordDays, int participantRecordDays) {

    public RetentionProperties {
        if (withdrawnRecordDays <= 0) withdrawnRecordDays = 365;
        if (participantRecordDays <= 0) participantRecordDays = 365;
    }
}
