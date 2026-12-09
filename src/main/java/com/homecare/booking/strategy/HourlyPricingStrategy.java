package com.homecare.booking.strategy;

import com.homecare.booking.model.Maid;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.LocalDateTime;

/** Price = hourly rate x hours, rounded half-up to the paisa. */
@Component
public class HourlyPricingStrategy implements PricingStrategy {

    private static final BigDecimal MINUTES_PER_HOUR = BigDecimal.valueOf(60);

    @Override
    public long pricePaise(Maid maid, LocalDateTime start, LocalDateTime end) {
        long minutes = Duration.between(start, end).toMinutes();
        return BigDecimal.valueOf(maid.hourlyRatePaise())
                .multiply(BigDecimal.valueOf(minutes))
                .divide(MINUTES_PER_HOUR, 0, RoundingMode.HALF_UP)
                .longValueExact();
    }
}
