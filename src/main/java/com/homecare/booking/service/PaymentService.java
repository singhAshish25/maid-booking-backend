package com.homecare.booking.service;

import com.homecare.booking.AppProperties;
import com.homecare.booking.api.ApiException;
import com.homecare.booking.model.Booking;
import com.homecare.booking.model.BookingOccurrence;
import com.homecare.booking.model.BookingOccurrence.Status;
import com.homecare.booking.model.MaidSlot;
import com.homecare.booking.model.Payment;
import com.homecare.booking.repository.BookingRepository;
import com.homecare.booking.repository.PaymentRepository;
import com.homecare.booking.strategy.PaymentMethod;
import com.homecare.booking.strategy.PaymentMethod.GatewayResult;
import com.homecare.booking.strategy.PaymentPlan;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Charge first, then confirm: rows become BOOKED only after the money is received.
 * The PENDING_PAYMENT -> PAYING claim stops two payers charging the same visit twice.
 */
@Service
public class PaymentService {

    private static final Logger log = LoggerFactory.getLogger(PaymentService.class);

    private final BookingRepository bookings;
    private final PaymentRepository payments;
    private final BookingService bookingService;
    private final SlotService slotService;
    private final PaymentPlan plan;
    private final Map<Payment.Method, PaymentMethod> methods = new EnumMap<>(Payment.Method.class);
    private final AppProperties props;
    private final Clock clock;

    public PaymentService(BookingRepository bookings, PaymentRepository payments, BookingService bookingService,
                          SlotService slotService, PaymentPlan plan, List<PaymentMethod> methods,
                          AppProperties props, Clock clock) {
        this.bookings = bookings;
        this.payments = payments;
        this.bookingService = bookingService;
        this.slotService = slotService;
        this.plan = plan;
        methods.forEach(m -> this.methods.put(m.method(), m));
        this.props = props;
        this.clock = clock;
    }

    public record PaymentLine(String occurrenceId, long amountPaise) {
    }

    public record PaymentResult(String bookingId, String gatewayTxnId, Payment.Result result, long totalPaise,
                                List<PaymentLine> payments, List<String> lostOccurrenceIds, String failureReason) {
    }

    public PaymentResult pay(String bookingId, List<String> occurrenceIds, Payment.Method method,
                             Map<String, String> details) {
        if (occurrenceIds != null && occurrenceIds.isEmpty()) {
            throw ApiException.badRequest("occurrenceIds must not be empty; omit it to pay everything");
        }
        PaymentMethod paymentMethod = methods.get(method);
        if (paymentMethod == null) {
            throw ApiException.badRequest("Unsupported payment method " + method);
        }
        paymentMethod.validate(details);

        LocalDateTime now = LocalDateTime.now(clock);
        Booking booking = bookingService.get(bookingId);
        List<BookingOccurrence> payable = booking.occurrences().stream()
                .filter(o -> payBlockReason(booking, o, now) == null)
                .toList();
        List<BookingOccurrence> selected = select(booking, payable, occurrenceIds, now);
        plan.validateSelection(payable, selected);
        List<String> selectedIds = selected.stream().map(BookingOccurrence::id).toList();

        claim(bookingId, selectedIds);
        Map<String, List<MaidSlot>> heldRows = extendLocks(booking, selected, now);

        long total = selected.stream().mapToLong(BookingOccurrence::pricePaise).sum();
        GatewayResult charge = safeCharge(paymentMethod, total, details);
        List<PaymentLine> lines = selected.stream()
                .map(o -> new PaymentLine(o.id(), o.pricePaise()))
                .toList();

        if (!charge.success()) {
            payments.appendAll(selected.stream()
                    .map(o -> Payment.charge(bookingId, o.id(), method, o.pricePaise(), Payment.Result.FAILED,
                            null, charge.failureReason(), now))
                    .toList());
            moveAll(bookingId, selectedIds, Status.PAYING, Status.PENDING_PAYMENT);
            log.warn("Booking {}: payment of {} paise failed: {}", bookingId, total, charge.failureReason());
            return new PaymentResult(bookingId, null, Payment.Result.FAILED, total, lines, List.of(),
                    charge.failureReason());
        }

        // Record the money before touching slots, so a received payment is never lost.
        List<Payment> paymentRows = selected.stream()
                .map(o -> Payment.charge(bookingId, o.id(), method, o.pricePaise(), Payment.Result.SUCCESS,
                        charge.txnId(), null, now))
                .toList();
        payments.appendAll(paymentRows);

        List<String> lost = new ArrayList<>();
        for (BookingOccurrence occ : selected) {
            if (!slotService.bookAll(heldRows.get(occ.id()))) {
                lost.add(occ.id());
            }
        }
        Booking updated = bookings.update(bookingId, current -> current.withUpdated(selectedIds.stream()
                .map(id -> current.occurrence(id).orElseThrow())
                .map(o -> o.moveTo(lost.contains(o.id()) ? Status.EXPIRED : Status.CONFIRMED))
                .toList()));

        log.info("Booking {}: paid {} paise for {} visits, txn {}", bookingId, total, selected.size(), charge.txnId());
        if (!lost.isEmpty()) {
            log.warn("Booking {}: slots lost during a slow charge, refunding {}", bookingId, lost);
            refundLost(updated, paymentRows, lost, paymentMethod, charge.txnId(), now);
        }
        keepUnpaidSiblingsHeld(updated, now);
        return new PaymentResult(bookingId, charge.txnId(), Payment.Result.SUCCESS, total, lines,
                List.copyOf(lost), null);
    }

