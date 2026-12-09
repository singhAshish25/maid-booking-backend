package com.homecare.booking.service;

import com.homecare.booking.AppProperties;
import com.homecare.booking.api.ApiException;
import com.homecare.booking.model.Maid;
import com.homecare.booking.model.Maid.AvailabilityWindow;
import com.homecare.booking.model.Maid.ServiceType;
import com.homecare.booking.model.MaidSlot;
import com.homecare.booking.repository.MaidRepository;
import com.homecare.booking.repository.SlotRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;

@Service
public class MaidService {

    private static final Logger log = LoggerFactory.getLogger(MaidService.class);
    private static final double MAX_RATING = 5.0;

    private final MaidRepository maids;
    private final SlotRepository slotRepository;
    private final SlotService slotService;
    private final AppProperties props;
    private final Clock clock;

    public MaidService(MaidRepository maids, SlotRepository slotRepository, SlotService slotService,
                       AppProperties props, Clock clock) {
        this.maids = maids;
        this.slotRepository = slotRepository;
        this.slotService = slotService;
        this.props = props;
        this.clock = clock;
    }

    public record SearchCriteria(String locality, ServiceType serviceType, Double minRating, Long maxHourlyRatePaise,
                                 LocalDate date, LocalTime startTime, Integer durationMinutes) {

        public static SearchCriteria of(String locality, ServiceType serviceType) {
            return new SearchCriteria(locality, serviceType, null, null, null, null, null);
        }
    }

    public record TimeRange(LocalDateTime start, LocalDateTime end) {
    }

    public record Availability(LocalDate date, List<TimeRange> freeWindows, List<TimeRange> busySlots) {
    }

    public Maid onboard(Maid draft) {
        validate(draft);
        Maid maid = maids.save(draft.withId(UUID.randomUUID().toString()));
        List<MaidSlot> calendar = calendarFor(maid);
        slotRepository.saveAll(calendar);
        log.info("Onboarded maid {} ({}, {}) with {} slots", maid.id(), maid.name(), maid.locality(), calendar.size());
        return maid;
    }

    public Maid get(String id) {
        return maids.findById(id).orElseThrow(() -> ApiException.notFound("Maid " + id + " not found"));
    }

    public List<Maid> search(SearchCriteria c) {
        boolean anyTime = c.date() != null || c.startTime() != null || c.durationMinutes() != null;
        boolean allTime = c.date() != null && c.startTime() != null && c.durationMinutes() != null;
        if (anyTime && !allTime) {
            throw ApiException.badRequest("date, startTime and durationMinutes must be given together");
        }
        LocalDateTime now = LocalDateTime.now(clock);
        Stream<Maid> result = maids.findAll().stream()
                .filter(m -> c.locality() == null || m.locality().equalsIgnoreCase(c.locality()))
                .filter(m -> c.serviceType() == null || m.offers(c.serviceType()))
                .filter(m -> c.minRating() == null || m.rating() >= c.minRating())
                .filter(m -> c.maxHourlyRatePaise() == null || m.hourlyRatePaise() <= c.maxHourlyRatePaise());
        if (allTime) {
            LocalDateTime start = c.date().atTime(c.startTime());
            slotService.checkSlot(start, c.durationMinutes());
            LocalDateTime end = start.plusMinutes(c.durationMinutes());
            result = result.filter(m -> slotService.isFree(m.id(), start, end, now));
        }
        return result
                .sorted(Comparator.comparingDouble(Maid::rating).reversed()
                        .thenComparingLong(Maid::hourlyRatePaise)
                        .thenComparing(Maid::name))
                .toList();
    }

