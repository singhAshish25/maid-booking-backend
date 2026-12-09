package com.homecare.booking;

import com.homecare.booking.model.Maid;
import com.homecare.booking.strategy.HourlyPricingStrategy;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;

import static com.homecare.booking.support.TestData.maid;
import static org.junit.jupiter.api.Assertions.assertEquals;

class HourlyPricingStrategyTest {

    private static final LocalDateTime START = LocalDateTime.of(2030, 1, 8, 9, 0);

    private final HourlyPricingStrategy pricing = new HourlyPricingStrategy();

    @Test
    void r21_priceIsRateTimesHours() {
        Maid maid = maid("Asha", "Indiranagar", 4.5, 30_000);
        assertEquals(45_000, pricing.pricePaise(maid, START, START.plusMinutes(90)));
        assertEquals(120_000, pricing.pricePaise(maid, START, START.plusHours(4)));
    }

    @Test
    void r21_oddRatesRoundHalfUpToThePaisa() {
        Maid maid = maid("Asha", "Indiranagar", 4.5, 33_333);
        assertEquals(50_000, pricing.pricePaise(maid, START, START.plusMinutes(90)));
        assertEquals(16_667, pricing.pricePaise(maid, START, START.plusMinutes(30)));
    }
}
