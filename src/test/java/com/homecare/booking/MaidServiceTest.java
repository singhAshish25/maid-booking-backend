package com.homecare.booking;

import com.homecare.booking.model.Maid;
import com.homecare.booking.model.Maid.AvailabilityWindow;
import com.homecare.booking.model.Maid.ServiceType;
import com.homecare.booking.model.MaidSlot;
import com.homecare.booking.service.MaidService.Availability;
import com.homecare.booking.service.MaidService.SearchCriteria;
import com.homecare.booking.service.MaidService.TimeRange;
import com.homecare.booking.support.TestData.App;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;

import static com.homecare.booking.support.TestData.CUSTOMER;
import static com.homecare.booking.support.TestData.NOW;
import static com.homecare.booking.support.TestData.assertStatus;
import static com.homecare.booking.support.TestData.maid;
import static com.homecare.booking.support.TestData.maidWithWindows;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MaidServiceTest {

    private static final LocalDate MONDAY = NOW.toLocalDate();

    private App app;

    @BeforeEach
    void setUp() {
        app = App.create();
    }

    @Test
    void r01_onboardCreatesSlotRowsOnlyInsideWeeklyWindows() {
        Maid maid = app.maids().onboard(maidWithWindows(weekdays(LocalTime.of(9, 0), LocalTime.of(12, 0))));

        List<MaidSlot> monday = app.slots().rowsOn(maid.id(), MONDAY);
        assertEquals(6, monday.size());
        assertEquals(MONDAY.atTime(9, 0), monday.get(0).start());
        assertEquals(MONDAY.atTime(11, 30), monday.get(5).start());
        assertTrue(monday.stream().allMatch(r -> r.status() == MaidSlot.SlotStatus.AVAILABLE && r.version() == 0));
        assertTrue(app.slots().rowsOn(maid.id(), MONDAY.plusDays(5)).isEmpty(), "no rows on Saturday");
    }

    @Test
    void r01_calendarCoversFortyDaysAndSkipsPastSlots() {
        app.clock().set(MONDAY.atTime(10, 0));
        Maid maid = app.onboardMaid("Asha");

        assertEquals(MONDAY.atTime(10, 0), app.slots().rowsOn(maid.id(), MONDAY).get(0).start());
        assertFalse(app.slots().rowsOn(maid.id(), MONDAY.plusDays(39)).isEmpty());
        assertTrue(app.slots().rowsOn(maid.id(), MONDAY.plusDays(40)).isEmpty());
    }

    @Test
    void r01_invalidMaidsAreRejected() {
        assertStatus(HttpStatus.BAD_REQUEST, () -> app.maids().onboard(maidWithWindows(List.of(
                new AvailabilityWindow(DayOfWeek.MONDAY, LocalTime.of(9, 0), LocalTime.of(12, 0)),
                new AvailabilityWindow(DayOfWeek.MONDAY, LocalTime.of(11, 0), LocalTime.of(13, 0))))));
        assertStatus(HttpStatus.BAD_REQUEST, () -> app.maids().onboard(maidWithWindows(List.of(
                new AvailabilityWindow(DayOfWeek.MONDAY, LocalTime.of(12, 0), LocalTime.of(9, 0))))));
        assertStatus(HttpStatus.BAD_REQUEST, () -> app.maids().onboard(maidWithWindows(List.of(
                new AvailabilityWindow(DayOfWeek.MONDAY, LocalTime.of(9, 15), LocalTime.of(12, 0))))));
        assertStatus(HttpStatus.BAD_REQUEST, () -> app.maids().onboard(maid("A", "X", 4.0, 0)));
        assertStatus(HttpStatus.BAD_REQUEST, () -> app.maids().onboard(maid("A", "X", 6.0, 100)));
        assertStatus(HttpStatus.BAD_REQUEST, () -> app.maids().onboard(maidWithWindows(List.of())));
    }

    @Test
    void r02_eachFilterNarrowsTheResultAndResultsAreBestFirst() {
        app.maids().onboard(maid("Asha", "Indiranagar", 4.8, 40_000, ServiceType.CLEANING));
        app.maids().onboard(maid("Bina", "indiranagar", 4.2, 25_000, ServiceType.CLEANING, ServiceType.COOKING));
        app.maids().onboard(maid("Chitra", "Koramangala", 4.9, 30_000, ServiceType.COOKING));

        assertEquals(List.of("Asha", "Bina"), names(new SearchCriteria("INDIRANAGAR", null, null, null, null, null, null)));
        assertEquals(List.of("Chitra", "Bina"), names(new SearchCriteria(null, ServiceType.COOKING, null, null, null, null, null)));
        assertEquals(List.of("Chitra", "Asha"), names(new SearchCriteria(null, null, 4.5, null, null, null, null)));
        assertEquals(List.of("Chitra", "Bina"), names(new SearchCriteria(null, null, null, 30_000L, null, null, null)));
    }

    @Test
    void r02_partialTimeGroupIsRejected() {
        assertStatus(HttpStatus.BAD_REQUEST, () -> app.maids().search(
                new SearchCriteria(null, null, null, null, MONDAY, null, 60)));
    }

    @Test
    void r02_timeSearchExcludesABusyMaid() {
        Maid busy = app.maids().onboard(maid("Asha", "Indiranagar", 4.8, 30_000));
        app.maids().onboard(maid("Bina", "Indiranagar", 4.2, 30_000));
        app.bookScheduled(CUSTOMER, busy.id(), MONDAY.atTime(10, 0), 60);

        SearchCriteria tenToEleven = new SearchCriteria("Indiranagar", null, null, null, MONDAY,
                LocalTime.of(10, 30), 60);
        assertEquals(List.of("Bina"), names(tenToEleven));
        SearchCriteria afterwards = new SearchCriteria("Indiranagar", null, null, null, MONDAY,
                LocalTime.of(11, 0), 60);
        assertEquals(List.of("Asha", "Bina"), names(afterwards));
    }

    @Test
    void availabilityMergesFreeWindowsAndBusyBlocks() {
        Maid maid = app.maids().onboard(maidWithWindows(weekdays(LocalTime.of(9, 0), LocalTime.of(12, 0))));
        app.bookScheduled(CUSTOMER, maid.id(), MONDAY.atTime(10, 0), 60);

        Availability day = app.maids().availability(maid.id(), MONDAY);
        assertEquals(List.of(new TimeRange(MONDAY.atTime(9, 0), MONDAY.atTime(10, 0)),
                new TimeRange(MONDAY.atTime(11, 0), MONDAY.atTime(12, 0))), day.freeWindows());
        assertEquals(List.of(new TimeRange(MONDAY.atTime(10, 0), MONDAY.atTime(11, 0))), day.busySlots());
    }

    private List<String> names(SearchCriteria criteria) {
        return app.maids().search(criteria).stream().map(Maid::name).toList();
    }

    private static List<AvailabilityWindow> weekdays(LocalTime from, LocalTime to) {
        List<AvailabilityWindow> windows = new ArrayList<>();
        for (DayOfWeek day : List.of(DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY,
                DayOfWeek.THURSDAY, DayOfWeek.FRIDAY)) {
            windows.add(new AvailabilityWindow(day, from, to));
        }
        return windows;
    }
}
