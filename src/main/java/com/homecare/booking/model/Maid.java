package com.homecare.booking.model;

import java.time.DayOfWeek;
import java.time.LocalTime;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

public record Maid(
        String id,
        String name,
        Gender gender,
        String locality,
        Set<ServiceType> services,
        Set<String> skills,
        long hourlyRatePaise,
        double rating,
        List<AvailabilityWindow> availability) {

    public enum ServiceType { CLEANING, COOKING, DISHWASHING, LAUNDRY }

    public enum Gender { MALE, FEMALE, OTHER }

    /** A weekly working window inside one day, e.g. MONDAY 09:00-12:00. */
    public record AvailabilityWindow(DayOfWeek dayOfWeek, LocalTime startTime, LocalTime endTime) {
    }

    public Maid {
        services = services == null ? Set.of() : Set.copyOf(services);
        skills = skills == null ? Set.of() : skills.stream()
                .map(skill -> skill.trim().toLowerCase(Locale.ROOT))
                .collect(Collectors.toUnmodifiableSet());
        availability = availability == null ? List.of() : List.copyOf(availability);
    }

    public Maid withId(String newId) {
        return new Maid(newId, name, gender, locality, services, skills, hourlyRatePaise, rating, availability);
    }

    public boolean offers(ServiceType serviceType) {
        return services.contains(serviceType);
    }
}
