package com.homecare.booking;

import com.homecare.booking.api.ApiException;
import com.homecare.booking.model.Booking;
import com.homecare.booking.model.BookingOccurrence;
import com.homecare.booking.model.BookingOccurrence.Status;
import com.homecare.booking.model.Maid;
import com.homecare.booking.model.MaidSlot.SlotStatus;
import com.homecare.booking.model.Payment;
import com.homecare.booking.model.Payment.PaymentStatus;
import com.homecare.booking.service.BookingService.CancelResult;
import com.homecare.booking.service.BookingService.OccurrenceView;
import com.homecare.booking.service.MaidService.SearchCriteria;
import com.homecare.booking.strategy.FullRefundBeforeStartPolicy;
import com.homecare.booking.support.TestData.App;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static com.homecare.booking.support.TestData.CUSTOMER;
import static com.homecare.booking.support.TestData.NOW;
import static com.homecare.booking.support.TestData.assertStatus;
import static com.homecare.booking.support.TestData.recurring;
import static com.homecare.booking.support.TestData.upi;
import static com.homecare.booking.support.TestData.weekdaysCount;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CancellationTest {

    private static final LocalDate MONDAY = NOW.toLocalDate();
    private static final Payment.Method UPI = Payment.Method.UPI;
    private static final long PRICE = 30_000;

    private App app;
    private Maid maid;
    private Booking series;
    private List<String> ids;

    /** Five weekday visits at 09:00, Tuesday 8th to Monday 14th, paid in one charge. */
    @BeforeEach
    void setUp() {
        app = App.create();
        maid = app.onboardMaid("Asha");
        series = app.bookings().book(recurring(CUSTOMER, maid.id(),
                weekdaysCount(LocalTime.of(9, 0), MONDAY.plusDays(1), 5), 60));
        ids = series.occurrences().stream().map(BookingOccurrence::id).toList();
    }

    @Test
    void r15_noIdsCancelsEveryEligibleVisitAndSkipsStartedOnes() {
        payAll();
        app.clock().set(MONDAY.plusDays(1).atTime(9, 30));

        CancelResult result = app.bookings().cancel(series.id(), null);

        assertEquals(ids.subList(1, 5), result.lines().stream().map(l -> l.occurrenceId()).toList());
        assertEquals(4 * PRICE, result.totalRefundPaise());
        assertEquals(Status.CONFIRMED, view(0).status());
        assertEquals(Status.CANCELLED, view(4).status());
    }

    @Test
    void r15_cancellingTwoOfFiveByIdLeavesTheRestConfirmed() {
        payAll();

        CancelResult result = app.bookings().cancel(series.id(), List.of(ids.get(1), ids.get(3)));

        assertEquals(2, result.lines().size());
        assertEquals(2 * PRICE, result.totalRefundPaise());
        assertEquals(List.of(Status.CONFIRMED, Status.CANCELLED, Status.CONFIRMED, Status.CANCELLED,
                Status.CONFIRMED), statuses());
        assertEquals(PaymentStatus.REFUNDED, view(1).paymentStatus());
        assertEquals(PaymentStatus.PAID, view(0).paymentStatus());
    }

    @Test
    void r15_aListWithOneBlockedVisitChangesNothing() {
        payAll();
        app.bookings().cancel(series.id(), List.of(ids.get(0)));
        int refundsBefore = app.upi().refundAmounts.size();

        ApiException e = assertStatus(HttpStatus.CONFLICT,
                () -> app.bookings().cancel(series.id(), List.of(ids.get(0), ids.get(1), "nope")));

        assertEquals(List.of(ids.get(0) + ": CANCELLED", "nope: NOT_IN_BOOKING"), e.details());
        assertEquals(Status.CONFIRMED, view(1).status());
        assertEquals(SlotStatus.BOOKED, slotOf(1));
        assertEquals(refundsBefore, app.upi().refundAmounts.size());
    }

    @Test
    void r16_aStartedVisitIsNeverCancelled() {
        payAll();
        app.clock().set(MONDAY.plusDays(1).atTime(9, 0));

        ApiException e = assertStatus(HttpStatus.CONFLICT,
                () -> app.bookings().cancel(series.id(), List.of(ids.get(0))));
        assertEquals(List.of(ids.get(0) + ": STARTED"), e.details());
        assertEquals(0, new FullRefundBeforeStartPolicy().refundPaise(series.occurrences().get(0), PRICE, 0,
                MONDAY.plusDays(1).atTime(9, 0)));
    }

    @Test
    void badCancelRequestsAreRejected() {
        assertStatus(HttpStatus.BAD_REQUEST, () -> app.bookings().cancel(series.id(), List.of()));
        assertStatus(HttpStatus.NOT_FOUND, () -> app.bookings().cancel("missing", null));
    }

    @Test
    void r17_refundRowsPointAtTheOriginalPaymentAndOneRefundIsMadePerCharge() {
        app.payments().pay(series.id(), ids.subList(0, 2), UPI, upi());
        app.payments().pay(series.id(), ids.subList(2, 5), UPI, upi());

        app.bookings().cancel(series.id(), null);

        assertEquals(List.of(2 * PRICE, 3 * PRICE), app.upi().refundAmounts);
        List<Payment> rows = app.paymentRepo().findByBookingId(series.id());
        for (Payment refund : rows.stream().filter(p -> p.type() == Payment.Type.REFUND).toList()) {
            Payment original = rows.stream().filter(p -> p.id().equals(refund.refersToPaymentId()))
                    .findFirst().orElseThrow();
            assertEquals(refund.occurrenceId(), original.occurrenceId());
            assertEquals(original.amountPaise(), refund.amountPaise());
        }
        assertEquals(5, rows.stream().filter(p -> p.type() == Payment.Type.REFUND).count());
    }

    @Test
    void r18_refundIsWhatWasPaidMinusWhatWasAlreadyRefunded() {
        FullRefundBeforeStartPolicy policy = new FullRefundBeforeStartPolicy();
        BookingOccurrence visit = series.occurrences().get(0);
        assertEquals(600, policy.refundPaise(visit, 1_000, 400, NOW));
        assertEquals(0, policy.refundPaise(visit, 1_000, 1_000, NOW));
    }

    @Test
    void cancellingAnUnpaidVisitRefundsNothingAndFreesItsSlot() {
        CancelResult result = app.bookings().cancel(series.id(), List.of(ids.get(0)));

        assertEquals(0, result.totalRefundPaise());
        assertTrue(app.paymentRepo().findByBookingId(series.id()).isEmpty());
        assertEquals(SlotStatus.AVAILABLE, slotOf(0));
    }

    @Test
    void r20_aCancelledSlotIsFreeAndTheMaidIsFoundAgain() {
        payAll();
        SearchCriteria tuesdayNine = new SearchCriteria("Indiranagar", null, null, null, MONDAY.plusDays(1),
                LocalTime.of(9, 0), 60);
        assertTrue(app.maids().search(tuesdayNine).isEmpty());

        app.bookings().cancel(series.id(), List.of(ids.get(0)));

        assertEquals(SlotStatus.AVAILABLE, slotOf(0));
        assertEquals(List.of(maid.id()), app.maids().search(tuesdayNine).stream().map(Maid::id).toList());
    }

    @Test
    void r19_aVisitIsCancelledAndRefundedOnlyOnce() {
        payAll();
        app.bookings().cancel(series.id(), List.of(ids.get(0)));

        ApiException e = assertStatus(HttpStatus.CONFLICT,
                () -> app.bookings().cancel(series.id(), List.of(ids.get(0))));
        assertEquals(List.of(ids.get(0) + ": CANCELLED"), e.details());
        assertEquals(1, app.upi().refundAmounts.size());
    }

    @Test
    void r19_sixteenConcurrentCancelsRefundOnce() throws Exception {
        payAll();
        ExecutorService pool = Executors.newFixedThreadPool(16);
        CountDownLatch gate = new CountDownLatch(1);
        AtomicInteger successes = new AtomicInteger();
        List<Future<?>> futures = new ArrayList<>();
        for (int i = 0; i < 16; i++) {
            futures.add(pool.submit(() -> {
                gate.await();
                try {
                    app.bookings().cancel(series.id(), List.of(ids.get(2)));
                    successes.incrementAndGet();
                } catch (ApiException e) {
                    assertEquals(HttpStatus.CONFLICT, e.status());
                }
                return null;
            }));
        }
        gate.countDown();
        for (Future<?> f : futures) {
            f.get(10, TimeUnit.SECONDS);
        }
        pool.shutdown();

        assertEquals(1, successes.get());
        assertEquals(List.of(PRICE), app.upi().refundAmounts);
    }

    @Test
    void cancellingWhileAPaymentIsInFlightIsRejected() {
        List<ApiException> seen = new ArrayList<>();
        app.upi().duringCharge = () -> {
            try {
                app.bookings().cancel(series.id(), List.of(ids.get(0)));
            } catch (ApiException e) {
                seen.add(e);
            }
        };

        payAll();

        assertEquals(1, seen.size());
        assertEquals(List.of(ids.get(0) + ": PAYMENT_IN_PROGRESS"), seen.get(0).details());
        assertEquals(Status.CONFIRMED, view(0).status());
    }

    @Test
    void aFailedRefundIs502AndLeavesTheVisitConfirmedSoARetryWorks() {
        payAll();
        app.upi().failRefunds = true;

        ApiException e = assertStatus(HttpStatus.BAD_GATEWAY,
                () -> app.bookings().cancel(series.id(), List.of(ids.get(0))));
        assertEquals(List.of(ids.get(0)), e.details());
        assertEquals(Status.CONFIRMED, view(0).status());
        assertEquals(SlotStatus.BOOKED, slotOf(0));

        app.upi().failRefunds = false;
        assertEquals(PRICE, app.bookings().cancel(series.id(), List.of(ids.get(0))).totalRefundPaise());
    }

    private void payAll() {
        app.payments().pay(series.id(), null, UPI, upi());
    }

    private OccurrenceView view(int index) {
        return app.bookings().view(app.bookings().get(series.id())).occurrences().get(index);
    }

    private List<Status> statuses() {
        return app.bookings().view(app.bookings().get(series.id())).occurrences().stream()
                .map(OccurrenceView::status).toList();
    }

    private SlotStatus slotOf(int index) {
        return app.slotRepo().find(maid.id(), series.occurrences().get(index).start()).orElseThrow().status();
    }
}
