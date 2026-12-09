package com.homecare.booking;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.homecare.booking.support.MutableClock;
import com.homecare.booking.support.TestData;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.time.ZoneId;

import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** End to end over HTTP. Each test uses its own locality because the in-memory data is shared. */
@SpringBootTest
@AutoConfigureMockMvc
class BookingFlowApiTest {

    private static final String TUESDAY = "2030-01-08";

    @TestConfiguration
    static class FixedClock {

        @Bean
        @Primary
        MutableClock testClock() {
            return new MutableClock(TestData.NOW, ZoneId.of(TestData.PROPS.zone()));
        }
    }

    @Autowired
    private MockMvc mvc;

    @Autowired
    private ObjectMapper json;

    @Test
    void onboardSearchBookPayCancelAndSearchAgain() throws Exception {
        String maidId = onboard("Whitefield");
        searchAtTuesdayNine("Whitefield").andExpect(jsonPath("$.length()").value(1));

        String bookingId = book("""
                {"customerId":"c1","maidId":"%s","serviceType":"CLEANING","bookingType":"SCHEDULED",
                 "durationMinutes":60,"startDateTime":"%sT09:00"}""".formatted(maidId, TUESDAY));
        searchAtTuesdayNine("Whitefield").andExpect(jsonPath("$.length()").value(0));

        postJson("/api/bookings/" + bookingId + "/pay", """
                {"method":"UPI","details":{"vpa":"asha@okbank"}}""")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result").value("SUCCESS"))
                .andExpect(jsonPath("$.payments.length()").value(1));

        postJson("/api/bookings/" + bookingId + "/cancel", "{}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalRefundPaise").value(30000))
                .andExpect(jsonPath("$.booking.occurrences[0].status").value("CANCELLED"))
                .andExpect(jsonPath("$.booking.occurrences[0].paymentStatus").value("REFUNDED"));
        searchAtTuesdayNine("Whitefield").andExpect(jsonPath("$.length()").value(1));
    }

    @Test
    void recurringBookingPaidThenTwoVisitsCancelledShowsPerVisitStatus() throws Exception {
        String maidId = onboard("Jayanagar");
        String bookingId = book("""
                {"customerId":"c2","maidId":"%s","serviceType":"CLEANING","bookingType":"RECURRING",
                 "durationMinutes":60,"recurrence":{"daysOfWeek":["TUESDAY","WEDNESDAY","THURSDAY","FRIDAY"],
                 "startTime":"09:00","startDate":"%s","occurrences":4}}""".formatted(maidId, TUESDAY));
        postJson("/api/bookings/" + bookingId + "/pay", """
                {"method":"UPI","details":{"vpa":"asha@okbank"}}""").andExpect(status().isOk());

        JsonNode booking = read(mvc.perform(get("/api/bookings/" + bookingId)));
        String second = booking.at("/occurrences/1/id").asText();
        String third = booking.at("/occurrences/2/id").asText();
        postJson("/api/bookings/" + bookingId + "/cancel", """
                {"occurrenceIds":["%s","%s"]}""".formatted(second, third))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.lines.length()").value(2))
                .andExpect(jsonPath("$.totalRefundPaise").value(60000));

        mvc.perform(get("/api/bookings/" + bookingId))
                .andExpect(jsonPath("$.occurrences[0].status").value("CONFIRMED"))
                .andExpect(jsonPath("$.occurrences[0].paymentStatus").value("PAID"))
                .andExpect(jsonPath("$.occurrences[1].status").value("CANCELLED"))
                .andExpect(jsonPath("$.occurrences[1].paymentStatus").value("REFUNDED"))
                .andExpect(jsonPath("$.occurrences[3].status").value("CONFIRMED"));
    }

    @Test
    void errorsAlwaysHaveTheSameShape() throws Exception {
        String maidId = onboard("Malleshwaram");
        String booking = """
                {"customerId":"c3","maidId":"%s","serviceType":"CLEANING","bookingType":"SCHEDULED",
                 "durationMinutes":60,"startDateTime":"%sT10:00"}""".formatted(maidId, TUESDAY);
        book(booking);

        postJson("/api/bookings", "{}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("Validation failed"))
                .andExpect(jsonPath("$.details").isNotEmpty());
        postJson("/api/bookings", "{")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").exists());
        mvc.perform(get("/api/bookings/missing"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("Booking missing not found"));
        postJson("/api/bookings", booking)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.details[0]").value(TUESDAY + "T10:00"));
        mvc.perform(get("/api/nothing-here"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("Not found"));
    }

    private String onboard(String locality) throws Exception {
        String body = """
                {"name":"Asha","gender":"FEMALE","locality":"%s","services":["CLEANING"],"skills":["ironing"],
                 "hourlyRatePaise":30000,"rating":4.5,
                 "availability":[
                   {"dayOfWeek":"TUESDAY","startTime":"09:00","endTime":"18:00"},
                   {"dayOfWeek":"WEDNESDAY","startTime":"09:00","endTime":"18:00"},
                   {"dayOfWeek":"THURSDAY","startTime":"09:00","endTime":"18:00"},
                   {"dayOfWeek":"FRIDAY","startTime":"09:00","endTime":"18:00"}]}""".formatted(locality);
        ResultActions result = postJson("/api/maids", body)
                .andExpect(status().isCreated())
                .andExpect(header().exists("Location"));
        return read(result).get("id").asText();
    }

    private String book(String body) throws Exception {
        ResultActions result = postJson("/api/bookings", body).andExpect(status().isCreated());
        return read(result).get("id").asText();
    }

    private ResultActions searchAtTuesdayNine(String locality) throws Exception {
        return mvc.perform(get("/api/maids/search")
                        .param("locality", locality)
                        .param("date", TUESDAY)
                        .param("startTime", "09:00")
                        .param("durationMinutes", "60"))
                .andExpect(status().isOk());
    }

    private ResultActions postJson(String path, String body) throws Exception {
        return mvc.perform(post(path).contentType(APPLICATION_JSON).content(body));
    }

    private JsonNode read(ResultActions result) throws Exception {
        return json.readTree(result.andReturn().getResponse().getContentAsString());
    }
}
