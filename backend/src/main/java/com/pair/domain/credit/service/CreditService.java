package com.pair.domain.credit.service;

import com.pair.domain.credit.exception.InsufficientCreditException;
import com.pair.domain.credit.entity.CreditLedger;
import com.pair.domain.credit.repository.CreditLedgerRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.pair.domain.auth.repository.AuthAccountRepository;
import com.pair.global.security.CurrentUser;

/**
 * 크레딧 지급·차감. 관리자는 자가진단·AI 채팅·롤백을 확인용으로 무제한 쓴다(검사도 차감도 하지 않고 원장에도 남기지 않는다).
 * 구매·환불은 관리자도 일반 규칙을 따른다.
 */
@Service
public class CreditService {
    private final AuthAccountRepository accounts;
    private final CreditLedgerRepository ledger;
    private final int signupCredits;
    private final int attemptCost;
    private final int chatCost;
    private final int attachmentCost;
    private final int rollbackCost;
    private final int reportAskCost;

    public CreditService(AuthAccountRepository accounts, CreditLedgerRepository ledger,
            @Value("${pair.credit.signup:300}") int signupCredits,
            @Value("${pair.credit.attempt:100}") int attemptCost,
            @Value("${pair.credit.chat:5}") int chatCost,
            @Value("${pair.credit.attachment:5}") int attachmentCost,
            @Value("${pair.credit.rollback:100}") int rollbackCost,
            @Value("${pair.credit.report-ask:20}") int reportAskCost) {
        if (signupCredits <= 0 || attemptCost <= 0 || chatCost <= 0 || attachmentCost < 0 || rollbackCost <= 0 || reportAskCost <= 0) {
            throw new IllegalArgumentException("크레딧 지급량과 차감량은 양수여야 합니다.");
        }
        this.accounts = accounts;
        this.ledger = ledger;
        this.signupCredits = signupCredits;
        this.attemptCost = attemptCost;
        this.chatCost = chatCost;
        this.attachmentCost = attachmentCost;
        this.rollbackCost = rollbackCost;
        this.reportAskCost = reportAskCost;
    }

    /** 리포트 근거 질문 1번의 크레딧 */
    public int reportAskCost() {
        return reportAskCost;
    }

    /** 질문 전에 차감한다(잠그고 잔액 확인). 관리자는 면제. 차감한 원장 행의 id(면제면 null) */
    @Transactional(propagation = Propagation.MANDATORY)
    public Long chargeReportAsk(Long userId) {
        if (unlimited(userId)) return null;
        int current = check(userId, reportAskCost);
        return ledger.save(new CreditLedger(userId, -reportAskCost, current - reportAskCost, "REPORT_ASK", null, null)).getId();
    }

    /**
     * 답을 만들지 못한 질문의 크레딧을 돌려준다. 돌려준 뒤 잔액.
     * 환불 행이 돌려준 차감 행의 id 를 갖고, 같은 차감은 한 번만 돌려준다(재시도, 겹친 실패 처리는 잔액 그대로).
     * 유일 인덱스(uq_credit_ledger_refund_of)가 마지막 방어선이다.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public int refundReportAsk(Long userId, Long chargeLedgerId) {
        lock(userId);
        if (ledger.existsByRefundOfLedgerId(chargeLedgerId)) return currentBalance(userId);
        int next = Math.addExact(currentBalance(userId), reportAskCost);
        ledger.save(CreditLedger.reportAskRefund(userId, reportAskCost, next, chargeLedgerId));
        return next;
    }

    /** 크레딧 제한이 없는 회원인지 (관리자) */
    @Transactional(readOnly = true)
    public boolean isUnlimited(Long userId) {
        return unlimited(userId);
    }

    private boolean unlimited(Long userId) {
        return accounts.findById(userId).map(a -> a.getRole() == CurrentUser.Role.ADMIN).orElse(false);
    }

    @Transactional(readOnly = true)
    public int balance(Long userId) {
        return currentBalance(userId);
    }

