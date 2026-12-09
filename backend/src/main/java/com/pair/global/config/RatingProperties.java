package com.pair.global.config;

import java.time.Instant;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 자가진단 MMR 수치 (application.yml 의 pair.rating, pAIr-docs 기획/자가진단_MMR_티어_기획안.md §4·§5·§9.3).
 * 모두 기존 응시 기록을 다시 돌려 보정할 값이라 코드가 아니라 설정에 둔다.
 *
 * @param initial            처음 MMR
 * @param kPlacement         배치 중(반영 응시 placementCount 회까지) K
 * @param kMid               그다음 midUntil 회까지 K
 * @param kLate              그 뒤 K
 * @param placementCount     배치 횟수
 * @param midUntil           중간 K 를 쓰는 마지막 반영 횟수
 * @param seasonBoostK       시즌 첫 반영 응시 seasonBoostCount 회의 K (배치 중이면 배치 K 그대로)
 * @param seasonBoostCount   시즌 초반 큰 K 를 쓰는 횟수
 * @param priorWeight        과제 평균 베이지안 보정 인원 m
 * @param priorMean          응시 기록이 하나도 없을 때의 전체 평균 점수 μ (0~100)
 * @param scoreClamp         평균 점수를 [scoreClamp, 1 - scoreClamp] 로 자른다
 * @param resetFactor        새 시즌 MMR = initial + (지난 MMR - initial) × resetFactor
 * @param seasonStart        시즌 1 시작 시각
 * @param seasonDays         시즌 길이(일)
 * @param tierRewards        시즌이 끝날 때 티어별 보상 크레딧(순위가 있는 사람만). 없는 티어는 0
 * @param recommendTarget    과제 추천의 목표 기대 점수(0~1). 내 MMR 로 이 점수쯤 받을 과제를 권한다(조금 어려운 과제)
 * @param taskTierMinRated   과제 목록에 과제 티어를 보이는 최소 첫 응시 수(그보다 적으면 티어 없음, "배치 중")
 */
@ConfigurationProperties(prefix = "pair.rating")
public record RatingProperties(double initial, double kPlacement, double kMid, double kLate,
                               int placementCount, int midUntil, double seasonBoostK, int seasonBoostCount,
                               double priorWeight, double priorMean, double scoreClamp, double resetFactor,
                               Instant seasonStart, int seasonDays, java.util.Map<String, Integer> tierRewards,
                               double recommendTarget, int taskTierMinRated) {

    public RatingProperties {
        if (initial <= 0) initial = 1500;
        if (kPlacement <= 0) kPlacement = 120;
        if (kMid <= 0) kMid = 60;
        if (kLate <= 0) kLate = 40;
        if (placementCount <= 0) placementCount = 5;
        if (midUntil <= 0) midUntil = 30;
        if (seasonBoostK <= 0) seasonBoostK = 100;
        if (seasonBoostCount < 0) seasonBoostCount = 3;
        if (priorWeight < 0) priorWeight = 10;
        if (priorMean <= 0 || priorMean >= 100) priorMean = 60;
        if (scoreClamp <= 0 || scoreClamp >= 0.5) scoreClamp = 0.01;
        if (resetFactor < 0 || resetFactor > 1) resetFactor = 0.5;
        if (seasonStart == null) seasonStart = Instant.parse("2026-11-29T15:00:00Z"); // 2026-11-30 00:00 KST
        if (seasonDays <= 0) seasonDays = 21;
        if (tierRewards == null) tierRewards = java.util.Map.of("CHALLENGER", 300, "MASTER", 200, "DIAMOND", 150, "PLATINUM", 100,
                "GOLD", 70, "SILVER", 50, "BRONZE", 30);
        if (recommendTarget <= 0 || recommendTarget >= 1) recommendTarget = 0.6;
        if (taskTierMinRated <= 0) taskTierMinRated = 5;
    }
}
