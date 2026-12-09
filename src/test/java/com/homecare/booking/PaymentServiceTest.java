package com.homecare.booking;

import com.homecare.booking.api.ApiException;
import com.homecare.booking.model.Booking;
import com.homecare.booking.model.BookingOccurrence.Status;
import com.homecare.booking.model.Maid;
import com.homecare.booking.model.MaidSlot.SlotStatus;
import com.homecare.booking.model.Payment;
import com.homecare.booking.model.Payment.PaymentStatus;
import com.homecare.booking.service.BookingService.OccurrenceView;
import com.homecare.booking.service.PaymentService.PaymentResult;
import com.homecare.booking.support.TestData.App;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static com.homecare.booking.support.TestData.CUSTOMER;
import static com.homecare.booking.support.TestData.NOW;
import static com.homecare.booking.support.TestData.OTHER_CUSTOMER;
import static com.homecare.booking.support.TestData.assertStatus;
import static com.homecare.booking.support.TestData.failingUpi;
import static com.homecare.booking.support.TestData.recurring;
import static com.homecare.booking.support.TestData.upi;
import static com.homecare.booking.support.TestData.weekdaysCount;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PaymentServiceTest {

    private static final LocalDate MONDAY = NOW.toLocalDate();
    private static final LocalDateTime TUESDAY_NINE = MONDAY.plusDays(1).atTime(9, 0);
    private static final Payment.Method UPI = Payment.Method.UPI;

    private App app;
    private Maid maid;
    private Booking series;

    @BeforeEach
    void setUp() {
        app = App.create();
        maid = app.onboardMaid("Asha");
        series = app.bookings().book(recurring(CUSTOMER, maid.id(),
                weekdaysCount(LocalTime.of(9, 0), MONDAY.plusDays(1), 4), 60));
    }

    @Test
    void r12_payingAllVisitsIsOneChargeAndOneRowPerVisit() {
        PaymentResult result = app.payments().pay(series.id(), null, UPI, upi());

        assertEquals(Payment.Result.SUCCESS, result.result());
        assertEquals(120_000, result.totalPaise());
        assertEquals(1, app.upi().charges.get());
        List<Payment> rows = app.paymentRepo().findByBookingId(series.id());
        assertEquals(4, rows.size());
        assertTrue(rows.stream().allMatch(p -> p.gatewayTxnId().equals(result.gatewayTxnId())
                && p.amountPaise() == 30_000 && p.type() == Payment.Type.PAYMENT));
    }

    @Test
    void r10_rowsStayHeldWhileTheGatewayRunsAndAreBookedOnlyAfterSuccess() {
        List<SlotStatus> seenDuringCharge = new ArrayList<>();
        app.upi().duringCharge = () -> seenDuringCharge.add(slotAt(TUESDAY_NINE));

        app.payments().pay(series.id(), null, UPI, upi());

        assertEquals(List.of(SlotStatus.HELD), seenDuringCharge);
        assertEquals(SlotStatus.BOOKED, slotAt(TUESDAY_NINE));
    }

    @Test
    void r10_aFailedPaymentKeepsTheHoldAndARetrySucceeds() {
        PaymentResult failed = app.payments().pay(series.id(), null, UPI, failingUpi());

        assertEquals(Payment.Result.FAILED, failed.result());
        assertEquals(4, app.paymentRepo().findByBookingId(series.id()).stream()
                .filter(p -> p.result() == Payment.Result.FAILED).count());
        assertTrue(views().stream().allMatch(o -> o.status() == Status.PENDING_PAYMENT
                && o.paymentStatus() == PaymentStatus.UNPAID));
        assertEquals(SlotStatus.HELD, slotAt(TUESDAY_NINE));

        assertEquals(Payment.Result.SUCCESS, app.payments().pay(series.id(), null, UPI, upi()).result());
        assertTrue(views().stream().allMatch(o -> o.status() == Status.CONFIRMED));
    }

    @Test
    void r10_aGatewayExceptionIsTreatedAsAFailedPayment() {
        app.upi().throwOnCharge = true;

        assertEquals(Payment.Result.FAILED, app.payments().pay(series.id(), null, UPI, upi()).result());
        assertEquals(SlotStatus.HELD, slotAt(TUESDAY_NINE));
        assertTrue(views().stream().allMatch(o -> o.status() == Status.PENDING_PAYMENT));
    }

    @Test
    void r14_payingSomeVisitsKeepsTheOthersHeldUntilTheirStart() {
        String first = series.occurrences().get(0).id();
        app.payments().pay(series.id(), List.of(first), UPI, upi());

        app.clock().advance(Duration.ofMinutes(20));

        List<OccurrenceView> views = views();
        assertEquals(Status.CONFIRMED, views.get(0).status());
        assertEquals(PaymentStatus.PAID, views.get(0).paymentStatus());
        for (OccurrenceView unpaid : views.subList(1, 4)) {
            assertEquals(Status.PENDING_PAYMENT, unpaid.status());
            assertEquals(PaymentStatus.UNPAID, unpaid.paymentStatus());
            assertEquals(unpaid.start(), unpaid.holdExpiresAt());
        }
        assertEquals(Payment.Result.SUCCESS, app.payments().pay(series.id(), null, UPI, upi()).result());
        assertEquals(2, app.upi().charges.get());
    }

    @Test
    void r12_sixteenConcurrentPayersChargeOnlyOnce() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(16);
        CountDownLatch gate = new CountDownLatch(1);
        AtomicInteger successes = new AtomicInteger();
        AtomicInteger conflicts = new AtomicInteger();
        List<Future<?>> futures = new ArrayList<>();
        for (int i = 0; i < 16; i++) {
            futures.add(pool.submit(() -> {
                gate.await();
                try {
                    app.payments().pay(series.id(), null, UPI, upi());
                    successes.incrementAndGet();
                } catch (ApiException e) {
                    conflicts.incrementAndGet();
                }
                return null;
            }));
        }
        gate.countDown();
        for (Future<?> f : futures) {
            f.get(10, TimeUnit.SECONDS);
        }
        pool.shutdown();

        assertEquals(1, app.upi().charges.get());
        assertEquals(1, successes.get());
        assertEquals(15, conflicts.get());
    }

    @Test
    void cannotPayAnExpiredHoldOrAVisitAlreadyPaid() {
        String first = series.occurrences().get(0).id();
        app.payments().pay(series.id(), List.of(first), UPI, upi());
        var alreadyPaid = assertStatus(HttpStatus.CONFLICT,
                () -> app.payments().pay(series.id(), List.of(first), UPI, upi()));
        assertEquals(List.of(first + ": ALREADY_PAID"), alreadyPaid.details());

        Booking other = app.bookings().book(recurring(OTHER_CUSTOMER, maid.id(),
                weekdaysCount(LocalTime.of(12, 0), MONDAY.plusDays(1), 1), 60));
        app.clock().advance(Duration.ofMinutes(15));
        var expired = assertStatus(HttpStatus.CONFLICT, () -> app.payments().pay(other.id(), null, UPI, upi()));
        assertTrue(expired.getMessage().contains("Nothing left to pay"));
    }

    @Test
    void r11_badPaymentRequestsAndBadUpiDetailsAreRejected() {
        assertStatus(HttpStatus.BAD_REQUEST, () -> app.payments().pay(series.id(), List.of(), UPI, upi()));
        assertStatus(HttpStatus.BAD_REQUEST, () -> app.payments().pay(series.id(), null, UPI, Map.of()));
        assertStatus(HttpStatus.BAD_REQUEST,
                () -> app.payments().pay(series.id(), null, UPI, Map.of("vpa", "not-a-vpa")));
        var unknown = assertStatus(HttpStatus.CONFLICT,
                () -> app.payments().pay(series.id(), List.of("nope"), UPI, upi()));
        assertEquals(List.of("nope: NOT_IN_BOOKING"), unknown.details());
        assertStatus(HttpStatus.NOT_FOUND, () -> app.payments().pay("missing", null, UPI, upi()));
    }

    @Test
    void aSlotLostDuringASlowChargeIsRefundedAndReported() {
        Booking single = app.bookings().book(recurring(OTHER_CUSTOMER, maid.id(),
                weekdaysCount(LocalTime.of(15, 0), MONDAY.plusDays(1), 1), 60));
        String visit = single.occurrences().get(0).id();
        app.upi().duringCharge = () -> {
            app.clock().advance(Duration.ofMinutes(16));
            app.bookScheduled("customer-3", maid.id(), MONDAY.plusDays(1).atTime(15, 0), 60);
        };

        PaymentResult result = app.payments().pay(single.id(), null, UPI, upi());

        assertEquals(Payment.Result.SUCCESS, result.result());
        assertEquals(List.of(visit), result.lostOccurrenceIds());
        assertEquals(List.of(30_000L), app.upi().refundAmounts);
        OccurrenceView view = app.bookings().view(app.bookings().get(single.id())).occurrences().get(0);
        assertEquals(Status.EXPIRED, view.status());
        assertEquals(PaymentStatus.REFUNDED, view.paymentStatus());
        assertEquals(SlotStatus.HELD, slotAt(MONDAY.plusDays(1).atTime(15, 0)), "the other customer keeps it");
    }

    @Test
    void r13_eachVisitShowsItsOwnStatusAndPaymentStatus() {
        List<String> firstTwo = series.occurrences().subList(0, 2).stream().map(o -> o.id()).toList();
        app.payments().pay(series.id(), firstTwo, UPI, upi());

        List<OccurrenceView> views = views();
        assertEquals(List.of(Status.CONFIRMED, Status.CONFIRMED, Status.PENDING_PAYMENT, Status.PENDING_PAYMENT),
                views.stream().map(OccurrenceView::status).toList());
        assertEquals(List.of(PaymentStatus.PAID, PaymentStatus.PAID, PaymentStatus.UNPAID, PaymentStatus.UNPAID),
                views.stream().map(OccurrenceView::paymentStatus).toList());
        assertNull(views.get(0).holdExpiresAt());
        assertNotNull(views.get(2).holdExpiresAt());
    }

    private SlotStatus slotAt(LocalDateTime start) {
        return app.slotRepo().find(maid.id(), start).orElseThrow().status();
    }

    private List<OccurrenceView> views() {
        return app.bookings().view(app.bookings().get(series.id())).occurrences();
    }
}
