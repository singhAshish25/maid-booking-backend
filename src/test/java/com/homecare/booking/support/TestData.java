package com.homecare.booking.support;

import com.homecare.booking.AppProperties;
import com.homecare.booking.api.ApiException;
import com.homecare.booking.bookingtype.BookingTypeHandler;
import com.homecare.booking.bookingtype.InstantBookingHandler;
import com.homecare.booking.bookingtype.RecurringBookingHandler;
import com.homecare.booking.bookingtype.ScheduledBookingHandler;
import com.homecare.booking.model.Booking;
import com.homecare.booking.model.Booking.BookingType;
import com.homecare.booking.model.BookingOccurrence;
import com.homecare.booking.model.Maid;
import com.homecare.booking.model.Maid.AvailabilityWindow;
import com.homecare.booking.model.Maid.Gender;
import com.homecare.booking.model.Maid.ServiceType;
import com.homecare.booking.repository.BookingRepository;
import com.homecare.booking.repository.MaidRepository;
import com.homecare.booking.repository.PaymentRepository;
import com.homecare.booking.repository.SlotRepository;
import com.homecare.booking.service.BookingService;
import com.homecare.booking.service.BookingService.BookingRequest;
import com.homecare.booking.service.BookingService.Recurrence;
import com.homecare.booking.service.MaidService;
import com.homecare.booking.service.PaymentService;
import com.homecare.booking.service.SlotService;
import com.homecare.booking.strategy.FlexiblePaymentPlan;
import com.homecare.booking.strategy.FullRefundBeforeStartPolicy;
import com.homecare.booking.strategy.HourlyPricingStrategy;
import com.homecare.booking.strategy.UpiPaymentMethod;
import org.junit.jupiter.api.function.Executable;
import org.springframework.http.HttpStatus;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** Fixed start time, wiring of the real services over in-memory repositories, and small builders. */
public final class TestData {

    /** Monday 2030-01-07 08:00 in the platform zone. */
    public static final LocalDateTime NOW = LocalDateTime.of(2030, 1, 7, 8, 0);
    public static final AppProperties PROPS = new AppProperties("Asia/Kolkata", 15, 60, 30, 40, 30);
    public static final long RATE = 30_000;
    public static final String CUSTOMER = "customer-1";
    public static final String OTHER_CUSTOMER = "customer-2";

    private TestData() {
    }

    /** Every service wired by hand, exactly as Spring would, with a fake UPI gateway. */
    public record App(MutableClock clock, MaidRepository maidRepo, SlotRepository slotRepo,
                      BookingRepository bookingRepo, PaymentRepository paymentRepo, SlotService slots,
                      MaidService maids, BookingService bookings, PaymentService payments, FakeUpi upi) {

        public static App create() {
            return create(new SlotRepository(), List.of(new InstantBookingHandler(PROPS),
                    new ScheduledBookingHandler(), new RecurringBookingHandler()));
        }

        public static App create(SlotRepository slotRepo, List<BookingTypeHandler> handlers) {
            MutableClock clock = new MutableClock(NOW, ZoneId.of(PROPS.zone()));
            MaidRepository maidRepo = new MaidRepository();
            BookingRepository bookingRepo = new BookingRepository();
            PaymentRepository paymentRepo = new PaymentRepository();
            SlotService slots = new SlotService(slotRepo, PROPS);
            MaidService maids = new MaidService(maidRepo, slotRepo, slots, PROPS, clock);
            FakeUpi upi = new FakeUpi();
            BookingService bookings = new BookingService(bookingRepo, paymentRepo, maids, slots,
                    new HourlyPricingStrategy(), new FullRefundBeforeStartPolicy(), handlers, List.of(upi),
                    PROPS, clock);
            PaymentService payments = new PaymentService(bookingRepo, paymentRepo, bookings, slots,
                    new FlexiblePaymentPlan(), List.of(upi), PROPS, clock);
            return new App(clock, maidRepo, slotRepo, bookingRepo, paymentRepo, slots, maids, bookings, payments,
                    upi);
        }

        /** A maid in Indiranagar who works every day 07:00-21:00 and offers cleaning. */
        public Maid onboardMaid(String name) {
            return maids.onboard(maid(name, "Indiranagar", 4.5, RATE));
        }

        public Booking bookScheduled(String customer, String maidId, LocalDateTime start, int minutes) {
            return bookings.book(scheduled(customer, maidId, start, minutes));
        }

        public BookingOccurrence occurrence(String bookingId, int index) {
            return bookings.get(bookingId).occurrences().get(index);
        }
    }

