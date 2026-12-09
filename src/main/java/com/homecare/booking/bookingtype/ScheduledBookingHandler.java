package com.homecare.booking.bookingtype;

import com.homecare.booking.api.ApiException;
import com.homecare.booking.model.Booking.BookingType;
import com.homecare.booking.service.BookingService.BookingRequest;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.List;

/** One visit at the date and time the customer picked. */
@Component
public class ScheduledBookingHandler implements BookingTypeHandler {

    @Override
    public BookingType type() {
        return BookingType.SCHEDULED;
    }

    @Override
    public List<TimeSlot> resolveSlots(BookingRequest request, LocalDateTime now) {
        if (request.startDateTime() == null) {
            throw ApiException.badRequest("startDateTime is required for SCHEDULED bookings");
        }
        return List.of(TimeSlot.of(request.startDateTime(), request.durationMinutes()));
    }
}
