package com.pair.domain.credit.entity;

import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Table(name = "credit_ledger")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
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

    /** 근거 질문 환불 행이 돌려준 차감 행의 id (REPORT_ASK_REFUND 일 때만) */
    @Column(name = "refund_of_ledger_id")
    private Long refundOfLedgerId;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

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

    /** 근거 질문 차감 행 하나를 돌려주는 환불 행 */
    public static CreditLedger reportAskRefund(Long userId, int amount, int balanceAfter, Long chargeLedgerId) {
        CreditLedger entry = new CreditLedger(userId, amount, balanceAfter, "REPORT_ASK_REFUND", null, null);
        entry.refundOfLedgerId = chargeLedgerId;
        return entry;
    }

    /** 채팅 질문을 AI 호출 전에 먼저 차감한 행(대화 번호는 답을 저장할 때 confirmChatTurn 으로 채운다) */
    public static CreditLedger chatHold(Long userId, int amount, int balanceAfter) {
        return new CreditLedger(userId, -amount, balanceAfter, "CHAT_HOLD", null, null);
    }

    /** 답을 못 만든 채팅 질문의 미리 차감 행 하나를 돌려주는 환불 행 */
    public static CreditLedger chatRefund(Long userId, int amount, int balanceAfter, Long holdLedgerId) {
        CreditLedger entry = new CreditLedger(userId, amount, balanceAfter, "CHAT_REFUND", null, null);
        entry.refundOfLedgerId = holdLedgerId;
        return entry;
    }

    /** 미리 차감한 행을 답이 저장된 대화에 묶어 확정한다(CHAT_HOLD → CHAT_TURN) */
    public void confirmChatTurn(Long turnId) {
        if (!"CHAT_HOLD".equals(reason)) throw new IllegalStateException("미리 차감한 채팅 행이 아닙니다: " + reason);
        this.reason = "CHAT_TURN";
        this.turnId = turnId;
    }

    /** 시즌 티어 보상 적립 */
    public static CreditLedger tierReward(Long userId, int amount, int balanceAfter, int seasonId) {
        CreditLedger entry = new CreditLedger(userId, amount, balanceAfter, "TIER_REWARD", null, null);
        entry.seasonId = seasonId;
        return entry;
    }

}
