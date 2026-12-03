package com.pair.global.config;

import com.pair.domain.exam.service.LanAddressService;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** 실전 시험 회차 설정 (application.yml 의 pair.exam). liveViewEnabled: 감독관 실시간 영상 보기 (기본 꺼짐, 켜면 watch 시그널링을 받는다). */
@ConfigurationProperties(prefix = "pair.exam")
public record ExamProperties(
        String entryBaseUrl,
        String mailFrom,
        long autoSubmitIntervalMs,
        long snapshotRetentionDays,
        int snapshotMaxBytes,
        int maxParticipantsPerUpload,
        boolean liveViewEnabled,
        TaskExposure taskExposure) {

    /** 과제 노출 단계 기준: 이 과제를 쓴 회사 수가 warnCompanies 이상이면 노출 많음(WARN), highCompanies 이상이면 교체 필요(HIGH) */
    public record TaskExposure(int warnCompanies, int highCompanies, Auto auto) {

        public TaskExposure {
            if (warnCompanies <= 0) warnCompanies = 3;
            if (highCompanies <= warnCompanies) highCompanies = Math.max(5, warnCompanies + 1);
            if (auto == null) auto = new Auto(null);
        }
    }

    /** 실전 회차가 끝날 때마다 하는 자동 은퇴(TaskExposureAutoService). enabled: 기본 켜짐 */
    public record Auto(Boolean enabled) {

        public Auto {
            if (enabled == null) enabled = true;
        }
    }

    public ExamProperties {
        if (taskExposure == null) taskExposure = new TaskExposure(0, 0, null);
        if (entryBaseUrl == null || entryBaseUrl.isBlank()) entryBaseUrl = "https://" + LanAddressService.find().orElse("localhost") + ":5173"; // 개발 서버(npm run dev)는 HTTPS, 같은 네트워크 팀원도 열 수 있게 사내 IP
        if (mailFrom == null || mailFrom.isBlank()) mailFrom = "no-reply@pair.test";
        if (autoSubmitIntervalMs <= 0) autoSubmitIntervalMs = 2000;
        if (snapshotRetentionDays <= 0) snapshotRetentionDays = 7;
        if (snapshotMaxBytes <= 0) snapshotMaxBytes = 200_000;
        if (maxParticipantsPerUpload <= 0) maxParticipantsPerUpload = 1000;
    }

    public static ExamProperties defaults() {
        return new ExamProperties(null, null, 0, 0, 0, 0, false, null);
    }
}
