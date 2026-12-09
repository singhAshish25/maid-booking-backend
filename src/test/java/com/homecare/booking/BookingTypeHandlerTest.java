package com.homecare.booking;

import com.homecare.booking.bookingtype.BookingTypeHandler.TimeSlot;
import com.homecare.booking.bookingtype.InstantBookingHandler;
import com.homecare.booking.bookingtype.RecurringBookingHandler;
import com.homecare.booking.bookingtype.ScheduledBookingHandler;
import com.homecare.booking.model.Maid;
import com.homecare.booking.repository.SlotRepository;
import com.homecare.booking.service.BookingService.Recurrence;
import com.homecare.booking.support.TestData.App;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.List;
import java.util.Set;

import static com.homecare.booking.support.TestData.CUSTOMER;
import static com.homecare.booking.support.TestData.NOW;
import static com.homecare.booking.support.TestData.PROPS;
import static com.homecare.booking.support.TestData.assertStatus;
import static com.homecare.booking.support.TestData.instant;
import static com.homecare.booking.support.TestData.recurring;
import static com.homecare.booking.support.TestData.scheduled;
import static com.homecare.booking.support.TestData.weekdays;
import static com.homecare.booking.support.TestData.weekdaysCount;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BookingTypeHandlerTest {

    private static final LocalDate MONDAY = NOW.toLocalDate();
    private static final LocalTime NINE = LocalTime.of(9, 0);

    private final InstantBookingHandler instantHandler = new InstantBookingHandler(PROPS);
    private final RecurringBookingHandler recurringHandler = new RecurringBookingHandler();

    @Test
    void r03_instantStartsAtNextBoundaryAfterTheLeadTime() {
        assertEquals(MONDAY.atTime(8, 30), instantStart(MONDAY.atTime(8, 0)));
        assertEquals(MONDAY.atTime(9, 0), instantStart(MONDAY.atTime(8, 10)));
        assertEquals(MONDAY.atTime(9, 0), instantStart(MONDAY.atTime(8, 0, 1)));
        assertEquals(MONDAY.atTime(9, 0), instantStart(MONDAY.atTime(8, 30)));
    }

    @Test
    void r04_scheduledNeedsAFutureStartOnABoundaryInsideTheCalendar() {
        App app = App.create();
        Maid maid = app.onboardMaid("Asha");
        assertStatus(HttpStatus.BAD_REQUEST, () -> new ScheduledBookingHandler()
                .resolveSlots(scheduled(CUSTOMER, maid.id(), null, 60), NOW));
        assertStatus(HttpStatus.BAD_REQUEST, () -> app.bookScheduled(CUSTOMER, maid.id(), NOW.minusHours(1), 60));
        assertStatus(HttpStatus.BAD_REQUEST, () -> app.bookScheduled(CUSTOMER, maid.id(), MONDAY.atTime(9, 15), 60));
        assertStatus(HttpStatus.BAD_REQUEST, () -> app.bookScheduled(CUSTOMER, maid.id(), MONDAY.atTime(9, 0), 45));
        assertStatus(HttpStatus.BAD_REQUEST, () -> app.bookScheduled(CUSTOMER, maid.id(),
                MONDAY.plusDays(40).atTime(9, 0), 60));
    }

    @Test
    void r05_everyWeekdayForTwoWeeksIsTenVisits() {
        List<TimeSlot> slots = recurringSlots(weekdays(NINE, MONDAY, MONDAY.plusDays(11)));
        assertEquals(10, slots.size());
        assertTrue(slots.stream().allMatch(s -> s.start().toLocalTime().equals(NINE)));
        assertTrue(slots.stream().noneMatch(s -> s.start().getDayOfWeek().getValue() > 5));
    }

    @Test
    void r05_everySundayFourTimesIsFourSundays() {
        Recurrence sundays = new Recurrence(Set.of(DayOfWeek.SUNDAY), NINE, MONDAY, null, 4);
        List<TimeSlot> slots = recurringSlots(sundays);
        assertEquals(List.of(LocalDate.of(2030, 1, 13), LocalDate.of(2030, 1, 20), LocalDate.of(2030, 1, 27),
                LocalDate.of(2030, 2, 3)), slots.stream().map(s -> s.start().toLocalDate()).toList());
    }

    @Test
    void r05_pastVisitsAreSkipped() {
        List<TimeSlot> slots = recurringHandler.resolveSlots(
                recurring(CUSTOMER, "m", weekdaysCount(NINE, MONDAY, 3), 60), MONDAY.atTime(10, 0));
        assertEquals(MONDAY.plusDays(1).atTime(9, 0), slots.get(0).start());
        assertEquals(3, slots.size());
    }

    @Test
    void r05_invalidRulesAreRejected() {
        assertStatus(HttpStatus.BAD_REQUEST, () -> recurringSlots(
                new Recurrence(Set.of(DayOfWeek.MONDAY), NINE, MONDAY, MONDAY.plusDays(7), 2)));
        assertStatus(HttpStatus.BAD_REQUEST, () -> recurringSlots(
                new Recurrence(Set.of(DayOfWeek.MONDAY), NINE, MONDAY, null, null)));
        assertStatus(HttpStatus.BAD_REQUEST, () -> recurringSlots(weekdaysCount(NINE, MONDAY, 31)));
        assertStatus(HttpStatus.BAD_REQUEST, () -> recurringSlots(
                new Recurrence(Set.of(DayOfWeek.SUNDAY), NINE, MONDAY, MONDAY.plusDays(2), null)));
        assertStatus(HttpStatus.BAD_REQUEST, () -> recurringSlots(null));
    }

    @Test
    void r05_recurringBeyondTheCalendarIsRejected() {
        App app = App.create();
        Maid maid = app.onboardMaid("Asha");
        assertStatus(HttpStatus.BAD_REQUEST, () -> app.bookings().book(recurring(CUSTOMER, maid.id(),
                weekdays(NINE, MONDAY, MONDAY.plusDays(45)), 60)));
    }

    @Test
    void r06_bookingServicePicksTheHandlerByTypeAndRejectsAMissingOne() {
        App withoutRecurring = App.create(new SlotRepository(),
                List.of(new InstantBookingHandler(PROPS), new ScheduledBookingHandler()));
        Maid maid = withoutRecurring.onboardMaid("Asha");

        assertEquals(1, withoutRecurring.bookings().book(instant(CUSTOMER, maid.id(), 60)).occurrences().size());
        assertStatus(HttpStatus.BAD_REQUEST, () -> withoutRecurring.bookings().book(
                recurring(CUSTOMER, maid.id(), weekdaysCount(NINE, MONDAY.plusDays(1), 2), 60)));
    }

    private LocalDateTime instantStart(LocalDateTime now) {
        return instantHandler.resolveSlots(instant(CUSTOMER, "m", 60), now).get(0).start();
    }

    private List<TimeSlot> recurringSlots(Recurrence rule) {
        return recurringHandler.resolveSlots(recurring(CUSTOMER, "m", rule, 60), NOW);
    }
}
