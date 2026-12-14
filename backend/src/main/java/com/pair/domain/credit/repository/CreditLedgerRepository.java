package com.pair.domain.credit.repository;

import com.pair.domain.credit.entity.CreditLedger;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

public interface CreditLedgerRepository extends JpaRepository<CreditLedger, Long> {
    Optional<CreditLedger> findFirstByUserIdOrderByIdDesc(Long userId);
    Page<CreditLedger> findByUserIdOrderByIdDesc(Long userId, Pageable pageable);
    boolean existsByPurchaseIdAndReason(Long purchaseId, String reason);
    boolean existsByRefundOfLedgerId(Long refundOfLedgerId);

    /** 미리 차감만 되고 확정도 환불도 안 된 채 오래 남은 채팅 행(서버가 죽거나 응답이 끊긴 경우) */
    @org.springframework.data.jpa.repository.Query("""
            select l from CreditLedger l
            where l.reason = 'CHAT_HOLD' and l.createdAt < :before
              and not exists (select 1 from CreditLedger r where r.refundOfLedgerId = l.id)
            order by l.id asc
            """)
    java.util.List<CreditLedger> findStaleChatHolds(@org.springframework.data.repository.query.Param("before") java.time.Instant before,
            Pageable pageable);

    /** 이 사용자가 이 시즌 보상을 이미 받았는지 / 받은 보상 */
    java.util.Optional<CreditLedger> findFirstByUserIdAndSeasonIdAndReason(Long userId, Integer seasonId, String reason);

    /** 관리자 회원 목록: 회원별 현재 잔액(마지막 원장 행의 잔액) */
    @SuppressWarnings("unused") // 스프링 데이터가 구현하는 조회 결과 인터페이스
    interface UserBalance {
        Long getUserId();
        int getBalance();
    }

    @org.springframework.data.jpa.repository.Query("""
            select l.userId as userId, l.balanceAfter as balance from CreditLedger l
            where l.id in (select max(x.id) from CreditLedger x where x.userId in :userIds group by x.userId)
            """)
    java.util.List<UserBalance> findBalancesOfUsers(@org.springframework.data.repository.query.Param("userIds") java.util.Collection<Long> userIds);
}
