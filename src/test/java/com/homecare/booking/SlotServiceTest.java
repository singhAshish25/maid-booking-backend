package com.homecare.booking;

import com.homecare.booking.model.BookingOccurrence;
import com.homecare.booking.model.BookingOccurrence.Status;
import com.homecare.booking.model.MaidSlot;
import com.homecare.booking.model.MaidSlot.SlotStatus;
import com.homecare.booking.repository.SlotRepository;
import com.homecare.booking.service.SlotService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import static com.homecare.booking.support.TestData.NOW;
import static com.homecare.booking.support.TestData.PROPS;
import static com.homecare.booking.support.TestData.assertStatus;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SlotServiceTest {

    private static final String MAID = "maid-1";
    private static final LocalDateTime NINE = NOW.toLocalDate().atTime(9, 0);

    private SlotRepository repo;
    private SlotService slots;

    @BeforeEach
    void setUp() {
        repo = new SlotRepository();
        slots = new SlotService(repo, PROPS);
        saveRows(repo);
    }

    @Test
    void r08_holdAllHoldsEveryRowAndBumpsTheVersion() {
        slots.holdAll(MAID, "b1", List.of(visit("o1", NINE, 90)), NOW);

        for (LocalDateTime t : List.of(NINE, NINE.plusMinutes(30), NINE.plusMinutes(60))) {
            MaidSlot row = repo.find(MAID, t).orElseThrow();
            assertEquals(SlotStatus.HELD, row.status());
            assertEquals("o1", row.occurrenceId());
            assertEquals(NOW.plusMinutes(15), row.lockExpiresAt());
            assertEquals(1, row.version());
        }
    }

    @Test
    void r08_aRowLostMidwayReleasesTheRowsAlreadyTaken() {
        LocalDateTime third = NINE.plusMinutes(60);
        SlotRepository racing = new SlotRepository() {
            @Override
            public boolean replace(MaidSlot expected, MaidSlot updated) {
                if (updated.start().equals(third) && updated.status() == SlotStatus.HELD) {
                    return false; // another booking won this row between our read and our write
                }
                return super.replace(expected, updated);
            }
        };
        saveRows(racing);
        SlotService racingSlots = new SlotService(racing, PROPS);

        var conflict = assertStatus(HttpStatus.CONFLICT,
                () -> racingSlots.holdAll(MAID, "b1", List.of(visit("o1", NINE, 120)), NOW));
        assertEquals(List.of(third.toString()), conflict.details());
        for (LocalDateTime t : List.of(NINE, NINE.plusMinutes(30))) {
            MaidSlot row = racing.find(MAID, t).orElseThrow();
            assertEquals(SlotStatus.AVAILABLE, row.status());
            assertEquals(2, row.version(), "held (v1) then released (v2)");
        }
    }

    @Test
    void r08_conflictListsEveryBlockedSlotAndHoldsNothing() {
        slots.holdAll(MAID, "b1", List.of(visit("o1", NINE.plusMinutes(60), 30)), NOW);

        var conflict = assertStatus(HttpStatus.CONFLICT,
                () -> slots.holdAll(MAID, "b2", List.of(visit("o2", NINE, 120)), NOW));
        assertEquals(List.of(NINE.plusMinutes(60).toString()), conflict.details());
        assertEquals(SlotStatus.AVAILABLE, repo.find(MAID, NINE).orElseThrow().status());
    }

    @Test
    void r07_aWriteBasedOnAStaleReadFails() {
        MaidSlot read = repo.find(MAID, NINE).orElseThrow();
        assertTrue(repo.replace(read, read.hold("b1", "o1", NOW.plusMinutes(15))));
        assertFalse(repo.replace(read, read.hold("b2", "o2", NOW.plusMinutes(15))));
    }

    @Test
    void r09_aLapsedHoldIsFreeWithoutAnySweepAndCanBeHeldAgain() {
        BookingOccurrence first = visit("o1", NINE, 60);
        slots.holdAll(MAID, "b1", List.of(first), NOW);

        assertFalse(slots.isFree(MAID, NINE, NINE.plusHours(1), NOW.plusMinutes(15).minusSeconds(1)));
        assertTrue(slots.isFree(MAID, NINE, NINE.plusHours(1), NOW.plusMinutes(15)));
        assertEquals(Status.EXPIRED, slots.effectiveStatus(MAID, first, NOW.plusMinutes(15)));

        slots.holdAll(MAID, "b2", List.of(visit("o2", NINE, 60)), NOW.plusMinutes(15));
        assertEquals("o2", repo.find(MAID, NINE).orElseThrow().occurrenceId());
    }

    @Test
    void releaseAllNeverTouchesRowsOwnedByAnotherVisit() {
        BookingOccurrence first = visit("o1", NINE, 60);
        slots.holdAll(MAID, "b1", List.of(first), NOW);
        slots.holdAll(MAID, "b2", List.of(visit("o2", NINE, 30)), NOW.plusMinutes(20));

        slots.releaseAll(MAID, first);

        assertEquals("o2", repo.find(MAID, NINE).orElseThrow().occurrenceId());
        assertEquals(SlotStatus.AVAILABLE, repo.find(MAID, NINE.plusMinutes(30)).orElseThrow().status());
    }

    @Test
    void extendHoldNeverShortensAHold() {
        BookingOccurrence visit = visit("o1", NINE, 30);
        slots.holdAll(MAID, "b1", List.of(visit), NOW);

        slots.extendHold(MAID, visit, NOW.plusMinutes(5), NOW);
        assertEquals(NOW.plusMinutes(15), repo.find(MAID, NINE).orElseThrow().lockExpiresAt());
        slots.extendHold(MAID, visit, NINE, NOW);
        assertEquals(NINE, repo.find(MAID, NINE).orElseThrow().lockExpiresAt());
    }

    @Test
    void bookAllTurnsHeldRowsIntoBookedOnlyIfNobodyTouchedThem() {
        BookingOccurrence visit = visit("o1", NINE, 60);
        slots.holdAll(MAID, "b1", List.of(visit), NOW);
        List<MaidSlot> held = slots.extendLocks(MAID, visit, NOW.plusSeconds(60), NOW).orElseThrow();

        assertTrue(slots.bookAll(held));
        assertEquals(SlotStatus.BOOKED, repo.find(MAID, NINE).orElseThrow().status());
        assertFalse(slots.bookAll(held), "the rows changed since they were read");
    }

    private static void saveRows(SlotRepository repository) {
        List<MaidSlot> rows = new ArrayList<>();
        for (LocalDateTime t = NINE; t.isBefore(NINE.plusHours(3)); t = t.plusMinutes(30)) {
            rows.add(MaidSlot.available(MAID, t));
        }
        repository.saveAll(rows);
    }

    private static BookingOccurrence visit(String id, LocalDateTime start, int minutes) {
        return new BookingOccurrence(id, "b", start, start.plusMinutes(minutes), 30_000, Status.PENDING_PAYMENT);
    }
}
