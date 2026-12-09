package com.homecare.booking.bookingtype;

import com.homecare.booking.AppProperties;
import com.homecare.booking.model.Booking.BookingType;
import com.homecare.booking.service.BookingService.BookingRequest;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;

/**
 * Starts at the first slot boundary at or after now + lead time. The lead (30 min) is longer than the
 * hold (15 min), so an instant booking can always be paid, and then cancelled, before it starts.
 */
@Component
public class InstantBookingHandler implements BookingTypeHandler {

    private final AppProperties props;

    public InstantBookingHandler(AppProperties props) {
        this.props = props;
    }

    @Override
    public BookingType type() {
        return BookingType.INSTANT;
    }

    @Override
    public List<TimeSlot> resolveSlots(BookingRequest request, LocalDateTime now) {
        LocalDateTime earliest = now.plusMinutes(props.instantLeadMinutes());
        return List.of(TimeSlot.of(roundUpToSlot(earliest), request.durationMinutes()));
    }

    private LocalDateTime roundUpToSlot(LocalDateTime time) {
        int step = props.slotMinutes();
        LocalDateTime floor = time.truncatedTo(ChronoUnit.HOURS).plusMinutes((long) (time.getMinute() / step) * step);
        return floor.equals(time) ? time : floor.plusMinutes(step);
    }
}
