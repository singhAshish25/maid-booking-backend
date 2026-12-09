package com.homecare.booking.service;

import com.homecare.booking.AppProperties;
import com.homecare.booking.api.ApiException;
import com.homecare.booking.model.BookingOccurrence;
import com.homecare.booking.model.BookingOccurrence.Status;
import com.homecare.booking.model.MaidSlot;
import com.homecare.booking.repository.SlotRepository;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * The only class that writes slot rows. Every write is a compare-and-set on (row, version):
 * nobody waits for a lock, a lost race is just a conflict.
 */
@Service
public class SlotService {

    public static final int MAX_DURATION_MINUTES = 480;

    private final SlotRepository slots;
    private final AppProperties props;

    public SlotService(SlotRepository slots, AppProperties props) {
        this.slots = slots;
        this.props = props;
    }

    public void checkSlot(LocalDateTime start, int durationMinutes) {
        int step = props.slotMinutes();
        if (durationMinutes < step || durationMinutes > MAX_DURATION_MINUTES || durationMinutes % step != 0) {
            throw ApiException.badRequest("durationMinutes must be " + step + "-" + MAX_DURATION_MINUTES
                    + " in steps of " + step);
        }
        if (start.getMinute() % step != 0 || start.getSecond() != 0 || start.getNano() != 0) {
            throw ApiException.badRequest("Start time must be on a " + step + "-minute boundary");
        }
    }

    public List<LocalDateTime> steps(LocalDateTime start, LocalDateTime end) {
        List<LocalDateTime> steps = new ArrayList<>();
        for (LocalDateTime t = start; t.isBefore(end); t = t.plusMinutes(props.slotMinutes())) {
            steps.add(t);
        }
        return steps;
    }

    public boolean isFree(String maidId, LocalDateTime start, LocalDateTime end, LocalDateTime now) {
        return steps(start, end).stream()
                .allMatch(t -> slots.find(maidId, t).map(row -> !row.isBlocking(now)).orElse(false));
    }

    public List<MaidSlot> rowsOn(String maidId, LocalDate date) {
        return slots.findByMaidAndDate(maidId, date);
    }

    /** Holds every row of every visit, or none: on the first lost row, the rows already taken are released. */
    public void holdAll(String maidId, String bookingId, List<BookingOccurrence> occurrences, LocalDateTime now) {
        LocalDateTime expiresAt = now.plusMinutes(props.holdMinutes());
        List<Claim> claims = occurrences.stream()
                .flatMap(o -> steps(o.start(), o.end()).stream().map(t -> new Claim(o.id(), t)))
                .sorted(Comparator.comparing(Claim::start))
                .toList();

        List<String> conflicts = claims.stream()
                .filter(c -> slots.find(maidId, c.start()).map(row -> row.isBlocking(now)).orElse(true))
                .map(c -> c.start().toString())
                .toList();
        if (!conflicts.isEmpty()) {
            throw ApiException.conflict("Slot not available", conflicts);
        }

        List<MaidSlot> taken = new ArrayList<>();
        for (Claim claim : claims) {
            MaidSlot current = slots.find(maidId, claim.start()).orElse(null);
            MaidSlot held = current == null || current.isBlocking(now)
                    ? null
                    : current.hold(bookingId, claim.occurrenceId(), expiresAt);
            if (held == null || !slots.replace(current, held)) {
                taken.forEach(row -> slots.replace(row, row.release()));
                throw ApiException.conflict("Slot not available", List.of(claim.start().toString()));
            }
            taken.add(held);
        }
    }

    /** Keeps a visit's rows held while the gateway runs. Never shortens a hold. Empty if the hold is gone. */
    public Optional<List<MaidSlot>> extendLocks(String maidId, BookingOccurrence occ, LocalDateTime until,
                                                LocalDateTime now) {
        List<MaidSlot> extended = new ArrayList<>();
        for (LocalDateTime t : steps(occ.start(), occ.end())) {
            MaidSlot current = slots.find(maidId, t).orElse(null);
            if (current == null || !current.isHeldBy(occ.id(), now)) {
                return Optional.empty();
            }
            MaidSlot updated = current.extendLock(later(current.lockExpiresAt(), until));
            if (!slots.replace(current, updated)) {
                return Optional.empty();
            }
            extended.add(updated);
        }
        return Optional.of(extended);
    }

    /** HELD -> BOOKED, expecting exactly the rows from extendLocks. False if someone took a row meanwhile. */
    public boolean bookAll(List<MaidSlot> heldRows) {
        for (MaidSlot row : heldRows) {
            if (!slots.replace(row, row.book())) {
                return false;
            }
        }
        return true;
    }

    /** Pushes an unpaid visit's hold out (never in), e.g. until its start once the series is partly paid. */
    public void extendHold(String maidId, BookingOccurrence occ, LocalDateTime until, LocalDateTime now) {
        for (LocalDateTime t : steps(occ.start(), occ.end())) {
            while (true) {
                MaidSlot current = slots.find(maidId, t).orElse(null);
                if (current == null || !current.isHeldBy(occ.id(), now) || !until.isAfter(current.lockExpiresAt())
                        || slots.replace(current, current.extendLock(until))) {
                    break;
                }
            }
        }
    }

    /** Frees every row this visit still owns. Retries a lost CAS, because only the owner's rows are touched. */
    public void releaseAll(String maidId, BookingOccurrence occ) {
        for (LocalDateTime t : steps(occ.start(), occ.end())) {
            while (true) {
                MaidSlot current = slots.find(maidId, t).orElse(null);
                if (current == null || !current.isOwnedBy(occ.id()) || slots.replace(current, current.release())) {
                    break;
                }
            }
        }
    }

    /** Lazy expiry: an unpaid visit whose rows are no longer all held by it reads as EXPIRED. */
    public Status effectiveStatus(String maidId, BookingOccurrence occ, LocalDateTime now) {
        if (occ.status() != Status.PENDING_PAYMENT) {
            return occ.status();
        }
        boolean stillHeld = steps(occ.start(), occ.end()).stream()
                .allMatch(t -> slots.find(maidId, t).map(row -> row.isHeldBy(occ.id(), now)).orElse(false));
        return stillHeld ? Status.PENDING_PAYMENT : Status.EXPIRED;
    }

    public LocalDateTime holdExpiresAt(String maidId, BookingOccurrence occ) {
        return steps(occ.start(), occ.end()).stream()
                .map(t -> slots.find(maidId, t).orElse(null))
                .filter(row -> row != null && row.status() == MaidSlot.SlotStatus.HELD && row.isOwnedBy(occ.id()))
                .map(MaidSlot::lockExpiresAt)
                .filter(Objects::nonNull)
                .min(Comparator.naturalOrder())
                .orElse(null);
    }

    private static LocalDateTime later(LocalDateTime a, LocalDateTime b) {
        return a.isAfter(b) ? a : b;
    }

    private record Claim(String occurrenceId, LocalDateTime start) {
    }
}
