package com.pair.domain.rating.entity;

/**
 * MMR 티어와 목표 누적 상위 비율 (기획안 §5.1). 위에서부터 차례로, cumulative 는 "상위 몇 %까지"(0~1).
 * 브론즈는 나머지 전부.
 */
public enum Tier {
    CHALLENGER("챌린저", 0.0001),
    MASTER("마스터", 0.0113),
    DIAMOND("다이아몬드", 0.0615),
    PLATINUM("플래티넘", 0.2858),
    GOLD("골드", 0.5672),
    SILVER("실버", 0.8175),
    BRONZE("브론즈", 1.0);

    private final String label;
    private final double cumulative;

    Tier(String label, double cumulative) {
        this.label = label;
        this.cumulative = cumulative;
    }

    public String label() { return label; }
    public double cumulative() { return cumulative; }

    /** 상위 비율(나보다 높은 사람 수 + 1) / 전체 → 티어. 동점은 같은 상위 비율이라 같은 티어 */
    public static Tier ofTopFraction(double topFraction) {
        for (Tier t : values()) if (topFraction <= t.cumulative + 1e-12) return t;
        return BRONZE;
    }
}
