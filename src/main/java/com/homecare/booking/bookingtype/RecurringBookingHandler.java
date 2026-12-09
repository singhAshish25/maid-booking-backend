package com.homecare.booking.bookingtype;

import com.homecare.booking.api.ApiException;
import com.homecare.booking.model.Booking.BookingType;
import com.homecare.booking.service.BookingService.BookingRequest;
import com.homecare.booking.service.BookingService.Recurrence;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * Weekly pattern, e.g. every weekday at 9am or every Sunday, until an end date or for a number of visits.
 * Expanded once, at booking time, into concrete visits; past dates are skipped.
 */
@Component
public class RecurringBookingHandler implements BookingTypeHandler {

    public static final int MAX_OCCURRENCES = 30;

    @Override
    public BookingType type() {
        return BookingType.RECURRING;
    }

    @Override
    public List<TimeSlot> resolveSlots(BookingRequest request, LocalDateTime now) {
        Recurrence rule = request.recurrence();
        validate(rule);
        LocalDate lastDate = rule.endDate() != null ? rule.endDate() : rule.startDate().plusWeeks(MAX_OCCURRENCES);
        List<TimeSlot> slots = new ArrayList<>();
        for (LocalDate date = rule.startDate(); !date.isAfter(lastDate) && !limitReached(rule, slots);
             date = date.plusDays(1)) {
            LocalDateTime start = date.atTime(rule.startTime());
            if (rule.daysOfWeek().contains(date.getDayOfWeek()) && start.isAfter(now)) {
                slots.add(TimeSlot.of(start, request.durationMinutes()));
            }
        }
        if (slots.isEmpty()) {
            throw ApiException.badRequest("Recurrence produces no future visits");
        }
        return slots;
    }

    private boolean limitReached(Recurrence rule, List<TimeSlot> slots) {
        return rule.occurrences() != null && slots.size() >= rule.occurrences();
    }

    private void validate(Recurrence rule) {
        if (rule == null) {
            throw ApiException.badRequest("recurrence is required for RECURRING bookings");
        }
        if (rule.daysOfWeek() == null || rule.daysOfWeek().isEmpty()
                || rule.startTime() == null || rule.startDate() == null) {
            throw ApiException.badRequest("recurrence needs daysOfWeek, startTime and startDate");
        }
        if ((rule.endDate() == null) == (rule.occurrences() == null)) {
            throw ApiException.badRequest("recurrence needs exactly one of endDate or occurrences");
        }
        if (rule.occurrences() != null && (rule.occurrences() < 1 || rule.occurrences() > MAX_OCCURRENCES)) {
            throw ApiException.badRequest("occurrences must be between 1 and " + MAX_OCCURRENCES);
        }
        if (rule.endDate() != null && rule.endDate().isBefore(rule.startDate())) {
            throw ApiException.badRequest("endDate must not be before startDate");
        }
    }
}