    private int currentBalance(Long userId) {
        return ledger.findFirstByUserIdOrderByIdDesc(userId).map(CreditLedger::getBalanceAfter).orElse(0);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void grantSignup(Long userId) {
        lock(userId);
        if (ledger.findFirstByUserIdOrderByIdDesc(userId).isPresent()) {
            throw new IllegalStateException("이미 크레딧 내역이 있는 회원입니다.");
        }
        ledger.save(new CreditLedger(userId, signupCredits, signupCredits, "SIGNUP", null, null));
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void checkAttempt(Long userId) {
        if (unlimited(userId)) return;
        check(userId, attemptCost);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void chargeAttempt(Long userId, Long attemptId) {
        if (unlimited(userId)) return;
        charge(userId, attemptCost, "ATTEMPT_START", attemptId, null);
    }

    /** 질문 1번의 크레딧: 기본 질문 비용 + 새로 붙인 첨부 파일 하나당 첨부 비용 (이후 질문에 다시 들어가는 첨부는 세지 않는다) */
    public int chatTotal(int newAttachments) {
        return chatCost + attachmentCost * newAttachments;
    }

    /** AI 를 부르기 전에 잔액만 읽어 확인한다(잠금 없음). 실제 차감은 chargeChat 이 잠그고 다시 확인한다 */
    @Transactional(readOnly = true)
    public void checkChat(Long userId) {
        requireChatCredit(userId, 0);
    }

    @Transactional(readOnly = true)
    public void checkChat(Long userId, int newAttachments) {
        requireChatCredit(userId, newAttachments);
    }

    private void requireChatCredit(Long userId, int newAttachments) {
        if (unlimited(userId)) return;
        int need = chatTotal(newAttachments);
        int current = currentBalance(userId);
        if (current < need) {
            throw new InsufficientCreditException("크레딧이 부족합니다. 필요: " + need + ", 잔액: " + current);
        }
    }

    /**
     * 채팅 질문 1번의 크레딧을 AI 를 부르기 전에 차감한다(잠그고 잔액 확인, 모자라면 InsufficientCreditException).
     * 관리자는 면제(null). 차감한 원장 행의 id 를 돌려준다. 답을 저장하면 confirmChat, 못 만들면 refundChat 으로 마무리한다.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public Long holdChat(Long userId, int newAttachments) {
        if (unlimited(userId)) return null;
        int cost = chatTotal(newAttachments);
        int current = check(userId, cost);
        return ledger.save(CreditLedger.chatHold(userId, cost, current - cost)).getId();
    }

    /** 미리 차감한 행을 답이 저장된 대화(turnId)에 묶는다. holdId 가 null(면제)이면 아무것도 하지 않는다 */
    @Transactional(propagation = Propagation.MANDATORY)
    public void confirmChat(Long holdId, Long turnId) {
        if (holdId == null) return;
        findHold(holdId).confirmChatTurn(turnId);
    }

    private CreditLedger findHold(Long holdId) {
        return ledger.findById(holdId).orElseThrow(() -> new com.pair.global.error.NotFoundException("CHAT_HOLD_NOT_FOUND", "미리 차감한 행을 찾을 수 없습니다: " + holdId));
    }

    /** 답을 만들지 못한 질문의 미리 차감을 돌려준다. 같은 차감은 한 번만 돌려주고(유일 인덱스가 마지막 방어선), 이미 확정된 행은 돌려주지 않는다 */
    @Transactional(propagation = Propagation.MANDATORY)
    public void refundChat(Long userId, Long holdId) {
        if (holdId == null) return;
        lock(userId);
        CreditLedger hold = findHold(holdId);
        if (!"CHAT_HOLD".equals(hold.getReason()) || ledger.existsByRefundOfLedgerId(holdId)) return;
        int amount = -hold.getAmount();
        ledger.save(CreditLedger.chatRefund(userId, amount, Math.addExact(currentBalance(userId), amount), holdId));
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void chargeChat(Long userId, Long turnId) {
        chargeChat(userId, turnId, 0);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void chargeChat(Long userId, Long turnId, int newAttachments) {
        if (unlimited(userId)) return;
        charge(userId, chatTotal(newAttachments), "CHAT_TURN", null, turnId);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void checkRollback(Long userId) {
        if (unlimited(userId)) return;
        check(userId, rollbackCost);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void chargeRollback(Long userId, Long attemptId) {
        if (unlimited(userId)) return;
        charge(userId, rollbackCost, "ROLLBACK", attemptId, null);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void addPurchase(Long userId, int amount, Long purchaseId) {
        lock(userId);
        int next = Math.addExact(currentBalance(userId), amount);
        ledger.save(CreditLedger.purchase(userId, amount, next, "PURCHASE", purchaseId));
    }

    /** 환불할 구매분을 뺀다. 잔액이 구매한 크레딧보다 적으면 InsufficientCreditException */
    @Transactional(propagation = Propagation.MANDATORY)
    public void refundPurchase(Long userId, int amount, Long purchaseId) {
        lock(userId);
        int current = currentBalance(userId);
        if (current < amount) {
            throw new InsufficientCreditException("남은 크레딧(" + current + ")이 구매한 크레딧(" + amount + ")보다 적어 환불할 수 없습니다.");
        }
        ledger.save(CreditLedger.purchase(userId, -amount, current - amount, "PURCHASE_REFUND", purchaseId));
    }

    /** 토스가 결제 취소를 거절해 refundPurchase 로 뺐던 크레딧을 되돌린다 */
    @Transactional(propagation = Propagation.MANDATORY)
    public void undoPurchaseRefund(Long userId, int amount, Long purchaseId) {
        lock(userId);
        int next = Math.addExact(currentBalance(userId), amount);
        ledger.save(CreditLedger.purchase(userId, amount, next, "PURCHASE_REFUND_UNDO", purchaseId));
    }

    /**
     * 시즌 티어 보상을 준다. 이미 받은 시즌이면 주지 않는다(시즌 결과를 다시 만들어도 한 번만).
     * 마지막 방어는 (사용자, 시즌, 사유) 유일 인덱스(V43)다.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void grantTierReward(Long userId, int amount, int seasonId) {
        if (amount <= 0) return;
        lock(userId);
        if (ledger.findFirstByUserIdAndSeasonIdAndReason(userId, seasonId, "TIER_REWARD").isPresent()) return;
        int next = Math.addExact(currentBalance(userId), amount);
        ledger.save(CreditLedger.tierReward(userId, amount, next, seasonId));
    }

    /** 이 시즌에 받은 티어 보상(없으면 null) */
    @Transactional(readOnly = true)
    public Integer tierReward(Long userId, int seasonId) {
        return ledger.findFirstByUserIdAndSeasonIdAndReason(userId, seasonId, "TIER_REWARD").map(CreditLedger::getAmount).orElse(null);
    }

    /** 토스가 이 구매의 환불을 거절한 적이 있는지 (되돌린 기록은 구매 1건에 한 번만 남길 수 있다) */
    @Transactional(readOnly = true)
    public boolean refundWasRejected(Long purchaseId) {
        return ledger.existsByPurchaseIdAndReason(purchaseId, "PURCHASE_REFUND_UNDO");
    }

    private void charge(Long userId, int cost, String reason, Long attemptId, Long turnId) {
        int current = check(userId, cost);
        ledger.save(new CreditLedger(userId, -cost, current - cost, reason, attemptId, turnId));
    }

    private int check(Long userId, int cost) {
        lock(userId);
        int current = currentBalance(userId);
        if (current < cost) {
            throw new InsufficientCreditException("크레딧이 부족합니다. 필요: " + cost + ", 잔액: " + current);
        }
        return current;
    }

    private void lock(Long userId) {
        // All future credit mutations, including purchases, must use this lock before reading the ledger.
        accounts.lockById(userId).orElseThrow(() -> new IllegalArgumentException("없는 회원입니다."));
    }
}
