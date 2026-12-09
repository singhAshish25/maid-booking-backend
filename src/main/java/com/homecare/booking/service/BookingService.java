package com.homecare.booking.service;

import com.homecare.booking.AppProperties;
import com.homecare.booking.api.ApiException;
import com.homecare.booking.bookingtype.BookingTypeHandler;
import com.homecare.booking.bookingtype.BookingTypeHandler.TimeSlot;
import com.homecare.booking.model.Booking;
import com.homecare.booking.model.Booking.BookingType;
import com.homecare.booking.model.BookingOccurrence;
import com.homecare.booking.model.BookingOccurrence.Status;
import com.homecare.booking.model.Maid;
import com.homecare.booking.model.Maid.ServiceType;
import com.homecare.booking.model.Payment;
import com.homecare.booking.model.Payment.PaymentStatus;
import com.homecare.booking.repository.BookingRepository;
import com.homecare.booking.repository.PaymentRepository;
import com.homecare.booking.service.MaidService.SearchCriteria;
import com.homecare.booking.strategy.PaymentMethod;
import com.homecare.booking.strategy.PaymentMethod.GatewayResult;
import com.homecare.booking.strategy.PricingStrategy;
import com.homecare.booking.strategy.RefundPolicy;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

@Service
public class BookingService {

    private static final Logger log = LoggerFactory.getLogger(BookingService.class);

    private final BookingRepository bookings;
    private final PaymentRepository payments;
    private final MaidService maidService;
    private final SlotService slotService;
    private final PricingStrategy pricing;
    private final RefundPolicy refundPolicy;
    private final Map<BookingType, BookingTypeHandler> handlers = new EnumMap<>(BookingType.class);
    private final Map<Payment.Method, PaymentMethod> paymentMethods = new EnumMap<>(Payment.Method.class);
    private final AppProperties props;
    private final Clock clock;

    public BookingService(BookingRepository bookings, PaymentRepository payments, MaidService maidService,
                          SlotService slotService, PricingStrategy pricing, RefundPolicy refundPolicy,
                          List<BookingTypeHandler> handlers, List<PaymentMethod> paymentMethods,
                          AppProperties props, Clock clock) {
        this.bookings = bookings;
        this.payments = payments;
        this.maidService = maidService;
        this.slotService = slotService;
        this.pricing = pricing;
        this.refundPolicy = refundPolicy;
        handlers.forEach(h -> this.handlers.put(h.type(), h));
        paymentMethods.forEach(m -> this.paymentMethods.put(m.method(), m));
        this.props = props;
        this.clock = clock;
    }

    public record BookingRequest(@NotBlank String customerId, String maidId, String locality,
                                 @NotNull ServiceType serviceType, @NotNull BookingType bookingType,
                                 @NotNull Integer durationMinutes, LocalDateTime startDateTime,
                                 @Valid Recurrence recurrence) {
    }

    public record Recurrence(Set<DayOfWeek> daysOfWeek, LocalTime startTime, LocalDate startDate,
                             LocalDate endDate, Integer occurrences) {

        String describe() {
            String until = endDate != null ? "until " + endDate : occurrences + " visits";
            return daysOfWeek + " at " + startTime + " from " + startDate + ", " + until;
        }
    }

    public record OccurrenceView(String id, LocalDateTime start, LocalDateTime end, long pricePaise, Status status,
                                 PaymentStatus paymentStatus, long paidPaise, long refundedPaise,
                                 LocalDateTime holdExpiresAt) {
    }

    public record BookingView(String id, String customerId, String maidId, ServiceType serviceType,
                              BookingType bookingType, String recurrence, LocalDateTime createdAt,
                              List<OccurrenceView> occurrences) {
    }

    public record RefundLine(String occurrenceId, long paidPaise, long refundPaise) {
    }

    public record CancelResult(String bookingId, List<RefundLine> lines, long totalRefundPaise, BookingView booking) {
    }

    // ---------------------------------------------------------------- book

    public Booking book(BookingRequest request) {
        LocalDateTime now = LocalDateTime.now(clock);
        BookingTypeHandler handler = handlers.get(request.bookingType());
        if (handler == null) {
            throw ApiException.badRequest("Unsupported booking type " + request.bookingType());
        }
        List<TimeSlot> slots = handler.resolveSlots(request, now);
        slots.forEach(slot -> checkBookable(slot, request.durationMinutes(), now));

        List<Maid> candidates = candidates(request);
        ApiException lastConflict = ApiException.conflict("No maid available for the requested time");
        for (Maid maid : candidates) {
            String bookingId = UUID.randomUUID().toString();
            List<BookingOccurrence> occurrences = slots.stream()
                    .map(slot -> new BookingOccurrence(UUID.randomUUID().toString(), bookingId, slot.start(),
                            slot.end(), pricing.pricePaise(maid, slot.start(), slot.end()), Status.PENDING_PAYMENT))
                    .toList();
            try {
                slotService.holdAll(maid.id(), bookingId, occurrences, now);
            } catch (ApiException conflict) {
                log.debug("Maid {} not free for {}: {}", maid.id(), request.bookingType(), conflict.details());
                lastConflict = conflict;
                continue;
            }
            String recurrence = request.recurrence() == null ? null : request.recurrence().describe();
            log.info("Booking {} held: customer={}, maid={}, type={}, visits={}", bookingId, request.customerId(),
                    maid.id(), request.bookingType(), occurrences.size());
            return bookings.save(new Booking(bookingId, request.customerId(), maid.id(), request.serviceType(),
                    request.bookingType(), recurrence, now, occurrences));
        }
        throw request.maidId() != null ? lastConflict
                : ApiException.conflict("No maid available for the requested time");
    }

