package com.homecare.booking.model;

import java.time.LocalDateTime;

/**
 * One 30-minute row of a maid's calendar: the unit that is locked.
 * Every change returns a new row with version + 1, so a write based on a stale read fails its compare-and-set.
 */
public record MaidSlot(
        String maidId,
        LocalDateTime start,
        SlotStatus status,
        String bookingId,
        String occurrenceId,
        LocalDateTime lockExpiresAt,
        long version) {

    public enum SlotStatus { AVAILABLE, HELD, BOOKED }

    public static MaidSlot available(String maidId, LocalDateTime start) {
        return new MaidSlot(maidId, start, SlotStatus.AVAILABLE, null, null, null, 0);
    }

    /** A lapsed hold does not block: this predicate is the whole of the lazy expiry. */
    public boolean isBlocking(LocalDateTime now) {
        return status == SlotStatus.BOOKED || (status == SlotStatus.HELD && now.isBefore(lockExpiresAt));
    }

    public boolean isHeldBy(String occId, LocalDateTime now) {
        return status == SlotStatus.HELD && occId.equals(occurrenceId) && now.isBefore(lockExpiresAt);
    }

    public boolean isOwnedBy(String occId) {
        return status != SlotStatus.AVAILABLE && occId.equals(occurrenceId);
    }

    public MaidSlot hold(String newBookingId, String newOccurrenceId, LocalDateTime expiresAt) {
        return new MaidSlot(maidId, start, SlotStatus.HELD, newBookingId, newOccurrenceId, expiresAt, version + 1);
    }

    public MaidSlot extendLock(LocalDateTime expiresAt) {
        return new MaidSlot(maidId, start, status, bookingId, occurrenceId, expiresAt, version + 1);
    }

    public MaidSlot book() {
        return new MaidSlot(maidId, start, SlotStatus.BOOKED, bookingId, occurrenceId, null, version + 1);
    }

    public MaidSlot release() {
        return new MaidSlot(maidId, start, SlotStatus.AVAILABLE, null, null, null, version + 1);
    }
}
