package com.homecare.booking.strategy;

import com.homecare.booking.model.Maid;

import java.time.LocalDateTime;

public interface PricingStrategy {

    long pricePaise(Maid maid, LocalDateTime start, LocalDateTime end);
}
