package com.homecare.booking.api;

import com.homecare.booking.model.Booking;
import com.homecare.booking.model.Payment;
import com.homecare.booking.service.BookingService;
import com.homecare.booking.service.BookingService.BookingRequest;
import com.homecare.booking.service.BookingService.BookingView;
import com.homecare.booking.service.BookingService.CancelResult;
import com.homecare.booking.service.PaymentService;
import com.homecare.booking.service.PaymentService.PaymentResult;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/bookings")
public class BookingController {

    private final BookingService bookingService;
    private final PaymentService paymentService;

    public BookingController(BookingService bookingService, PaymentService paymentService) {
        this.bookingService = bookingService;
        this.paymentService = paymentService;
    }

    /** occurrenceIds omitted = pay every payable visit. */
    public record PayRequest(List<String> occurrenceIds, @NotNull Payment.Method method,
                             Map<String, String> details) {
    }

    /** occurrenceIds omitted = cancel every visit that can still be cancelled. */
    public record CancelRequest(List<String> occurrenceIds) {
    }

    @PostMapping
    public ResponseEntity<BookingView> book(@Valid @RequestBody BookingRequest request) {
        Booking booking = bookingService.book(request);
        return ResponseEntity.created(URI.create("/api/bookings/" + booking.id()))
                .body(bookingService.view(booking));
    }

    @GetMapping("/{id}")
    public BookingView get(@PathVariable String id) {
        return bookingService.view(bookingService.get(id));
    }

    @PostMapping("/{id}/pay")
    public PaymentResult pay(@PathVariable String id, @Valid @RequestBody PayRequest request) {
        return paymentService.pay(id, request.occurrenceIds(), request.method(), request.details());
    }

    @PostMapping("/{id}/cancel")
    public CancelResult cancel(@PathVariable String id, @RequestBody(required = false) CancelRequest request) {
        return bookingService.cancel(id, request == null ? null : request.occurrenceIds());
    }
}
