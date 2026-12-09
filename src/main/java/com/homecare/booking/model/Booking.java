package com.homecare.booking.model;

import com.homecare.booking.model.Maid.ServiceType;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;

/** The series a customer booked. Immutable: changes return a copy. */
public record Booking(
        String id,
        String customerId,
        String maidId,
        ServiceType serviceType,
        BookingType type,
        String recurrence,
        LocalDateTime createdAt,
        List<BookingOccurrence> occurrences) {

    public enum BookingType { INSTANT, SCHEDULED, RECURRING }

    public Booking {
        occurrences = List.copyOf(occurrences);
    }

    public Optional<BookingOccurrence> occurrence(String occurrenceId) {
        return occurrences.stream().filter(o -> o.id().equals(occurrenceId)).findFirst();
    }

    public Booking withUpdated(Collection<BookingOccurrence> changed) {
        Map<String, BookingOccurrence> byId = changed.stream()
                .collect(Collectors.toMap(BookingOccurrence::id, Function.identity()));
        List<BookingOccurrence> merged = occurrences.stream()
                .map(o -> byId.getOrDefault(o.id(), o))
                .toList();
        return new Booking(id, customerId, maidId, serviceType, type, recurrence, createdAt, merged);
    }
}