    private void checkBookable(TimeSlot slot, int durationMinutes, LocalDateTime now) {
        slotService.checkSlot(slot.start(), durationMinutes);
        if (!slot.start().isAfter(now)) {
            throw ApiException.badRequest("Booking must start in the future: " + slot.start());
        }
        LocalDate lastDay = now.toLocalDate().plusDays(props.calendarDays() - 1L);
        if (slot.start().toLocalDate().isAfter(lastDay)) {
            throw ApiException.badRequest("Bookings are open until " + lastDay + ": " + slot.start());
        }
    }

    /** An explicit maid, or every maid in the locality ranked best-first (rating desc, then cheaper). */
    private List<Maid> candidates(BookingRequest request) {
        if (request.maidId() != null) {
            Maid maid = maidService.get(request.maidId());
            if (!maid.offers(request.serviceType())) {
                throw ApiException.badRequest("Maid does not offer " + request.serviceType());
            }
            return List.of(maid);
        }
        if (request.locality() == null || request.locality().isBlank()) {
            throw ApiException.badRequest("locality is required when maidId is not given");
        }
        return maidService.search(SearchCriteria.of(request.locality(), request.serviceType()));
    }

    // ---------------------------------------------------------------- read

    public Booking get(String id) {
        return bookings.findById(id).orElseThrow(() -> ApiException.notFound("Booking " + id + " not found"));
    }

    public BookingView view(Booking booking) {
        LocalDateTime now = LocalDateTime.now(clock);
        List<Payment> rows = payments.findByBookingId(booking.id());
        List<OccurrenceView> occurrences = booking.occurrences().stream().map(o -> {
            Status status = slotService.effectiveStatus(booking.maidId(), o, now);
            long paid = Payment.total(rows, o.id(), Payment.Type.PAYMENT);
            long refunded = Payment.total(rows, o.id(), Payment.Type.REFUND);
            LocalDateTime holdExpiresAt = status == Status.PENDING_PAYMENT || status == Status.PAYING
                    ? slotService.holdExpiresAt(booking.maidId(), o) : null;
            return new OccurrenceView(o.id(), o.start(), o.end(), o.pricePaise(), status,
                    Payment.statusOf(paid, refunded), paid, refunded, holdExpiresAt);
        }).toList();
        return new BookingView(booking.id(), booking.customerId(), booking.maidId(), booking.serviceType(),
                booking.type(), booking.recurrence(), booking.createdAt(), occurrences);
    }

    // ---------------------------------------------------------------- cancel

    /**
     * No ids: cancel every visit that can still be cancelled. A list: all of them or none.
     * Claim (CONFIRMED -> CANCELLING) first, so each visit is refunded at most once.
     */
    public CancelResult cancel(String bookingId, List<String> occurrenceIds) {
        if (occurrenceIds != null && occurrenceIds.isEmpty()) {
            throw ApiException.badRequest("occurrenceIds must not be empty; omit it to cancel everything");
        }
        LocalDateTime now = LocalDateTime.now(clock);
        Booking booking = get(bookingId);
        List<String> targetIds = resolveTargets(booking, occurrenceIds, now);

        Booking claimed = bookings.update(bookingId, current -> current.withUpdated(targetIds.stream()
                .map(id -> claimForCancel(current.occurrence(id).orElseThrow()))
                .toList()));

        List<Payment> rows = payments.findByBookingId(bookingId);
        Map<String, RefundLine> lines = new LinkedHashMap<>();
        Map<Payment, Long> refundsByOriginal = new LinkedHashMap<>();
        for (String id : targetIds) {
            BookingOccurrence occ = claimed.occurrence(id).orElseThrow();
            long paid = Payment.total(rows, id, Payment.Type.PAYMENT);
            long refund = paid == 0 ? 0
                    : refundPolicy.refundPaise(occ, paid, Payment.total(rows, id, Payment.Type.REFUND), now);
            lines.put(id, new RefundLine(id, paid, refund));
            if (refund > 0) {
                refundsByOriginal.put(Payment.originalPayment(rows, id).orElseThrow(), refund);
            }
        }

        Set<String> failed = refund(refundsByOriginal, now);

        Booking finished = bookings.update(bookingId, current -> current.withUpdated(targetIds.stream()
                .map(id -> current.occurrence(id).orElseThrow())
                .filter(o -> o.status() == Status.CANCELLING)
                .map(o -> o.moveTo(failed.contains(o.id()) ? Status.CONFIRMED : Status.CANCELLED))
                .toList()));
        finished.occurrences().stream()
                .filter(o -> targetIds.contains(o.id()) && o.status() == Status.CANCELLED)
                .forEach(o -> slotService.releaseAll(finished.maidId(), o));

        if (!failed.isEmpty()) {
            log.warn("Booking {}: refund failed for {}; those visits stay confirmed", bookingId, failed);
            throw new ApiException(HttpStatus.BAD_GATEWAY, "Refund failed; these occurrences were not cancelled",
                    List.copyOf(failed));
        }
        List<RefundLine> refundLines = List.copyOf(lines.values());
        long total = refundLines.stream().mapToLong(RefundLine::refundPaise).sum();
        log.info("Booking {}: cancelled {} visits, refunded {} paise", bookingId, refundLines.size(), total);
        return new CancelResult(bookingId, refundLines, total, view(finished));
    }

