package com.homecare.booking.strategy;

import com.homecare.booking.model.Payment;

import java.util.Map;

/** One implementation per payment method; each one talks to its (simulated) gateway. */
public interface PaymentMethod {

    Payment.Method method();

    void validate(Map<String, String> details);

    GatewayResult charge(long amountPaise, Map<String, String> details);

    GatewayResult refund(String gatewayTxnId, long amountPaise);

    record GatewayResult(boolean success, String txnId, String failureReason) {

        public static GatewayResult ok(String txnId) {
            return new GatewayResult(true, txnId, null);
        }

        public static GatewayResult failed(String reason) {
            return new GatewayResult(false, null, reason);
        }
    }
}
