package com.homecare.booking.repository;

import com.homecare.booking.api.ApiException;
import com.homecare.booking.model.Booking;
import org.springframework.stereotype.Repository;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.UnaryOperator;

@Repository
public class BookingRepository {

    private final Map<String, Booking> bookings = new ConcurrentHashMap<>();

    public Booking save(Booking booking) {
        bookings.put(booking.id(), booking);
        return booking;
    }

    public Optional<Booking> findById(String id) {
        return Optional.ofNullable(bookings.get(id));
    }

    /**
     * Atomic read-modify-write of one booking. If the change throws, nothing is stored.
     * The change must be pure (no gateway calls) because it runs inside the map's lock.
     */
    public Booking update(String id, UnaryOperator<Booking> change) {
        Booking updated = bookings.computeIfPresent(id, (key, current) -> change.apply(current));
        if (updated == null) {
            throw ApiException.notFound("Booking " + id + " not found");
        }
        return updated;
    }
}
