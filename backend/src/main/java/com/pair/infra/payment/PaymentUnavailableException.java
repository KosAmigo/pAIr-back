package com.pair.infra.payment;

import org.springframework.http.HttpStatus;

import com.pair.global.error.CodedException;

/** 결제 업체 상태를 확인하지 못함. 503 으로 돌려준다 */
public class PaymentUnavailableException extends CodedException {
    public PaymentUnavailableException(String message) { super(HttpStatus.SERVICE_UNAVAILABLE, "PAYMENT_UNAVAILABLE", message); }
    public PaymentUnavailableException(String message, Throwable cause) { super(HttpStatus.SERVICE_UNAVAILABLE, "PAYMENT_UNAVAILABLE", message, cause); }
}