    /** Real UPI validation, simulated gateway; counts calls and can fail or run code during a charge. */
    public static class FakeUpi extends UpiPaymentMethod {

        public final AtomicInteger charges = new AtomicInteger();
        public final List<Long> refundAmounts = Collections.synchronizedList(new ArrayList<>());
        public volatile boolean failRefunds;
        public volatile boolean throwOnCharge;
        public volatile Runnable duringCharge = () -> { };

        @Override
        public GatewayResult charge(long amountPaise, Map<String, String> details) {
            charges.incrementAndGet();
            duringCharge.run();
            if (throwOnCharge) {
                throw new IllegalStateException("Gateway timeout");
            }
            return super.charge(amountPaise, details);
        }

        @Override
        public GatewayResult refund(String gatewayTxnId, long amountPaise) {
            if (failRefunds) {
                return GatewayResult.failed("Refund declined");
            }
            refundAmounts.add(amountPaise);
            return super.refund(gatewayTxnId, amountPaise);
        }
    }

    public static Maid maid(String name, String locality, double rating, long ratePaise, ServiceType... services) {
        Set<ServiceType> offered = services.length == 0 ? EnumSet.of(ServiceType.CLEANING) : EnumSet.of(services[0], services);
        List<AvailabilityWindow> everyDay = new ArrayList<>();
        for (DayOfWeek day : DayOfWeek.values()) {
            everyDay.add(new AvailabilityWindow(day, LocalTime.of(7, 0), LocalTime.of(21, 0)));
        }
        return new Maid(null, name, Gender.FEMALE, locality, offered, Set.of("Ironing"), ratePaise, rating, everyDay);
    }

    public static Maid maidWithWindows(List<AvailabilityWindow> windows) {
        return new Maid(null, "Windowed", Gender.FEMALE, "Indiranagar", Set.of(ServiceType.CLEANING), Set.of(),
                RATE, 4.0, windows);
    }

    public static BookingRequest scheduled(String customer, String maidId, LocalDateTime start, int minutes) {
        return new BookingRequest(customer, maidId, null, ServiceType.CLEANING, BookingType.SCHEDULED, minutes,
                start, null);
    }

    public static BookingRequest instant(String customer, String maidId, int minutes) {
        return new BookingRequest(customer, maidId, null, ServiceType.CLEANING, BookingType.INSTANT, minutes,
                null, null);
    }

    public static BookingRequest recurring(String customer, String maidId, Recurrence rule, int minutes) {
        return new BookingRequest(customer, maidId, null, ServiceType.CLEANING, BookingType.RECURRING, minutes,
                null, rule);
    }

    public static Recurrence weekdays(LocalTime at, LocalDate from, LocalDate until) {
        return new Recurrence(EnumSet.range(DayOfWeek.MONDAY, DayOfWeek.FRIDAY), at, from, until, null);
    }

    public static Recurrence weekdaysCount(LocalTime at, LocalDate from, int count) {
        return new Recurrence(EnumSet.range(DayOfWeek.MONDAY, DayOfWeek.FRIDAY), at, from, null, count);
    }

    public static Map<String, String> upi() {
        return Map.of("vpa", "asha@okbank");
    }

    public static Map<String, String> failingUpi() {
        return Map.of("vpa", "asha@okbank", "simulate", "FAILURE");
    }

    public static ApiException assertStatus(HttpStatus expected, Executable call) {
        ApiException e = assertThrows(ApiException.class, call);
        assertEquals(expected, e.status(), e.getMessage() + " " + e.details());
        return e;
    }
}
