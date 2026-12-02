package com.pair.domain.taskstar.dto;

import java.util.List;

/**
 * 과제 별점 팝업 (GET /api/tasks/{code}/stars). count 는 전체 별점 수, average 는 전체 평균(소수 한 자리, 없으면 null).
 * buckets 는 점수 구간 5개(0~19, 20~39, 40~59, 60~79, 80~100)를 항상 순서대로 담고, 사람이 없는 구간의 average 는 null.
 */
public record TaskStarDetailResponse(int count, Double average, List<Bucket> buckets) {

    public record Bucket(int from, int to, int count, Double average) {}
}
