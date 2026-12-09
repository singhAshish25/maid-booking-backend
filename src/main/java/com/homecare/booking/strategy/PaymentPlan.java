package com.homecare.booking.strategy;

import com.homecare.booking.model.BookingOccurrence;

import java.time.LocalDateTime;
import java.util.List;

/** Decides which visits one payment may cover, and how long unpaid visits stay held after a payment. */
public interface PaymentPlan {

    void validateSelection(List<BookingOccurrence> payable, List<BookingOccurrence> selected);

    LocalDateTime holdUntilAfterPayment(BookingOccurrence unpaid, LocalDateTime now);
}
