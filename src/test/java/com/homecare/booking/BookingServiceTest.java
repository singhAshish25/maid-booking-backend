package com.homecare.booking;

import com.homecare.booking.api.ApiException;
import com.homecare.booking.model.Booking;
import com.homecare.booking.model.BookingOccurrence;
import com.homecare.booking.model.BookingOccurrence.Status;
import com.homecare.booking.model.Maid;
import com.homecare.booking.model.Maid.ServiceType;
import com.homecare.booking.model.MaidSlot.SlotStatus;
import com.homecare.booking.model.Payment;
import com.homecare.booking.service.BookingService.BookingRequest;
import com.homecare.booking.support.TestData.App;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Callable;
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
import static com.homecare.booking.support.TestData.maid;
import static com.homecare.booking.support.TestData.recurring;
import static com.homecare.booking.support.TestData.upi;
import static com.homecare.booking.support.TestData.weekdays;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BookingServiceTest {

    private static final LocalDate MONDAY = NOW.toLocalDate();
    private static final LocalDateTime TUESDAY_NINE = MONDAY.plusDays(1).atTime(9, 0);
    private static final int THREADS = 16;

    private App app;
    private Maid maid;

    @BeforeEach
    void setUp() {
        app = App.create();
        maid = app.onboardMaid("Asha");
    }

    @Test
    void scheduledBookingHoldsTheSlotsAndTakesNoPayment() {
        Booking booking = app.bookScheduled(CUSTOMER, maid.id(), TUESDAY_NINE, 120);

        BookingOccurrence occ = booking.occurrences().get(0);
        assertEquals(Status.PENDING_PAYMENT, occ.status());
        assertEquals(60_000, occ.pricePaise());
        for (int i = 0; i < 4; i++) {
            assertEquals(SlotStatus.HELD, app.slotRepo().find(maid.id(), TUESDAY_NINE.plusMinutes(30L * i))
                    .orElseThrow().status());
        }
        assertTrue(app.paymentRepo().findByBookingId(booking.id()).isEmpty());
    }

    @Test
    void unknownMaidIs404AndAServiceSheDoesNotOfferIs400() {
        assertStatus(HttpStatus.NOT_FOUND, () -> app.bookScheduled(CUSTOMER, "nobody", TUESDAY_NINE, 60));
        BookingRequest cooking = new BookingRequest(CUSTOMER, maid.id(), null, ServiceType.COOKING,
                Booking.BookingType.SCHEDULED, 60, TUESDAY_NINE, null);
        assertStatus(HttpStatus.BAD_REQUEST, () -> app.bookings().book(cooking));
    }

    @Test
    void r07_overlappingBookingIsRejectedButBackToBackIsAllowed() {
        app.bookScheduled(CUSTOMER, maid.id(), TUESDAY_NINE, 60);

        assertStatus(HttpStatus.CONFLICT, () -> app.bookScheduled(OTHER_CUSTOMER, maid.id(),
                TUESDAY_NINE.plusMinutes(30), 60));
        Booking next = app.bookScheduled(OTHER_CUSTOMER, maid.id(), TUESDAY_NINE.plusHours(1), 60);
        assertEquals(Status.PENDING_PAYMENT, next.occurrences().get(0).status());
    }

    @Test
    void r08_recurringBookingIsAllOrNothing() {
        LocalDateTime wednesdayNine = MONDAY.plusDays(2).atTime(9, 0);
        app.bookScheduled(OTHER_CUSTOMER, maid.id(), wednesdayNine, 60);

        assertStatus(HttpStatus.CONFLICT, () -> app.bookings().book(recurring(CUSTOMER, maid.id(),
                weekdays(LocalTime.of(9, 0), MONDAY.plusDays(1), MONDAY.plusDays(4)), 60)));
        assertEquals(SlotStatus.AVAILABLE, app.slotRepo().find(maid.id(), TUESDAY_NINE).orElseThrow().status());
        assertEquals(SlotStatus.AVAILABLE,
                app.slotRepo().find(maid.id(), MONDAY.plusDays(3).atTime(9, 0)).orElseThrow().status());
    }

    @Test
    void r07_aSeriesBlocksAnotherCustomersFutureDateUntilThatVisitIsCancelled() {
        Booking series = app.bookings().book(recurring(CUSTOMER, maid.id(),
                weekdays(LocalTime.of(9, 0), MONDAY.plusDays(1), MONDAY.plusDays(11)), 60));
        app.payments().pay(series.id(), null, Payment.Method.UPI, upi());
        LocalDateTime nextThursday = MONDAY.plusDays(10).atTime(9, 0);

        assertStatus(HttpStatus.CONFLICT, () -> app.bookScheduled(OTHER_CUSTOMER, maid.id(), nextThursday, 60));
        app.bookScheduled(OTHER_CUSTOMER, maid.id(), nextThursday.plusHours(1), 60);

        String thursdayVisit = series.occurrences().stream()
                .filter(o -> o.start().equals(nextThursday)).findFirst().orElseThrow().id();
        app.bookings().cancel(series.id(), List.of(thursdayVisit));
        app.bookScheduled(OTHER_CUSTOMER, maid.id(), nextThursday, 60);
    }

    @Test
    void r09_anUnpaidSeriesStopsBlockingOnceItsHoldLapses() {
        Booking series = app.bookings().book(recurring(CUSTOMER, maid.id(),
                weekdays(LocalTime.of(9, 0), MONDAY.plusDays(1), MONDAY.plusDays(4)), 60));
        assertStatus(HttpStatus.CONFLICT, () -> app.bookScheduled(OTHER_CUSTOMER, maid.id(), TUESDAY_NINE, 60));

        app.clock().advance(Duration.ofMinutes(15));

        app.bookScheduled(OTHER_CUSTOMER, maid.id(), TUESDAY_NINE, 60);
        assertTrue(app.bookings().view(app.bookings().get(series.id())).occurrences().stream()
                .allMatch(o -> o.status() == Status.EXPIRED));
    }

    @Test
    void r07_sixteenThreadsBookingTheSameSlot_exactlyOneWins() throws Exception {
        List<Callable<Booking>> attempts = new ArrayList<>();
        for (int i = 0; i < THREADS; i++) {
            String customer = "customer-" + i;
            attempts.add(() -> app.bookScheduled(customer, maid.id(), TUESDAY_NINE, 60));
        }
        Results results = runTogether(attempts);

        assertEquals(1, results.wins.size());
        assertEquals(THREADS - 1, results.conflicts.get());
    }

    @Test
    void r07_overlappingButDifferentSlots_noTwoWinnersOverlap() throws Exception {
        List<Callable<Booking>> attempts = new ArrayList<>();
        for (int i = 0; i < THREADS; i++) {
            LocalDateTime start = TUESDAY_NINE.plusMinutes(30L * (i % 4));
            attempts.add(() -> app.bookScheduled(CUSTOMER, maid.id(), start, 90));
        }
        Results results = runTogether(attempts);

        assertFalse(results.wins.isEmpty());
        List<BookingOccurrence> won = results.wins.stream().map(b -> b.occurrences().get(0)).toList();
        for (int i = 0; i < won.size(); i++) {
            for (int j = i + 1; j < won.size(); j++) {
                boolean overlap = won.get(i).start().isBefore(won.get(j).end())
                        && won.get(j).start().isBefore(won.get(i).end());
                assertFalse(overlap, "two winning bookings overlap");
            }
        }
    }

    @Test
    void withoutAMaidIdTheHighestRatedFreeMaidInTheLocalityIsPicked() {
        Maid best = app.maids().onboard(maid("Bina", "Indiranagar", 4.9, 30_000));
        Booking first = app.bookings().book(byLocality(TUESDAY_NINE));
        assertEquals(best.id(), first.maidId());

        Booking second = app.bookings().book(byLocality(TUESDAY_NINE));
        assertEquals(maid.id(), second.maidId(), "Bina is busy, so the next best maid is used");

        assertStatus(HttpStatus.CONFLICT, () -> app.bookings().book(byLocality(TUESDAY_NINE)));
        assertStatus(HttpStatus.BAD_REQUEST, () -> app.bookings().book(new BookingRequest(CUSTOMER, null, " ",
                ServiceType.CLEANING, Booking.BookingType.SCHEDULED, 60, TUESDAY_NINE, null)));
    }

    @Test
    void autoPickSkipsAMaidWhoIsBusyOnAnyVisitOfASeries() {
        Maid best = app.maids().onboard(maid("Bina", "Indiranagar", 4.9, 30_000));
        app.bookScheduled(OTHER_CUSTOMER, best.id(), MONDAY.plusDays(3).atTime(9, 0), 60);

        Booking series = app.bookings().book(new BookingRequest(CUSTOMER, null, "Indiranagar",
                ServiceType.CLEANING, Booking.BookingType.RECURRING, 60, null,
                weekdays(LocalTime.of(9, 0), MONDAY.plusDays(1), MONDAY.plusDays(4))));
        assertEquals(maid.id(), series.maidId());
    }

    private BookingRequest byLocality(LocalDateTime start) {
        return new BookingRequest(CUSTOMER, null, "indiranagar", ServiceType.CLEANING,
                Booking.BookingType.SCHEDULED, 60, start, null);
    }

    private record Results(List<Booking> wins, AtomicInteger conflicts) {
    }

    /** All threads wait at one gate so they really race. */
    private static Results runTogether(List<Callable<Booking>> attempts) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(attempts.size());
        CountDownLatch gate = new CountDownLatch(1);
        List<Booking> wins = Collections.synchronizedList(new ArrayList<>());
        AtomicInteger conflicts = new AtomicInteger();
        List<Future<?>> futures = new ArrayList<>();
        for (Callable<Booking> attempt : attempts) {
            futures.add(pool.submit(() -> {
                gate.await();
                try {
                    wins.add(attempt.call());
                } catch (ApiException e) {
                    assertEquals(HttpStatus.CONFLICT, e.status());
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
        return new Results(wins, conflicts);
    }
}
