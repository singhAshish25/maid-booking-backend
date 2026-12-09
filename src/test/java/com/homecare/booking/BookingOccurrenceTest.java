package com.homecare.booking;

import com.homecare.booking.model.BookingOccurrence;
import com.homecare.booking.model.BookingOccurrence.Status;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import java.time.LocalDateTime;
import java.util.Map;
import java.util.Set;

import static com.homecare.booking.model.BookingOccurrence.Status.CANCELLED;
import static com.homecare.booking.model.BookingOccurrence.Status.CANCELLING;
import static com.homecare.booking.model.BookingOccurrence.Status.CONFIRMED;
import static com.homecare.booking.model.BookingOccurrence.Status.EXPIRED;
import static com.homecare.booking.model.BookingOccurrence.Status.PAYING;
import static com.homecare.booking.model.BookingOccurrence.Status.PENDING_PAYMENT;
import static com.homecare.booking.support.TestData.assertStatus;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BookingOccurrenceTest {

    private static final LocalDateTime START = LocalDateTime.of(2030, 1, 8, 9, 0);

    private static final Map<Status, Set<Status>> ALLOWED = Map.of(
            PENDING_PAYMENT, Set.of(PAYING, CANCELLED),
            PAYING, Set.of(CONFIRMED, PENDING_PAYMENT, EXPIRED),
            CONFIRMED, Set.of(CANCELLING),
            CANCELLING, Set.of(CANCELLED, CONFIRMED),
            CANCELLED, Set.of(),
            EXPIRED, Set.of());

    @Test
    void everyAllowedTransitionSucceedsAndEveryOtherPairIsRejected() {
        int checked = 0;
        for (Status from : Status.values()) {
            for (Status to : Status.values()) {
                BookingOccurrence occ = occurrence(from);
                if (ALLOWED.get(from).contains(to)) {
                    BookingOccurrence moved = occ.moveTo(to);
                    assertEquals(to, moved.status());
                    assertEquals(from, occ.status(), "moveTo must return a copy");
                } else {
                    assertStatus(HttpStatus.CONFLICT, () -> occ.moveTo(to));
                }
                checked++;
            }
        }
        assertEquals(36, checked);
    }

    @Test
    void hasStartedIsTrueFromTheStartMinute() {
        BookingOccurrence occ = occurrence(CONFIRMED);
        assertFalse(occ.hasStarted(START.minusSeconds(1)));
        assertTrue(occ.hasStarted(START));
    }

    private BookingOccurrence occurrence(Status status) {
        return new BookingOccurrence("o1", "b1", START, START.plusHours(1), 30_000, status);
    }
}