    /** Free windows and busy blocks for one day. Busy blocks never expose booking ids. */
    public Availability availability(String maidId, LocalDate date) {
        get(maidId);
        LocalDateTime now = LocalDateTime.now(clock);
        List<TimeRange> free = new ArrayList<>();
        List<TimeRange> busy = new ArrayList<>();
        String rangeKey = null;
        LocalDateTime rangeStart = null;
        LocalDateTime rangeEnd = null;
        for (MaidSlot row : slotService.rowsOn(maidId, date)) {
            if (row.start().isBefore(now)) {
                continue;
            }
            String key = row.isBlocking(now) ? "busy:" + row.occurrenceId() : "free";
            LocalDateTime end = row.start().plusMinutes(props.slotMinutes());
            if (key.equals(rangeKey) && row.start().equals(rangeEnd)) {
                rangeEnd = end;
                continue;
            }
            addRange(rangeKey, rangeStart, rangeEnd, free, busy);
            rangeKey = key;
            rangeStart = row.start();
            rangeEnd = end;
        }
        addRange(rangeKey, rangeStart, rangeEnd, free, busy);
        return new Availability(date, free, busy);
    }

    private void addRange(String key, LocalDateTime start, LocalDateTime end,
                          List<TimeRange> free, List<TimeRange> busy) {
        if (key != null) {
            ("free".equals(key) ? free : busy).add(new TimeRange(start, end));
        }
    }

    /** One AVAILABLE row per slot step inside the weekly windows, for the next calendarDays days. */
    private List<MaidSlot> calendarFor(Maid maid) {
        LocalDateTime now = LocalDateTime.now(clock);
        int step = props.slotMinutes();
        List<MaidSlot> rows = new ArrayList<>();
        for (int day = 0; day < props.calendarDays(); day++) {
            LocalDate date = now.toLocalDate().plusDays(day);
            for (AvailabilityWindow window : maid.availability()) {
                if (window.dayOfWeek() != date.getDayOfWeek()) {
                    continue;
                }
                LocalDateTime windowEnd = date.atTime(window.endTime());
                for (LocalDateTime t = date.atTime(window.startTime()); !t.plusMinutes(step).isAfter(windowEnd);
                     t = t.plusMinutes(step)) {
                    if (!t.isBefore(now)) {
                        rows.add(MaidSlot.available(maid.id(), t));
                    }
                }
            }
        }
        return rows;
    }

    private void validate(Maid maid) {
        if (maid.hourlyRatePaise() <= 0) {
            throw ApiException.badRequest("hourlyRatePaise must be positive");
        }
        if (maid.rating() < 0 || maid.rating() > MAX_RATING) {
            throw ApiException.badRequest("rating must be between 0 and " + MAX_RATING);
        }
        if (maid.services().isEmpty()) {
            throw ApiException.badRequest("services must not be empty");
        }
        if (maid.availability().isEmpty()) {
            throw ApiException.badRequest("availability must not be empty");
        }
        maid.availability().forEach(this::validateWindow);
        Map<?, List<AvailabilityWindow>> byDay = maid.availability().stream()
                .collect(Collectors.groupingBy(AvailabilityWindow::dayOfWeek));
        for (List<AvailabilityWindow> windows : byDay.values()) {
            List<AvailabilityWindow> sorted = windows.stream()
                    .sorted(Comparator.comparing(AvailabilityWindow::startTime))
                    .toList();
            for (int i = 1; i < sorted.size(); i++) {
                if (sorted.get(i).startTime().isBefore(sorted.get(i - 1).endTime())) {
                    throw ApiException.badRequest("Availability windows overlap on " + sorted.get(i).dayOfWeek());
                }
            }
        }
    }

    private void validateWindow(AvailabilityWindow window) {
        if (window.dayOfWeek() == null || window.startTime() == null || window.endTime() == null) {
            throw ApiException.badRequest("Each availability window needs dayOfWeek, startTime and endTime");
        }
        if (!window.endTime().isAfter(window.startTime())) {
            throw ApiException.badRequest("Availability window end must be after start (no crossing midnight)");
        }
        if (!onSlotBoundary(window.startTime()) || !onSlotBoundary(window.endTime())) {
            throw ApiException.badRequest("Availability windows must be on " + props.slotMinutes()
                    + "-minute boundaries");
        }
    }

    private boolean onSlotBoundary(LocalTime time) {
        return time.getMinute() % props.slotMinutes() == 0 && time.getSecond() == 0 && time.getNano() == 0;
    }
}
