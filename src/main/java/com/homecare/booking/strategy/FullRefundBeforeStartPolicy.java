package com.homecare.booking.strategy;

import com.homecare.booking.model.BookingOccurrence;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;

/** Full refund of whatever is still unrefunded, as long as the visit has not started. No penalty. */
@Component
public class FullRefundBeforeStartPolicy implements RefundPolicy {

    @Override
    public long refundPaise(BookingOccurrence occurrence, long paidPaise, long alreadyRefundedPaise,
                            LocalDateTime now) {
        if (occurrence.hasStarted(now)) {
            return 0;
        }
        return Math.max(0, paidPaise - alreadyRefundedPaise);
    }
}
