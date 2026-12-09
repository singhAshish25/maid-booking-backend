package com.homecare.booking.repository;

import com.homecare.booking.model.MaidSlot;
import org.springframework.stereotype.Repository;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentSkipListMap;

/** Slot rows per maid, ordered by start time. Every write is a compare-and-set on the whole row (version included). */
@Repository
public class SlotRepository {

    private final Map<String, ConcurrentSkipListMap<LocalDateTime, MaidSlot>> slotsByMaid = new ConcurrentHashMap<>();

    public void saveAll(List<MaidSlot> rows) {
        rows.forEach(row -> calendarOf(row.maidId()).putIfAbsent(row.start(), row));
    }

    public Optional<MaidSlot> find(String maidId, LocalDateTime start) {
        return Optional.ofNullable(calendarOf(maidId).get(start));
    }

    public List<MaidSlot> findByMaidAndDate(String maidId, LocalDate date) {
        return List.copyOf(calendarOf(maidId)
                .subMap(date.atStartOfDay(), date.plusDays(1).atStartOfDay())
                .values());
    }

    /** SQL equivalent: UPDATE maid_slot SET ... , version = version + 1 WHERE maid_id = ? AND start = ? AND version = ? */
    public boolean replace(MaidSlot expected, MaidSlot updated) {
        return calendarOf(expected.maidId()).replace(expected.start(), expected, updated);
    }

    private ConcurrentSkipListMap<LocalDateTime, MaidSlot> calendarOf(String maidId) {
        return slotsByMaid.computeIfAbsent(maidId, id -> new ConcurrentSkipListMap<>());
    }
}
