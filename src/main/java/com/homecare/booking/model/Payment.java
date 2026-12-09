package com.homecare.booking.model;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Append-only money record for one occurrence. A refund is a new REFUND row, never an update. */
public record Payment(
        String id,
        String bookingId,
        String occurrenceId,
        Type type,
        Method method,
        long amountPaise,
        Result result,
        String gatewayTxnId,
        String refersToPaymentId,
        String failureReason,
        LocalDateTime createdAt) {

    public enum Type { PAYMENT, REFUND }

    public enum Method { UPI }

    public enum Result { SUCCESS, FAILED }

    public enum PaymentStatus { UNPAID, PAID, PARTIALLY_REFUNDED, REFUNDED }

    public static Payment charge(String bookingId, String occurrenceId, Method method, long amountPaise,
                                 Result result, String gatewayTxnId, String failureReason, LocalDateTime at) {
        return new Payment(UUID.randomUUID().toString(), bookingId, occurrenceId, Type.PAYMENT, method,
                amountPaise, result, gatewayTxnId, null, failureReason, at);
    }

    public static Payment refundOf(Payment original, long amountPaise, String gatewayTxnId, LocalDateTime at) {
        return new Payment(UUID.randomUUID().toString(), original.bookingId(), original.occurrenceId(), Type.REFUND,
                original.method(), amountPaise, Result.SUCCESS, gatewayTxnId, original.id(), null, at);
    }

    public static long total(List<Payment> rows, String occurrenceId, Type type) {
        return rows.stream()
                .filter(p -> p.occurrenceId().equals(occurrenceId) && p.type() == type && p.result() == Result.SUCCESS)
                .mapToLong(Payment::amountPaise)
                .sum();
    }

    public static Optional<Payment> originalPayment(List<Payment> rows, String occurrenceId) {
        return rows.stream()
                .filter(p -> p.occurrenceId().equals(occurrenceId) && p.type() == Type.PAYMENT
                        && p.result() == Result.SUCCESS)
                .findFirst();
    }

    public static PaymentStatus statusOf(long paidPaise, long refundedPaise) {
        if (paidPaise == 0) {
            return PaymentStatus.UNPAID;
        }
        if (refundedPaise == 0) {
            return PaymentStatus.PAID;
        }
        return refundedPaise >= paidPaise ? PaymentStatus.REFUNDED : PaymentStatus.PARTIALLY_REFUNDED;
    }
}
