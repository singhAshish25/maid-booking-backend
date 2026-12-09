package com.homecare.booking.bookingtype;

import com.homecare.booking.model.Booking.BookingType;
import com.homecare.booking.service.BookingService.BookingRequest;

import java.time.LocalDateTime;
import java.util.List;

/** Turns a booking request into the visits it asks for. Adding a type = one enum constant + one handler. */
public interface BookingTypeHandler {

    BookingType type();

    List<TimeSlot> resolveSlots(BookingRequest request, LocalDateTime now);

    record TimeSlot(LocalDateTime start, LocalDateTime end) {

        public static TimeSlot of(LocalDateTime start, int durationMinutes) {
            return new TimeSlot(start, start.plusMinutes(durationMinutes));
        }
    }
}
