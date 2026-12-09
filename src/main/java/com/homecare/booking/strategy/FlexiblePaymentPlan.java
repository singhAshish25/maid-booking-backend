package com.homecare.booking.strategy;

import com.homecare.booking.api.ApiException;
import com.homecare.booking.model.BookingOccurrence;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.List;

/** Pay any subset of visits (one day at a time) or all of them at once. */
@Component
public class FlexiblePaymentPlan implements PaymentPlan {

    @Override
    public void validateSelection(List<BookingOccurrence> payable, List<BookingOccurrence> selected) {
        if (selected.isEmpty()) {
            throw ApiException.badRequest("Select at least one occurrence to pay");
        }
    }

    /** Once a series is partly paid, its unpaid visits stay reserved until each one starts. */
    @Override
    public LocalDateTime holdUntilAfterPayment(BookingOccurrence unpaid, LocalDateTime now) {
        return unpaid.start();
    }
}
