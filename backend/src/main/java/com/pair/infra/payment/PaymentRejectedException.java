package com.pair.infra.payment;

import com.pair.global.error.ConflictException;

public class PaymentRejectedException extends ConflictException {
    public PaymentRejectedException(String message) { super("PAYMENT_REJECTED", message); }
}