    private List<BookingOccurrence> select(Booking booking, List<BookingOccurrence> payable,
                                           List<String> occurrenceIds, LocalDateTime now) {
        if (occurrenceIds == null) {
            if (payable.isEmpty()) {
                throw ApiException.conflict("Nothing left to pay in booking " + booking.id());
            }
            return payable;
        }
        List<BookingOccurrence> selected = new ArrayList<>();
        List<String> issues = new ArrayList<>();
        for (String id : new LinkedHashSet<>(occurrenceIds)) {
            Optional<BookingOccurrence> occ = booking.occurrence(id);
            String reason = occ.isEmpty() ? "NOT_IN_BOOKING" : payBlockReason(booking, occ.get(), now);
            if (reason == null) {
                selected.add(occ.get());
            } else {
                issues.add(id + ": " + reason);
            }
        }
        if (!issues.isEmpty()) {
            throw ApiException.conflict("Some occurrences cannot be paid", issues);
        }
        return selected;
    }

    private String payBlockReason(Booking booking, BookingOccurrence occ, LocalDateTime now) {
        return switch (slotService.effectiveStatus(booking.maidId(), occ, now)) {
            case PENDING_PAYMENT -> occ.hasStarted(now) ? "STARTED" : null;
            case PAYING -> "PAYMENT_IN_PROGRESS";
            case CONFIRMED -> "ALREADY_PAID";
            case CANCELLING -> "CANCELLATION_IN_PROGRESS";
            case CANCELLED -> "CANCELLED";
            case EXPIRED -> "EXPIRED";
        };
    }

    /** Atomic on the booking: every selected visit moves to PAYING, or none does. */
    private void claim(String bookingId, List<String> ids) {
        bookings.update(bookingId, current -> current.withUpdated(ids.stream()
                .map(id -> current.occurrence(id).orElseThrow())
                .map(o -> {
                    if (o.status() != Status.PENDING_PAYMENT) {
                        throw ApiException.conflict("Some occurrences cannot be paid",
                                List.of(o.id() + ": " + (o.status() == Status.PAYING ? "PAYMENT_IN_PROGRESS"
                                        : o.status().name())));
                    }
                    return o.moveTo(Status.PAYING);
                })
                .toList()));
    }

    private Map<String, List<MaidSlot>> extendLocks(Booking booking, List<BookingOccurrence> selected,
                                                    LocalDateTime now) {
        LocalDateTime until = now.plusSeconds(props.paymentWindowSeconds());
        Map<String, List<MaidSlot>> heldRows = new LinkedHashMap<>();
        List<String> expired = new ArrayList<>();
        for (BookingOccurrence occ : selected) {
            slotService.extendLocks(booking.maidId(), occ, until, now)
                    .ifPresentOrElse(rows -> heldRows.put(occ.id(), rows), () -> expired.add(occ.id() + ": EXPIRED"));
        }
        if (!expired.isEmpty()) {
            moveAll(booking.id(), selected.stream().map(BookingOccurrence::id).toList(),
                    Status.PAYING, Status.PENDING_PAYMENT);
            throw ApiException.conflict("Hold expired before payment", expired);
        }
        return heldRows;
    }

    /** The charge outlived the payment window and another customer took the slot: give the money back. */
    private void refundLost(Booking booking, List<Payment> paymentRows, List<String> lost, PaymentMethod method,
                            String txnId, LocalDateTime now) {
        List<Payment> originals = paymentRows.stream().filter(p -> lost.contains(p.occurrenceId())).toList();
        long amount = originals.stream().mapToLong(Payment::amountPaise).sum();
        GatewayResult refund = BookingService.safeRefund(method, txnId, amount);
        if (refund.success()) {
            payments.appendAll(originals.stream()
                    .map(p -> Payment.refundOf(p, p.amountPaise(), refund.txnId(), now))
                    .toList());
        }
        lost.forEach(id -> slotService.releaseAll(booking.maidId(), booking.occurrence(id).orElseThrow()));
    }

    private void keepUnpaidSiblingsHeld(Booking booking, LocalDateTime now) {
        booking.occurrences().stream()
                .filter(o -> slotService.effectiveStatus(booking.maidId(), o, now) == Status.PENDING_PAYMENT)
                .forEach(o -> slotService.extendHold(booking.maidId(), o, plan.holdUntilAfterPayment(o, now), now));
    }

    private void moveAll(String bookingId, Collection<String> ids, Status from, Status to) {
        bookings.update(bookingId, current -> current.withUpdated(ids.stream()
                .map(id -> current.occurrence(id).orElseThrow())
                .filter(o -> o.status() == from)
                .map(o -> o.moveTo(to))
                .toList()));
    }

    private static GatewayResult safeCharge(PaymentMethod method, long amountPaise, Map<String, String> details) {
        try {
            return method.charge(amountPaise, details);
        } catch (RuntimeException e) {
            return GatewayResult.failed(e.getMessage());
        }
    }
}
