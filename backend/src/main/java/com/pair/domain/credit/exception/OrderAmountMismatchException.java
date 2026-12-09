package com.pair.domain.credit.exception;

import com.pair.global.error.BadRequestException;

/** 결제 승인 요청의 금액이 주문 금액과 다름(위변조 방지) */
public class OrderAmountMismatchException extends BadRequestException {

    public OrderAmountMismatchException() {
        super("ORDER_AMOUNT_MISMATCH", "주문 금액이 일치하지 않습니다.");
    }
}
