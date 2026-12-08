package com.pair.domain.credit.controller;

import com.pair.domain.credit.dto.BalanceResponse;
import com.pair.domain.credit.dto.ConfirmRequest;
import com.pair.domain.credit.dto.CreatePurchaseRequest;
import com.pair.domain.credit.dto.LedgerResponse;
import com.pair.domain.credit.dto.ProductResponse;
import com.pair.domain.credit.dto.PurchaseResponse;
import com.pair.domain.credit.entity.CreditLedger;
import com.pair.domain.credit.repository.CreditLedgerRepository;
import com.pair.domain.credit.service.CreditPurchaseService;
import com.pair.domain.credit.service.CreditService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;

import java.util.List;
import java.util.Map;
import java.util.function.Function;

import com.pair.global.error.BadRequestException;
import java.util.stream.Collectors;
import jakarta.validation.Valid;

import com.pair.global.security.CurrentUser;
import com.pair.domain.attempt.entity.ChatTurn;
import com.pair.domain.attempt.repository.ChatTurnRepository;

@RestController
@RequestMapping("/api/credits")
@RequiredArgsConstructor
@Tag(name = "크레딧", description = "크레딧 잔액, 상품, 구매, 환불, 사용 내역")
public class CreditController {
    private final CreditService credits;
    private final CreditPurchaseService purchases;
    private final CreditLedgerRepository ledger;
    private final ChatTurnRepository turns;

    @Operation(summary = "크레딧 잔액 조회")
    @GetMapping
    public BalanceResponse balance(CurrentUser user) {
        return new BalanceResponse(credits.balance(user.userId()), credits.isUnlimited(user.userId()));
    }

    @Operation(summary = "크레딧 상품 목록 조회")
    @GetMapping("/products")
    public List<ProductResponse> products(@SuppressWarnings("unused") /* 로그인 필수(401)용 */ CurrentUser user) {
        return purchases.products();
    }

    @Operation(summary = "크레딧 구매 주문 생성")
    @PostMapping("/purchases")
    public PurchaseResponse create(CurrentUser user, @Valid @RequestBody CreatePurchaseRequest request) {
        return purchases.create(user.userId(), request.credits());
    }

    @Operation(summary = "결제 승인 확정")
    @PostMapping("/purchases/{orderId}/confirm")
    public PurchaseResponse confirm(CurrentUser user, @PathVariable String orderId,
                                                       @Valid @RequestBody ConfirmRequest request) {
        return purchases.confirm(user.userId(), orderId, request.paymentKey(), request.amount());
    }

    @Operation(summary = "결제 주문 상태 복구")
    @PostMapping("/purchases/{orderId}/recover")
    public PurchaseResponse recover(CurrentUser user, @PathVariable String orderId) {
        return purchases.recover(user.userId(), orderId);
    }

    @Operation(summary = "결제 대기 주문 취소")
    @PostMapping("/purchases/{orderId}/cancel")
    public PurchaseResponse cancel(CurrentUser user, @PathVariable String orderId) {
        return purchases.cancelReady(user.userId(), orderId);
    }

    @Operation(summary = "크레딧 구매 환불")
    @PostMapping("/purchases/{orderId}/refund")
    public PurchaseResponse refund(CurrentUser user, @PathVariable String orderId) {
        return purchases.refund(user.userId(), orderId);
    }

    @Operation(summary = "크레딧 구매 내역 조회(페이지)")
    @GetMapping("/purchases")
    public Page<PurchaseResponse> history(CurrentUser user,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
        validatePage(page, size);
        return purchases.history(user.userId(), page, size);
    }

    @Operation(summary = "크레딧 사용 내역 조회(페이지)")
    @GetMapping("/ledger")
    public Page<LedgerResponse> ledger(CurrentUser user, @RequestParam(defaultValue = "0") int page,
                                   @RequestParam(defaultValue = "20") int size) {
        validatePage(page, size);
        Page<CreditLedger> entries = ledger.findByUserIdOrderByIdDesc(user.userId(), PageRequest.of(page, size));
        List<Long> turnIds = entries.getContent().stream().map(CreditLedger::getTurnId)
                .filter(java.util.Objects::nonNull).distinct().toList();
        Map<Long, ChatTurn> turnMap = turns.findAllById(turnIds).stream()
                .collect(Collectors.toMap(ChatTurn::getId, Function.identity()));
        return entries.map(entry -> LedgerResponse.from(entry, turnMap));
    }

    private static void validatePage(int page, int size) {
        if (page < 0 || size < 1 || size > 100) throw new BadRequestException("페이지 또는 크기가 올바르지 않습니다.");
    }
}
