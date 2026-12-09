package com.homecare.booking;

import io.swagger.v3.oas.annotations.OpenAPIDefinition;
import io.swagger.v3.oas.annotations.info.Info;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;

import java.time.Clock;
import java.time.ZoneId;

@SpringBootApplication
@EnableConfigurationProperties(AppProperties.class)
@OpenAPIDefinition(info = @Info(title = "Maid Booking API", version = "1.0",
        description = "Onboard and discover maids; book (instant, scheduled, recurring); pay; cancel with refunds."))
public class MaidBookingApplication {

    public static void main(String[] args) {
        SpringApplication.run(MaidBookingApplication.class, args);
    }

    /** The only source of "now", so tests can move time instead of sleeping. */
    @Bean
    public Clock clock(AppProperties props) {
        return Clock.system(ZoneId.of(props.zone()));
    }
}
