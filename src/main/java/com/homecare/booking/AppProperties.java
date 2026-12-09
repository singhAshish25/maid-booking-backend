package com.homecare.booking;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app")
public record AppProperties(
        String zone,
        int holdMinutes,
        int paymentWindowSeconds,
        int instantLeadMinutes,
        int calendarDays,
        int slotMinutes) {
}