    private List<String> resolveTargets(Booking booking, List<String> occurrenceIds, LocalDateTime now) {
        if (occurrenceIds == null) {
            List<String> eligible = booking.occurrences().stream()
                    .filter(o -> cancelBlockReason(booking, o, now) == null)
                    .map(BookingOccurrence::id)
                    .toList();
            if (eligible.isEmpty()) {
                throw ApiException.conflict("Nothing left to cancel in booking " + booking.id());
            }
            return eligible;
        }
        List<String> ids = List.copyOf(new LinkedHashSet<>(occurrenceIds));
        List<String> issues = new ArrayList<>();
        for (String id : ids) {
            Optional<BookingOccurrence> occ = booking.occurrence(id);
            String reason = occ.isEmpty() ? "NOT_IN_BOOKING" : cancelBlockReason(booking, occ.get(), now);
            if (reason != null) {
                issues.add(id + ": " + reason);
            }
        }
        if (!issues.isEmpty()) {
            throw ApiException.conflict("Some occurrences cannot be cancelled; nothing was changed", issues);
        }
        return ids;
    }

    private String cancelBlockReason(Booking booking, BookingOccurrence occ, LocalDateTime now) {
        return switch (slotService.effectiveStatus(booking.maidId(), occ, now)) {
            case CANCELLED -> "CANCELLED";
            case EXPIRED -> "EXPIRED";
            case PAYING -> "PAYMENT_IN_PROGRESS";
            case CANCELLING -> "CANCELLATION_IN_PROGRESS";
            case PENDING_PAYMENT, CONFIRMED -> occ.hasStarted(now) ? "STARTED" : null;
        };
    }

    /** Runs inside the atomic booking update: re-checks the stored status so a racing request loses here. */
    private BookingOccurrence claimForCancel(BookingOccurrence occ) {
        return switch (occ.status()) {
            case CONFIRMED -> occ.moveTo(Status.CANCELLING);
            case PENDING_PAYMENT -> occ.moveTo(Status.CANCELLED);
            default -> throw ApiException.conflict("Occurrence cannot be cancelled",
                    List.of(occ.id() + ": " + occ.status()));
        };
    }

    /** One gateway refund per original charge. Returns the occurrence ids whose refund failed. */
    private Set<String> refund(Map<Payment, Long> refundsByOriginal, LocalDateTime now) {
        Map<String, List<Payment>> byCharge = new LinkedHashMap<>();
        refundsByOriginal.keySet().forEach(p -> byCharge.computeIfAbsent(p.gatewayTxnId(), k -> new ArrayList<>()).add(p));
        Set<String> failed = new LinkedHashSet<>();
        for (List<Payment> originals : byCharge.values()) {
            Payment first = originals.get(0);
            long amount = originals.stream().mapToLong(refundsByOriginal::get).sum();
            GatewayResult result = safeRefund(paymentMethods.get(first.method()), first.gatewayTxnId(), amount);
            if (result.success()) {
                payments.appendAll(originals.stream()
                        .map(p -> Payment.refundOf(p, refundsByOriginal.get(p), result.txnId(), now))
                        .toList());
            } else {
                originals.forEach(p -> failed.add(p.occurrenceId()));
            }
        }
        return failed;
    }

    static GatewayResult safeRefund(PaymentMethod method, String gatewayTxnId, long amountPaise) {
        try {
            return method.refund(gatewayTxnId, amountPaise);
        } catch (RuntimeException e) {
            return GatewayResult.failed(e.getMessage());
        }
    }
}
