package com.pair.domain.credit.entity;

import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name = "credit_ledger")
public class CreditLedger {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "ledger_id")
    private Long id;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Column(nullable = false)
    private int amount;

    @Column(name = "balance_after", nullable = false)
    private int balanceAfter;

    @Column(nullable = false, length = 20)
    private String reason;

    @Column(name = "attempt_id")
    private Long attemptId;

    @Column(name = "turn_id")
    private Long turnId;

    @Column(name = "purchase_id")
    private Long purchaseId;

    /** 티어 보상의 시즌 번호(TIER_REWARD 일 때만) */
    @Column(name = "season_id")
    private Integer seasonId;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    protected CreditLedger() {}

    public CreditLedger(Long userId, int amount, int balanceAfter, String reason, Long attemptId, Long turnId) {
        this.userId = userId;
        this.amount = amount;
        this.balanceAfter = balanceAfter;
        this.reason = reason;
        this.attemptId = attemptId;
        this.turnId = turnId;
        this.createdAt = Instant.now();
    }

    public static CreditLedger purchase(Long userId, int amount, int balanceAfter, String reason, Long purchaseId) {
        CreditLedger entry = new CreditLedger(userId, amount, balanceAfter, reason, null, null);
        entry.purchaseId = purchaseId;
        return entry;
    }

    /** 시즌 티어 보상 적립 */
    public static CreditLedger tierReward(Long userId, int amount, int balanceAfter, int seasonId) {
        CreditLedger entry = new CreditLedger(userId, amount, balanceAfter, "TIER_REWARD", null, null);
        entry.seasonId = seasonId;
        return entry;
    }

    public Long getId() { return id; }
    public Integer getSeasonId() { return seasonId; }
    public int getBalanceAfter() { return balanceAfter; }
    public int getAmount() { return amount; }
    public String getReason() { return reason; }
    public Long getAttemptId() { return attemptId; }
    public Long getTurnId() { return turnId; }
    public Long getPurchaseId() { return purchaseId; }
    public Instant getCreatedAt() { return createdAt; }
}
