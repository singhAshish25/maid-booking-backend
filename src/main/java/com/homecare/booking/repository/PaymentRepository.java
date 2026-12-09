package com.homecare.booking.repository;

import com.homecare.booking.model.Payment;
import org.springframework.stereotype.Repository;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Append-only: payment rows are never updated or deleted. */
@Repository
public class PaymentRepository {

    private final Map<String, List<Payment>> paymentsByBooking = new ConcurrentHashMap<>();

    public void appendAll(List<Payment> rows) {
        rows.forEach(row -> paymentsByBooking.compute(row.bookingId(), (id, existing) -> {
            List<Payment> copy = existing == null ? new ArrayList<>() : new ArrayList<>(existing);
            copy.add(row);
            return List.copyOf(copy);
        }));
    }

    public List<Payment> findByBookingId(String bookingId) {
        return paymentsByBooking.getOrDefault(bookingId, List.of());
    }
}
