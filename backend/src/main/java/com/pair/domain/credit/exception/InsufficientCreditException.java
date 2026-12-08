package com.pair.domain.credit.exception;

import org.springframework.http.HttpStatus;

import com.pair.global.error.CodedException;

/** 크레딧이 모자람. 402 로 돌려준다 */
public class InsufficientCreditException extends CodedException {
    public InsufficientCreditException(String message) {
        super(HttpStatus.PAYMENT_REQUIRED, "INSUFFICIENT_CREDIT", message);
    }
}
