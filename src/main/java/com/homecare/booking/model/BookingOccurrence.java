package com.homecare.booking.model;

import com.homecare.booking.api.ApiException;

import java.time.LocalDateTime;

/** One visit of a booking: priced, paid and cancelled on its own. */
public record BookingOccurrence(
        String id,
        String bookingId,
        LocalDateTime start,
        LocalDateTime end,
        long pricePaise,
        Status status) {

    public enum Status {
        PENDING_PAYMENT, PAYING, CONFIRMED, CANCELLING, CANCELLED, EXPIRED;

        /** The whole state machine. PAYING and CANCELLING are claims that stop double pay and double refund. */
        public boolean canMoveTo(Status to) {
            return switch (this) {
                case PENDING_PAYMENT -> to == PAYING || to == CANCELLED;
                case PAYING -> to == CONFIRMED || to == PENDING_PAYMENT || to == EXPIRED;
                case CONFIRMED -> to == CANCELLING;
                case CANCELLING -> to == CANCELLED || to == CONFIRMED;
                case CANCELLED, EXPIRED -> false;
            };
        }
    }

    public BookingOccurrence moveTo(Status to) {
        if (!status.canMoveTo(to)) {
            throw ApiException.conflict("Occurrence " + id + " cannot move from " + status + " to " + to);
        }
        return new BookingOccurrence(id, bookingId, start, end, pricePaise, to);
    }

    public boolean hasStarted(LocalDateTime now) {
        return !now.isBefore(start);
    }
}
