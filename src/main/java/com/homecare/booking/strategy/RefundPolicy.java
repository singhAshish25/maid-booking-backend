package com.homecare.booking.strategy;

import com.homecare.booking.model.BookingOccurrence;

import java.time.LocalDateTime;

public interface RefundPolicy {

    long refundPaise(BookingOccurrence occurrence, long paidPaise, long alreadyRefundedPaise, LocalDateTime now);
}
