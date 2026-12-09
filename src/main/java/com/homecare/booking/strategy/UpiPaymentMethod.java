package com.homecare.booking.strategy;

import com.homecare.booking.api.ApiException;
import com.homecare.booking.model.Payment;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

/** UPI with a simulated gateway. details.simulate=FAILURE makes the charge fail (a documented test hook). */
@Component
public class UpiPaymentMethod implements PaymentMethod {

    private static final Pattern VPA = Pattern.compile("^[\\w.\\-]{2,}@\\w{2,}$");
    private static final String SIMULATE_KEY = "simulate";
    private static final String SIMULATE_FAILURE = "FAILURE";

    @Override
    public Payment.Method method() {
        return Payment.Method.UPI;
    }

    @Override
    public void validate(Map<String, String> details) {
        String vpa = details == null ? null : details.get("vpa");
        if (vpa == null || !VPA.matcher(vpa).matches()) {
            throw ApiException.badRequest("UPI payment needs a valid vpa, e.g. name@bank");
        }
    }

    @Override
    public GatewayResult charge(long amountPaise, Map<String, String> details) {
        if (SIMULATE_FAILURE.equals(details.get(SIMULATE_KEY))) {
            return GatewayResult.failed("Simulated UPI failure");
        }
        return GatewayResult.ok("upi_" + UUID.randomUUID());
    }

    @Override
    public GatewayResult refund(String gatewayTxnId, long amountPaise) {
        return GatewayResult.ok("upi_refund_" + UUID.randomUUID());
    }
}
