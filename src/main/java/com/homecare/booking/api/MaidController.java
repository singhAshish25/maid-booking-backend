package com.homecare.booking.api;

import com.homecare.booking.model.Maid;
import com.homecare.booking.model.Maid.AvailabilityWindow;
import com.homecare.booking.model.Maid.Gender;
import com.homecare.booking.model.Maid.ServiceType;
import com.homecare.booking.service.MaidService;
import com.homecare.booking.service.MaidService.Availability;
import com.homecare.booking.service.MaidService.SearchCriteria;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.format.annotation.DateTimeFormat.ISO;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.Set;

@RestController
@RequestMapping("/api/maids")
@Tag(name = "Maids", description = "Onboarding, discovery and availability")
public class MaidController {

    private final MaidService maidService;

    public MaidController(MaidService maidService) {
        this.maidService = maidService;
    }

    public record OnboardRequest(@NotBlank String name, @NotNull Gender gender, @NotBlank String locality,
                                 @NotEmpty Set<@NotNull ServiceType> services, Set<String> skills,
                                 @NotNull Long hourlyRatePaise, Double rating,
                                 @NotEmpty List<@NotNull AvailabilityWindow> availability) {
    }

    @Operation(summary = "Onboard a maid", description = "Validates the weekly windows and generates her 30-minute slot calendar for the next 40 days.")
    @PostMapping
    public ResponseEntity<Maid> onboard(@Valid @RequestBody OnboardRequest request) {
        Maid maid = maidService.onboard(new Maid(null, request.name(), request.gender(), request.locality(),
                request.services(), request.skills(), request.hourlyRatePaise(),
                request.rating() == null ? 0 : request.rating(), request.availability()));
        return ResponseEntity.created(URI.create("/api/maids/" + maid.id())).body(maid);
    }

    @Operation(summary = "Get one maid")
    @GetMapping("/{id}")
    public Maid get(@PathVariable String id) {
        return maidService.get(id);
    }

    @Operation(summary = "Search maids", description = "All filters optional. date, startTime and durationMinutes go together and keep only maids free then.")
    @GetMapping("/search")
    public List<Maid> search(@RequestParam(required = false) String locality,
                             @RequestParam(required = false) ServiceType serviceType,
                             @RequestParam(required = false) Double minRating,
                             @RequestParam(required = false) Long maxHourlyRatePaise,
                             @RequestParam(required = false) @DateTimeFormat(iso = ISO.DATE) LocalDate date,
                             @RequestParam(required = false) @DateTimeFormat(iso = ISO.TIME) LocalTime startTime,
                             @RequestParam(required = false) Integer durationMinutes) {
        return maidService.search(new SearchCriteria(locality, serviceType, minRating, maxHourlyRatePaise,
                date, startTime, durationMinutes));
    }

    @Operation(summary = "A maid's free windows and busy blocks for one day")
    @GetMapping("/{id}/availability")
    public Availability availability(@PathVariable String id,
                                     @RequestParam @DateTimeFormat(iso = ISO.DATE) LocalDate date) {
        return maidService.availability(id, date);
    }
}
